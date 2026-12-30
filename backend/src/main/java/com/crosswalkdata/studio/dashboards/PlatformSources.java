/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.util.messages.LocaleHelper;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The server's side of {@link ResultCache.Sources} (CWBA-161): who is asking, whether a query's source changed, and
 * whether the caller may still read it.
 *
 * <p><b>Noticing a flush.</b> The platform has no event for a Mondrian cache flush or a metadata domain change, but
 * both clear the platform cache regions that hold them, so a marker is kept in each:</p>
 * <ul>
 *   <li>Mondrian: {@code IOlapService.flushAll} (Refresh &gt; Mondrian schema cache, a schema published) clears the
 *       region {@code iolapservice-catalog-cache}. A marker there that has gone means a flush, so every OLAP stamp
 *       moves on.</li>
 *   <li>Metadata: publishing, replacing, removing or reloading domains removes the domain's entries from the region
 *       {@code metadata-domain-repository} (keys {@code SessionCachingMetadataDomainRepository.CacheKey}, any
 *       session). A marker keyed by a session id no user has, and the domain, goes with them, so that domain's
 *       stamp moves on.</li>
 * </ul>
 * <p>A marker lost any other way (the region evicted it) only costs a miss. When a marker can't be kept at all, the
 * stamp is null and those queries are not cached.</p>
 */
final class PlatformSources implements ResultCache.Sources {
  private static final Log LOG = LogFactory.getLog( PlatformSources.class );

  static final String OLAP_REGION = "iolapservice-catalog-cache";
  static final String METADATA_REGION = "metadata-domain-repository";
  static final String METADATA_KEY_CLASS = "org.pentaho.platform.plugin.services.metadata.SessionCachingMetadataDomainRepository$CacheKey";
  /** The marker's session id: never a real session's. */
  static final String MARKER_SESSION = "studio-dashboards:result-cache-marker";
  private static final Object OLAP_MARKER_KEY = "studio-dashboards:result-cache-marker";

  /** Settings.xml {@code result-cache-scope}: {@code user} (default) or {@code session}. */
  private final boolean perSession;

  private final AtomicLong generations = new AtomicLong();
  private long olapGeneration = -1;
  private Object olapMarker;
  private final Map<String, Long> domainGenerations = new ConcurrentHashMap<>();
  /** The marker each domain's generation was taken with: another object in the region means it was replaced. */
  private final Map<String, Object> domainMarkers = new ConcurrentHashMap<>();
  private volatile boolean warned;

  private final java.util.function.Supplier<ICacheManager> caches;

  PlatformSources( boolean perSession ) {
    this( perSession, () -> PentahoSystem.getCacheManager( null ) );
  }

  PlatformSources( boolean perSession, java.util.function.Supplier<ICacheManager> caches ) {
    this.perSession = perSession;
    this.caches = caches;
  }

  @Override
  public String scope() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    IPentahoSession session = PentahoSessionHolder.getSession();
    if ( auth == null || !auth.isAuthenticated() || session == null || session.getName() == null ) {
      return null;
    }
    // the session's user must be the authenticated one, or nothing is cached for this call
    if ( !session.getName().equals( auth.getName() ) ) {
      return null;
    }
    return scope( session.getName(), auth.getAuthorities(), String.valueOf( LocaleHelper.getLocale() ),
      perSession ? session.getId() : null );
  }

  /** User, every role (sorted), locale and, per session, the session id; each part length-prefixed. */
  static String scope( String user, Collection<? extends GrantedAuthority> roles, String locale, String sessionId ) {
    TreeSet<String> sorted = new TreeSet<>();
    if ( roles != null ) {
      for ( GrantedAuthority r : roles ) {
        sorted.add( String.valueOf( r.getAuthority() ) );
      }
    }
    StringBuilder b = new StringBuilder();
    b.append( user.length() ).append( ':' ).append( user ).append( '|' ).append( sorted.size() );
    for ( String r : sorted ) {
      b.append( '|' ).append( r.length() ).append( ':' ).append( r );
    }
    b.append( '|' ).append( locale );
    if ( sessionId != null ) {
      b.append( "|session:" ).append( sessionId.length() ).append( ':' ).append( sessionId );
    }
    return b.toString();
  }

  @Override
  public String stamp( String extension, JsonNode request ) {
    try {
      if ( "xview".equals( extension ) ) {
        return request.path( "catalog" ).isTextual() ? "olap:" + olapGeneration() : null;
      }
      if ( "xtable".equals( extension ) ) {
        String domain = request.path( "domain" ).asText( "" );
        if ( domain.isEmpty() ) {
          return null;
        }
        Long g = domainGeneration( domain );
        return g == null ? null : "meta:" + g;
      }
    } catch ( RuntimeException | LinkageError e ) {
      warnOnce( e );
    }
    return null;
  }

  private ICacheManager cacheManager() {
    return caches.get();
  }

  /** The OLAP generation, moved on when the marker has left the catalog region (a flush). */
  private synchronized long olapGeneration() {
    ICacheManager cm = cacheManager();
    if ( cm == null ) {
      throw new IllegalStateException( "no cache manager" );
    }
    if ( !cm.cacheEnabled( OLAP_REGION ) ) {
      // the OLAP service hasn't made its region yet; this is what it does itself on first use
      cm.addCacheRegion( OLAP_REGION );
    }
    Object there = cm.getFromRegionCache( OLAP_REGION, OLAP_MARKER_KEY );
    if ( there == null || there != olapMarker ) {
      Object marker = new Object();
      cm.putInRegionCache( OLAP_REGION, OLAP_MARKER_KEY, marker );
      olapMarker = marker;
      olapGeneration = generations.incrementAndGet();
    }
    return olapGeneration;
  }

  /** A domain's generation, moved on when its marker has left the metadata region; null when none can be kept. */
  private synchronized Long domainGeneration( String domain ) {
    ICacheManager cm = cacheManager();
    if ( cm == null || !cm.cacheEnabled( METADATA_REGION ) ) {
      return null;
    }
    Object key = metadataKey( domain );
    if ( key == null ) {
      return null;
    }
    Object there = cm.getFromRegionCache( METADATA_REGION, key );
    Long g = domainGenerations.get( domain );
    if ( there == null || g == null || there != domainMarkers.get( domain ) ) {
      // never read as a domain: no session has the marker's id
      Object marker = new Object();
      cm.putInRegionCache( METADATA_REGION, key, marker );
      domainMarkers.put( domain, marker );
      g = generations.incrementAndGet();
      domainGenerations.put( domain, g );
    }
    return g;
  }

  private static volatile Constructor<?> metadataKeyConstructor;

  /** A SessionCachingMetadataDomainRepository.CacheKey (by reflection: it is in the platform's extensions jar). */
  private Object metadataKey( String domain ) {
    try {
      Constructor<?> c = metadataKeyConstructor;
      if ( c == null ) {
        c = Class.forName( METADATA_KEY_CLASS, true, ICacheManager.class.getClassLoader() ).getConstructor( String.class, String.class );
        metadataKeyConstructor = c;
      }
      return c.newInstance( MARKER_SESSION, domain );
    } catch ( ReflectiveOperationException | LinkageError e ) {
      warnOnce( e );
      return null;
    }
  }

  @Override
  public boolean canRead( String extension, JsonNode request ) {
    try {
      if ( "xview".equals( extension ) ) {
        return catalogReadable( request.path( "catalog" ).asText( "" ) );
      }
      if ( "xtable".equals( extension ) ) {
        return domainReadable( request.path( "domain" ).asText( "" ) );
      }
    } catch ( RuntimeException | LinkageError e ) {
      warnOnce( e );
    }
    return false;
  }

  /** IOlapService.getCatalogNames(session): the catalogs this user may read (by reflection, extensions jar). */
  private boolean catalogReadable( String catalog ) {
    if ( catalog.isEmpty() ) {
      return false;
    }
    try {
      Class<?> svc = Class.forName( "org.pentaho.platform.plugin.action.olap.IOlapService", true, ICacheManager.class.getClassLoader() );
      IPentahoSession session = PentahoSessionHolder.getSession();
      Object olap = PentahoSystem.get( svc, "IOlapService", session );
      if ( olap == null ) {
        return false;
      }
      Object list = svc.getMethod( "getCatalogNames", IPentahoSession.class ).invoke( olap, session );
      return list instanceof List && ( (List<?>) list ).contains( catalog );
    } catch ( ReflectiveOperationException e ) {
      warnOnce( e );
      return false;
    }
  }

  /** The metadata repository's own check (IAclAwarePentahoMetadataDomainRepositoryImporter.hasAccessFor). */
  private boolean domainReadable( String domain ) {
    if ( domain.isEmpty() ) {
      return false;
    }
    try {
      Class<?> api = Class.forName( "org.pentaho.metadata.repository.IMetadataDomainRepository", true, ICacheManager.class.getClassLoader() );
      Object repo = PentahoSystem.get( api, PentahoSessionHolder.getSession() );
      if ( repo == null ) {
        return false;
      }
      Method has = repo.getClass().getMethod( "hasAccessFor", String.class );
      return Boolean.TRUE.equals( has.invoke( repo, domain ) );
    } catch ( ReflectiveOperationException e ) {
      warnOnce( e );
      return false;
    }
  }

  private void warnOnce( Throwable e ) {
    if ( !warned ) {
      warned = true;
      LOG.warn( "Studio Dashboards: the result cache can't follow its sources on this server, so the queries concerned"
        + " are not cached: " + e );
    }
  }
}
