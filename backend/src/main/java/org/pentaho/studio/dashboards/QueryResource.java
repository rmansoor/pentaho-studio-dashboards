package org.pentaho.studio.dashboards;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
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

  /** Stops the worker threads when the plugin unloads. */
  static synchronized void shutdown() {
    if ( pool != null ) {
      pool.shutdownNow();
      pool = null;
    }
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
    IPentahoSession session = PentahoSessionHolder.getSession();
    SecurityContext security = SecurityContextHolder.getContext();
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
    }, out, LIMITS );
    return Response.ok( stream, "application/x-ndjson" ).header( "Cache-Control", "no-store" ).header( "X-Accel-Buffering", "no" ).build();
  }
}
