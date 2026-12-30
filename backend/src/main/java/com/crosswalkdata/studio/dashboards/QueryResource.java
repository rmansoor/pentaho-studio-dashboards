/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * POST /pentaho/plugin/studio-dashboards/api/query (CWBA-140): a dashboard's widget queries in one request, answered
 * as NDJSON, one line per query as each finishes. See {@link QueryBatch}.
 *
 * <p>Each query runs in the caller's Pentaho session and Spring Security context, through the owning plugin's own
 * query code, so catalog permissions, Mondrian roles and report-model security apply unchanged.</p>
 *
 * <p>Results are kept in the {@link ResultCache} (CWBA-161), per user and roles; administrators can see and clear it
 * at {@code GET/DELETE .../api/query/cache}.</p>
 */
@Path( "/studio-dashboards/api/query" )
public class QueryResource {
  /**
   * Queries running at once across all users; more wait their turn. System property
   * {@code studio.dashboards.query.threads} (default 16).
   */
  static final int THREADS = intProperty( "studio.dashboards.query.threads", 16 );
  /** How a single batch shares the pool: {@code studio.dashboards.query.perBatch} (4) and {@code .timeoutSeconds} (120). */
  static final QueryBatch.Limits LIMITS = new QueryBatch.Limits(
    intProperty( "studio.dashboards.query.perBatch", 4 ), intProperty( "studio.dashboards.query.timeoutSeconds", 120 ) * 1000L );

  static int intProperty( String name, int dflt ) {
    try {
      int v = Integer.parseInt( System.getProperty( name, "" ).trim() );
      return v > 0 ? v : dflt;
    } catch ( NumberFormatException e ) {
      return dflt;
    }
  }
  private static volatile ExecutorService pool;

  static ExecutorService pool() {
    ExecutorService p = pool;
    if ( p == null || p.isShutdown() ) {
      synchronized ( QueryResource.class ) {
        p = pool;
        if ( p == null || p.isShutdown() ) {
          AtomicInteger n = new AtomicInteger();
          p = Executors.newFixedThreadPool( THREADS, r -> {
            Thread t = new Thread( r, "studio-dashboards-query-" + n.incrementAndGet() );
            t.setDaemon( true );
            return t;
          } );
          pool = p;
        }
      }
    }
    return p;
  }

  /** settings.xml: {@code result-cache-seconds} (300; 0 = off), {@code result-cache-megabytes} (64), {@code result-cache-entry-kilobytes} (2048), {@code result-cache-scope} (user | session). */
  static final String TTL_SETTING = "result-cache-seconds";
  static final String SIZE_SETTING = "result-cache-megabytes";
  static final String ENTRY_SETTING = "result-cache-entry-kilobytes";
  static final String SCOPE_SETTING = "result-cache-scope";

  static long longSetting( String name, long dflt ) {
    try {
      long v = Long.parseLong( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, name, "" ).trim() );
      return v >= 0 ? v : dflt;
    } catch ( RuntimeException e ) {
      return dflt;
    }
  }

  static ResultCache.Settings cacheSettings() {
    return new ResultCache.Settings( longSetting( TTL_SETTING, 300 ) * 1000L, longSetting( SIZE_SETTING, 64 ) << 20,
      longSetting( ENTRY_SETTING, 2048 ) << 10 );
  }

  private static volatile ResultCache cache;
  private static volatile boolean cachePerSession;

  /** The plugin's result cache; made again when result-cache-scope changes, so entries of the other scope go. */
  static ResultCache cache() {
    boolean perSession = "session".equalsIgnoreCase( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, SCOPE_SETTING, "user" ).trim() );
    ResultCache c = cache;
    if ( c == null || perSession != cachePerSession ) {
      synchronized ( QueryResource.class ) {
        c = cache;
        if ( c == null || perSession != cachePerSession ) {
          c = new ResultCache( new PlatformSources( perSession ), QueryResource::cacheSettings, System::currentTimeMillis );
          cachePerSession = perSession;
          cache = c;
        }
      }
    }
    return c;
  }

  /** Stops the worker threads when the plugin unloads. */
  static synchronized void shutdown() {
    if ( pool != null ) {
      pool.shutdownNow();
      pool = null;
    }
    cache = null;
  }

  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  public Response query( String body ) {
    QueryBatch batch;
    try {
      batch = QueryBatch.parse( Json.parse( body ) );
    } catch ( Json.BadRequest e ) {
      return Json.error( 400, e.getMessage() );
    }
    // CWBA-164: an administrator's preview as role runs every query as a stand-in user with only that role
    Preview.Identity preview;
    try {
      JsonNode in = Json.parse( body );
      preview = Preview.identity( Json.text( in, "previewRole", "" ), Json.text( in, "previewPath", "" ), Preview.PLATFORM );
    } catch ( Preview.Refused e ) {
      return Json.error( e.status, e.getMessage() );
    } catch ( RuntimeException e ) {
      preview = null; // the batch answers a body it can't read
    }
    IPentahoSession session = preview != null ? preview.session : PentahoSessionHolder.getSession();
    SecurityContext security = preview != null ? preview.security : SecurityContextHolder.getContext();
    ResultCache results = cache();
    StreamingOutput stream = out -> batch.run( pool(), PluginQueries::run, task -> () -> {
      // pool threads are ours: set the caller's context for this task, and clear it after
      PentahoSessionHolder.setSession( session );
      SecurityContextHolder.setContext( security );
      try {
        task.run();
      } finally {
        PentahoSessionHolder.removeSession();
        SecurityContextHolder.clearContext();
      }
    }, out, LIMITS, results );
    return Response.ok( stream, "application/x-ndjson" ).header( "Cache-Control", "no-store" ).header( "X-Accel-Buffering", "no" ).build();
  }

  /** The result cache's size and hit counts: {@code {entries, bytes, hits, misses, seconds}}. Administrators only. */
  @GET
  @Path( "/cache" )
  public Response cacheStats() {
    if ( !LoadTimeQueries.isAdmin() ) {
      return Json.error( 403, "Only administrators can see the result cache" );
    }
    java.util.Map<String, Object> m = new java.util.LinkedHashMap<>( cache().stats() );
    m.put( "seconds", cacheSettings().ttlMs / 1000 );
    return Json.ok( m );
  }

  /** Empties the result cache, so every widget runs its query again. Administrators only. */
  @DELETE
  @Path( "/cache" )
  public Response clearCache() {
    if ( !LoadTimeQueries.isAdmin() ) {
      return Json.error( 403, "Only administrators can clear the result cache" );
    }
    cache().clear();
    return Response.noContent().build();
  }
}
