/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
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
import java.util.concurrent.TimeUnit;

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
 *
 * <p>With a {@link Cache} (CWBA-161), a query answered from it has {@code "cachedAt"} (ms since 1970, when its
 * result was computed) on its line. A query sent with {@code "fresh": true} (the widget is being refreshed) always
 * runs, and its result replaces the cached one.</p>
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

  /** Where results may be kept between requests (CWBA-161): {@link ResultCache} on the server. */
  public interface Cache {
    /**
     * The cache's answer for one query, asked on the pool thread in the caller's context; null when this query is
     * not cached at all. {@code fresh}: don't serve a cached result, only keep the new one.
     */
    Lookup lookup( String extension, String request, boolean fresh );

    /** A cached result, or a place to keep the result once the query has run. */
    interface Lookup {
      /** The cached result, or null when the query must run. */
      String result();

      /** When the cached result was computed (ms since 1970). */
      long cachedAt();

      /** Keeps the result of the query that ran. */
      void store( String result );
    }
  }

  /** One query of the batch. */
  static final class Item {
    final String id;
    final String extension;
    final String request;
    final boolean fresh;

    Item( String id, String extension, String request, boolean fresh ) {
      this.id = id;
      this.extension = extension;
      this.request = request;
      this.fresh = fresh;
    }
  }

  private final List<Item> items;

  private QueryBatch( List<Item> items ) {
    this.items = items;
  }

  /** Reads {@code {"queries":[{"id","kind":"olap"|"meta","request":{...},"fresh"?:true}]}}; rejects anything else. */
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
      items.add( new Item( id, ext, q.path( "request" ).toString(), q.path( "fresh" ).asBoolean( false ) ) );
    }
    return new QueryBatch( items );
  }

  int size() {
    return items.size();
  }

  /**
   * How a batch shares the server (review of #14): at most {@code parallel} of its queries run at once, so one
   * dashboard can't hold every pool thread, and a query that runs longer than {@code timeoutMs} is answered
   * {@code 504} (its widget shows an error instead of a spinner) and interrupted.
   */
  public static final class Limits {
    final int parallel;
    final long timeoutMs;

    public Limits( int parallel, long timeoutMs ) {
      if ( parallel < 1 || timeoutMs < 1 ) {
        throw new IllegalArgumentException( "parallel and timeoutMs must be positive" );
      }
      this.parallel = parallel;
      this.timeoutMs = timeoutMs;
    }
  }

  /** 4 at once, 120 s each. */
  public static final Limits DEFAULT_LIMITS = new Limits( 4, 120_000 );

  /** {@link #run(ExecutorService, Runner, java.util.function.UnaryOperator, OutputStream, Limits)} with {@link #DEFAULT_LIMITS}. */
  public void run( ExecutorService pool, Runner runner, java.util.function.UnaryOperator<Runnable> wrap, OutputStream out ) throws IOException {
    run( pool, runner, wrap, out, DEFAULT_LIMITS );
  }

  /**
   * Runs the queries on {@code pool} through {@code runner}, {@code limits.parallel} at a time, and writes each line
   * to {@code out} as it completes. Every query gets exactly one line. {@code wrap} gives each task the caller's
   * context (session, security). Stops and cancels what is left if the client goes away.
   */
  public void run( ExecutorService pool, Runner runner, java.util.function.UnaryOperator<Runnable> wrap, OutputStream out, Limits limits ) throws IOException {
    run( pool, runner, wrap, out, limits, null );
  }

  /** As above, answering from and keeping results in {@code cache} when it isn't null (CWBA-161). */
  public void run( ExecutorService pool, Runner runner, java.util.function.UnaryOperator<Runnable> wrap, OutputStream out, Limits limits, Cache cache ) throws IOException {
    CompletionService<String> done = new ExecutorCompletionService<>( pool );
    Map<Future<String>, Item> running = new LinkedHashMap<>();
    Map<Future<String>, Long> deadlines = new HashMap<>();
    java.util.Iterator<Item> waiting = items.iterator();
    int answered = 0;
    try {
      while ( answered < items.size() ) {
        while ( running.size() < limits.parallel && waiting.hasNext() ) {
          Item it = waiting.next();
          Future<String> f = done.submit( () -> {
            String[] line = new String[ 1 ];
            wrap.apply( () -> line[ 0 ] = answer( it, runner, cache ) ).run();
            return line[ 0 ];
          } );
          running.put( f, it );
          deadlines.put( f, System.currentTimeMillis() + limits.timeoutMs );
        }
        long next = deadlines.values().stream().min( Long::compare ).orElseThrow();
        Future<String> f = done.poll( Math.max( 0, next - System.currentTimeMillis() ), TimeUnit.MILLISECONDS );
        if ( f == null ) {
          // the oldest running query is past its deadline: answer 504 for it, interrupt it and free its slot
          long now = System.currentTimeMillis();
          for ( java.util.Iterator<Map.Entry<Future<String>, Item>> i = running.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Future<String>, Item> e = i.next();
            if ( deadlines.get( e.getKey() ) <= now ) {
              e.getKey().cancel( true );
              deadlines.remove( e.getKey() );
              i.remove();
              write( out, error( e.getValue().id, 504, "The query didn’t finish within " + limits.timeoutMs / 1000 + " s and was stopped" ) );
              answered++;
            }
          }
          continue;
        }
        Item it = running.remove( f );
        deadlines.remove( f );
        if ( it == null ) {
          continue; // a query already answered 504, finishing (or cancelled) late
        }
        String line;
        try {
          line = f.get();
        } catch ( ExecutionException | java.util.concurrent.CancellationException e ) {
          line = error( it.id, 500, "The query could not be run" );
        }
        write( out, line );
        answered++;
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      running.keySet().forEach( f -> f.cancel( true ) );
    } catch ( IOException e ) {
      running.keySet().forEach( f -> f.cancel( true ) );
      throw e;
    }
  }

  private static void write( OutputStream out, String line ) throws IOException {
    out.write( ( line + "\n" ).getBytes( StandardCharsets.UTF_8 ) );
    out.flush();
  }

  /** One NDJSON line for a query: its result, or its error with the status the plugin's endpoint would answer. */
  static String answer( Item it, Runner runner ) {
    return answer( it, runner, null );
  }

  /**
   * As above, from {@code cache} when it has the result (the line then says when it was computed), else running the
   * query and keeping a successful result there. A cache that fails is passed by: the query just runs.
   */
  static String answer( Item it, Runner runner, Cache cache ) {
    Cache.Lookup cached = null;
    if ( cache != null ) {
      try {
        cached = cache.lookup( it.extension, it.request, it.fresh );
        String hit = cached == null ? null : cached.result();
        if ( hit != null ) {
          return "{\"id\":" + quote( it.id ) + ",\"status\":200,\"cachedAt\":" + cached.cachedAt() + ",\"result\":" + hit + "}";
        }
      } catch ( RuntimeException e ) {
        cached = null;
      }
    }
    try {
      String result = runner.run( it.extension, it.request );
      if ( cached != null && result != null && !result.isBlank() ) {
        try {
          cached.store( result );
        } catch ( RuntimeException e ) {
          // not kept; the answer is still good
        }
      }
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
