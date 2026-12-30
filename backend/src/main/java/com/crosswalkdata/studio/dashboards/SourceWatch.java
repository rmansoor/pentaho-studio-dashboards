/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;

import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Turns changes of dashboards' sources into events (CWBA-159), looking only at what someone listens for, every few
 * seconds ({@code events-poll-seconds}, 5), on one daemon thread that runs only while there are listeners:
 *
 * <ul>
 *   <li>{@code olap:flush}: a Mondrian cache flush ({@code IOlapService.flushAll}) clears the platform region
 *       {@code iolapservice-catalog-cache}; a marker kept there that has gone is a flush;</li>
 *   <li>{@code meta:<domain>}: publishing, replacing, removing or reloading a metadata domain removes its keys from
 *       the region {@code metadata-domain-repository}, a marker for the domain with them;</li>
 *   <li>{@code file:<path>}: the repository file's last-modified time changed (read as the system: the listener's
 *       right to read it was checked when they subscribed, and the event carries only the path).</li>
 * </ul>
 *
 * <p>The first look at a source only takes its state; events come from changes after that. The markers use their own
 * keys, so they never disturb other users of those regions (such as the result cache).</p>
 */
final class SourceWatch {
  private static final Log LOG = LogFactory.getLog( SourceWatch.class );

  static final String OLAP_REGION = "iolapservice-catalog-cache";
  static final String METADATA_REGION = "metadata-domain-repository";
  static final String METADATA_KEY_CLASS = "org.pentaho.platform.plugin.services.metadata.SessionCachingMetadataDomainRepository$CacheKey";
  static final String MARKER = "studio-dashboards:event-marker";

  /** Where the watcher reads the server: the cache regions and files' last-modified times; a stub in tests. */
  interface Server {
    ICacheManager caches();

    /** A metadata region key for the domain (the platform's CacheKey), or null when there is none. */
    Object metadataKey( String domain );

    /** The file's last-modified time (ms), or null when it doesn't exist (read as the system). */
    Long lastModified( String path );
  }

  private final EventHub hub;
  private final Server server;
  private final Map<String, Object> state = new HashMap<>();

  SourceWatch( EventHub hub, Server server ) {
    this.hub = hub;
    this.server = server;
  }

  /** One look at everything listened to; publishes what changed since the last look. */
  synchronized void check() {
    Map<String, Integer> topics = hub.topicsListenedTo();
    state.keySet().retainAll( topics.keySet() );
    for ( String topic : topics.keySet() ) {
      try {
        if ( topic.equals( "olap:flush" ) ) {
          watchMarker( topic, OLAP_REGION, MARKER, true );
        } else if ( topic.startsWith( "meta:" ) ) {
          Object key = server.metadataKey( topic.substring( 5 ) );
          if ( key != null ) {
            watchMarker( topic, METADATA_REGION, key, false );
          }
        } else if ( topic.startsWith( "file:" ) ) {
          Long at = server.lastModified( topic.substring( 5 ) );
          Object now = at == null ? "gone" : at;
          Object before = state.put( topic, now );
          if ( before != null && !before.equals( now ) ) {
            hub.publish( topic, "{\"path\":" + quote( topic.substring( 5 ) ) + "}" );
          }
        }
      } catch ( RuntimeException | LinkageError e ) {
        LOG.debug( "Studio Dashboards: couldn't look at " + topic, e );
      }
    }
  }

  /** A marker in a region: missing or replaced since the last look means the region was cleared. */
  private void watchMarker( String topic, String region, Object key, boolean create ) {
    ICacheManager cm = server.caches();
    if ( cm == null ) {
      return;
    }
    if ( !cm.cacheEnabled( region ) ) {
      if ( !create ) {
        return;
      }
      cm.addCacheRegion( region );
    }
    Object mine = state.get( topic );
    Object there = cm.getFromRegionCache( region, key );
    if ( mine != null && there == mine ) {
      return;
    }
    Object marker = new Object();
    cm.putInRegionCache( region, key, marker );
    state.put( topic, marker );
    if ( mine != null ) {
      hub.publish( topic, "{}" );
    }
  }

  private static String quote( String s ) {
    try {
      return org.pentaho.studio.util.Json.MAPPER.writeValueAsString( s );
    } catch ( java.io.IOException e ) {
      throw new IllegalStateException( e );
    }
  }

  // --- on the server ---------------------------------------------------------------------------------------------

  static final Server PLATFORM = new Server() {
    private volatile Constructor<?> keys;

    @Override
    public ICacheManager caches() {
      return PentahoSystem.getCacheManager( null );
    }

    @Override
    public Object metadataKey( String domain ) {
      try {
        Constructor<?> c = keys;
        if ( c == null ) {
          c = Class.forName( METADATA_KEY_CLASS, true, ICacheManager.class.getClassLoader() ).getConstructor( String.class, String.class );
          keys = c;
        }
        return c.newInstance( MARKER, domain );
      } catch ( ReflectiveOperationException | LinkageError e ) {
        return null;
      }
    }

    @Override
    public Long lastModified( String path ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          RepositoryFile f = repo == null ? null : repo.getFile( path );
          return f == null || f.getLastModifiedDate() == null ? null : f.getLastModifiedDate().getTime();
        } );
      } catch ( Exception e ) {
        return null;
      }
    }
  };

  private static ScheduledExecutorService timer;
  private static ScheduledFuture<?> task;
  private static SourceWatch watch;

  /** Starts looking (if not already) while anyone listens; called when a listener subscribes. */
  static synchronized void ensureRunning( Supplier<Long> pollSeconds ) {
    if ( task != null && !task.isDone() ) {
      return;
    }
    if ( timer == null ) {
      timer = Executors.newSingleThreadScheduledExecutor( r -> {
        Thread t = new Thread( r, "studio-dashboards-source-watch" );
        t.setDaemon( true );
        return t;
      } );
    }
    if ( watch == null ) {
      watch = new SourceWatch( EventHub.INSTANCE, PLATFORM );
    }
    long s = Math.max( 1, pollSeconds.get() );
    SourceWatch w = watch;
    Function<Void, Void> stopWhenIdle = v -> {
      synchronized ( SourceWatch.class ) {
        if ( EventHub.INSTANCE.listenerCount() == 0 && task != null ) {
          task.cancel( false );
          task = null;
        }
      }
      return null;
    };
    task = timer.scheduleWithFixedDelay( () -> {
      w.check();
      stopWhenIdle.apply( null );
    }, 0, s, TimeUnit.SECONDS );
  }

  /** Stops the thread when the plugin unloads. */
  static synchronized void shutdown() {
    if ( timer != null ) {
      timer.shutdownNow();
      timer = null;
      task = null;
      watch = null;
    }
  }
}
