package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * A dashboard's widget queries answered in one request (CWBA-140). Each query goes to the plugin that owns its kind
 * through the {@code <ext>.query} bean ({@link PluginQueries}): MDX to analytics-studio, report-model queries to
 * studio-reporting. They run in parallel, and each result is written as one line of NDJSON as soon as it is ready,
 * so widgets render as their own data arrives:
 *
 * <pre>{"id":"w1","status":200,"result":{...the plugin endpoint's response...}}
 * {"id":"w2","status":500,"error":"..."}</pre>
 *
 * <p>Status 501 means no installed plugin answers that kind; the browser then sends that query on its own.</p>
 */
public final class QueryBatch {
  /** Most queries one batch may carry. */
  public static final int MAX_QUERIES = 50;
  /** Query kind to the file extension of the plugin that answers it. */
  static final Map<String, String> KINDS = Map.of( "olap", "xview", "meta", "xtable" );

  /** Runs one query for a plugin extension: {@link PluginQueries#run} on the server, a stub in tests. */
  @FunctionalInterface
  public interface Runner {
    String run( String extension, String requestJson ) throws PluginQueries.Failure;
  }

  /** One query of the batch. */
  static final class Item {
    final String id;
    final String extension;
    final String request;

    Item( String id, String extension, String request ) {
      this.id = id;
      this.extension = extension;
      this.request = request;
    }
  }

  private final List<Item> items;

  private QueryBatch( List<Item> items ) {
    this.items = items;
  }

  /** Reads {@code {"queries":[{"id","kind":"olap"|"meta","request":{...}}]}}; rejects anything else. */
  public static QueryBatch parse( JsonNode body ) {
    JsonNode qs = body.path( "queries" );
    if ( !qs.isArray() || qs.isEmpty() ) {
      throw new Json.BadRequest( "Send at least one query" );
    }
    if ( qs.size() > MAX_QUERIES ) {
      throw new Json.BadRequest( "At most " + MAX_QUERIES + " queries per request" );
    }
    List<Item> items = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for ( JsonNode q : qs ) {
      String id = Json.required( q, "id" );
      if ( !ids.add( id ) ) {
        throw new Json.BadRequest( "Duplicate query id '" + id + "'" );
      }
      String ext = KINDS.get( Json.text( q, "kind", "" ) );
      if ( ext == null ) {
        throw new Json.BadRequest( "Query '" + id + "': kind must be one of " + KINDS.keySet() );
      }
      if ( !q.path( "request" ).isObject() ) {
        throw new Json.BadRequest( "Query '" + id + "': request must be an object" );
      }
      items.add( new Item( id, ext, q.path( "request" ).toString() ) );
    }
    return new QueryBatch( items );
  }

  int size() {
    return items.size();
  }

  /**
   * Runs every query on {@code pool} through {@code runner} and writes each line to {@code out} as it completes.
   * {@code wrap} gives each task the caller's context (session, security). Stops and cancels what is left if the
   * client goes away.
   */
  public void run( ExecutorService pool, Runner runner, java.util.function.UnaryOperator<Runnable> wrap, OutputStream out ) throws IOException {
    CompletionService<String> done = new ExecutorCompletionService<>( pool );
    List<Future<String>> futures = new ArrayList<>();
    for ( Item it : items ) {
      futures.add( done.submit( () -> {
        String[] line = new String[ 1 ];
        wrap.apply( () -> line[ 0 ] = answer( it, runner ) ).run();
        return line[ 0 ];
      } ) );
    }
    try {
      for ( int i = 0; i < items.size(); i++ ) {
        String line;
        try {
          line = done.take().get();
        } catch ( ExecutionException e ) {
          continue; // answer() never throws; a task can only fail here if the pool itself did
        }
        out.write( ( line + "\n" ).getBytes( StandardCharsets.UTF_8 ) );
        out.flush();
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      futures.forEach( f -> f.cancel( true ) );
    } catch ( IOException e ) {
      futures.forEach( f -> f.cancel( true ) );
      throw e;
    }
  }

  /** One NDJSON line for a query: its result, or its error with the status the plugin's endpoint would answer. */
  static String answer( Item it, Runner runner ) {
    try {
      String result = runner.run( it.extension, it.request );
      return "{\"id\":" + quote( it.id ) + ",\"status\":200,\"result\":" + ( result == null || result.isBlank() ? "null" : result ) + "}";
    } catch ( PluginQueries.Failure e ) {
      return error( it.id, e.status, e.getMessage() );
    } catch ( RuntimeException e ) {
      return error( it.id, 500, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage() );
    }
  }

  private static String error( String id, int status, String message ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "id", id );
    m.put( "status", status );
    m.put( "error", message == null ? "Query failed" : message );
    try {
      return Json.MAPPER.writeValueAsString( m );
    } catch ( IOException e ) {
      return "{\"id\":" + quote( id ) + ",\"status\":500,\"error\":\"Query failed\"}";
    }
  }

  private static String quote( String s ) {
    try {
      return Json.MAPPER.writeValueAsString( s );
    } catch ( IOException e ) {
      throw new IllegalStateException( e );
    }
  }
}
