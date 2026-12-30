/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * /pentaho/plugin/studio-dashboards/api/load-queries (CWBA-189): administrators' named load-time queries
 * ({@link LoadTimeQueries}).
 *
 * <ul>
 *   <li>{@code GET} lists them: id, name and connection for everyone, the SQL for administrators only, plus whether
 *   the caller is an administrator.</li>
 *   <li>{@code PUT} replaces the list (administrators only).</li>
 *   <li>{@code POST /test} runs unsaved SQL (administrators only), for the editor's Test button.</li>
 *   <li>{@code POST /{id}/run} runs a saved query for any signed-in user and answers the load time, which is all a
 *   dashboard's badges need.</li>
 * </ul>
 */
@Path( "/studio-dashboards/api/load-queries" )
public class LoadTimeQueryResource {
  private static final Log LOG = LogFactory.getLog( LoadTimeQueryResource.class );

  private final LoadTimeQueries.Store store;
  private final LoadTimeQueries.Connections connections;
  private final BooleanSupplier admin;
  private final RunCache cache;

  public LoadTimeQueryResource() {
    this( LoadTimeQueries.REPOSITORY, LoadTimeQueries.PENTAHO_CONNECTIONS, LoadTimeQueries::isAdmin, CACHE );
  }

  LoadTimeQueryResource( LoadTimeQueries.Store store, LoadTimeQueries.Connections connections, BooleanSupplier admin ) {
    this( store, connections, admin, new RunCache( 60_000, System::currentTimeMillis ) );
  }

  LoadTimeQueryResource( LoadTimeQueries.Store store, LoadTimeQueries.Connections connections, BooleanSupplier admin, RunCache cache ) {
    this.store = store;
    this.connections = connections;
    this.admin = admin;
    this.cache = cache;
  }

  /** A status and a JSON body: what each endpoint answers, without needing a JAX-RS runtime (tests). */
  static final class Reply {
    final int status;
    final Object body;

    Reply( int status, Object body ) {
      this.status = status;
      this.body = body;
    }

    static Reply error( int status, String message ) {
      return new Reply( status, Map.of( "error", message ) );
    }

    Response response() {
      return status == 200 ? Json.ok( body ) : Json.error( status, String.valueOf( ( (Map<?, ?>) body ).get( "error" ) ) );
    }
  }

  @GET
  @Produces( MediaType.APPLICATION_JSON )
  public Response list() {
    return doList().response();
  }

  @PUT
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response save( String body ) {
    return doSave( body ).response();
  }

  @POST
  @Path( "/test" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response test( String body ) {
    return doTest( body ).response();
  }

  @POST
  @Path( "/{id}/run" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response run( @PathParam( "id" ) String id ) {
    return doRun( id ).response();
  }

  Reply doList() {
    boolean isAdmin = admin.getAsBoolean();
    try {
      List<Map<String, Object>> out = new ArrayList<>();
      for ( LoadTimeQueries.Query q : LoadTimeQueries.list( store ) ) {
        out.add( q.toJson( isAdmin ) );
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "admin", isAdmin );
      m.put( "queries", out );
      return new Reply( 200, m );
    } catch ( Exception e ) {
      LOG.warn( "Couldn't read the load-time queries", e );
      // repository details only for administrators
      return Reply.error( 500, "Couldn't read the load-time queries" + ( isAdmin ? ": " + e.getMessage() : "" ) );
    }
  }

  Reply doSave( String body ) {
    if ( !admin.getAsBoolean() ) {
      return Reply.error( 403, "Only administrators can change load-time queries" );
    }
    try {
      List<LoadTimeQueries.Query> queries = LoadTimeQueries.parse( Json.parse( body ) );
      List<Map<String, Object>> out = new ArrayList<>();
      queries.forEach( q -> out.add( q.toJson( true ) ) );
      store.write( Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString( Map.of( "queries", out ) ) );
      return new Reply( 200, Map.of( "admin", true, "queries", out ) );
    } catch ( Json.BadRequest e ) {
      return Reply.error( 400, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Couldn't save the load-time queries", e );
      return Reply.error( 500, "Couldn't save the load-time queries: " + e.getMessage() );
    }
  }

  Reply doTest( String body ) {
    if ( !admin.getAsBoolean() ) {
      return Reply.error( 403, "Only administrators can run unsaved SQL" );
    }
    try {
      var req = Json.parse( body );
      LoadTimeQueries.Query q = new LoadTimeQueries.Query( "test", "test", Json.required( req, "connection" ), LoadTimeQueries.sql( Json.text( req, "sql", "" ) ) );
      return answer( LoadTimeQueries.run( q, connections ) );
    } catch ( Json.BadRequest e ) {
      return Reply.error( 400, e.getMessage() );
    } catch ( Exception e ) {
      return Reply.error( 422, "The query failed: " + rootMessage( e ) );
    }
  }

  Reply doRun( String id ) {
    try {
      Date at = runById( id, store, connections, cache );
      return answer( at );
    } catch ( NoSuchQuery e ) {
      return Reply.error( 404, "There is no load-time query “" + id + "”" );
    } catch ( Untrusted e ) {
      LOG.warn( "Not running load-time query " + id + ": " + e.getMessage() );
      return Reply.error( 409, admin.getAsBoolean() ? e.getMessage() : "The load-time query “" + id + "” can't run until an administrator saves the queries again" );
    } catch ( Exception e ) {
      LOG.warn( "Load-time query " + id + " failed", e );
      // the SQL, connection and database details are the administrator's; users get a short reason
      return Reply.error( 422, "The load-time query “" + id + "” failed" + ( admin.getAsBoolean() ? ": " + rootMessage( e ) : "" ) );
    }
  }

  /** No saved query has that id. */
  static final class NoSuchQuery extends Exception {
    NoSuchQuery( String id ) {
      super( "There is no load-time query '" + id + "'" );
    }
  }

  /** The stored list's permissions were changed, so it may hold SQL an administrator didn't write. */
  static final class Untrusted extends Exception {
    Untrusted() {
      super( "The load-time query list's permissions were changed (it must be administrators only); save the queries again to restore them" );
    }
  }

  /**
   * Answers for a minute: every viewer's dashboard asks for the load time (badges refresh every 5 minutes), so the
   * database sees at most one run per query a minute, and one at a time. Keyed by the query's SQL and connection too,
   * so a saved change runs at once.
   */
  static final RunCache CACHE = new RunCache( 60_000, System::currentTimeMillis );

  /** A saved query's load time; also used by the PDF footer. */
  static Date runById( String id, LoadTimeQueries.Store store, LoadTimeQueries.Connections connections ) throws Exception {
    return runById( id, store, connections, CACHE );
  }

  static Date runById( String id, LoadTimeQueries.Store store, LoadTimeQueries.Connections connections, RunCache cache ) throws Exception {
    LoadTimeQueries.Query q = LoadTimeQueries.find( LoadTimeQueries.list( store ), id );
    if ( q == null ) {
      throw new NoSuchQuery( id );
    }
    if ( !store.trusted() ) {
      throw new Untrusted();
    }
    return cache.get( q.id + '\u0000' + q.connection + '\u0000' + q.sql, () -> LoadTimeQueries.run( q, connections ) );
  }

  /** Recent answers per key, computed once at a time per key; failures aren't kept. */
  static final class RunCache {
    private final long ttlMs;
    private final java.util.function.LongSupplier clock;
    private final java.util.concurrent.ConcurrentHashMap<String, Object> locks = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, Object[]> answers = new java.util.concurrent.ConcurrentHashMap<>();

    RunCache( long ttlMs, java.util.function.LongSupplier clock ) {
      this.ttlMs = ttlMs;
      this.clock = clock;
    }

    Date get( String key, java.util.concurrent.Callable<Date> run ) throws Exception {
      Object[] hit = answers.get( key );
      if ( hit != null && clock.getAsLong() - (Long) hit[ 0 ] < ttlMs ) {
        return (Date) hit[ 1 ];
      }
      synchronized ( locks.computeIfAbsent( key, k -> new Object() ) ) {
        hit = answers.get( key );
        if ( hit != null && clock.getAsLong() - (Long) hit[ 0 ] < ttlMs ) {
          return (Date) hit[ 1 ];
        }
        Date at = run.call();
        answers.put( key, new Object[] { clock.getAsLong(), at } );
        return at;
      }
    }
  }

  /** {"loadedAt":"yyyy-MM-ddTHH:mm:ss"} in the server's time, like the reporting plugin's dates, or null. */
  private static Reply answer( Date at ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "loadedAt", at == null ? null : new SimpleDateFormat( "yyyy-MM-dd'T'HH:mm:ss" ).format( at ) );
    return new Reply( 200, m );
  }

  private static String rootMessage( Throwable e ) {
    Throwable t = e;
    while ( t.getCause() != null && t.getCause() != t ) {
      t = t.getCause();
    }
    return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
  }
}
