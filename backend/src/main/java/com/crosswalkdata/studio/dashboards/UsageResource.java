/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Usage analytics and preview as role (CWBA-164).
 *
 * <ul>
 *   <li>{@code POST .../api/usage} {@code {path, events:[{type, widget?, ms?, parameter?, count?, action?, page?}]}}:
 *       an open dashboard records what happened (see {@link UsageStore} for what is kept). Only for a dashboard the
 *       caller can read; at most {@value #MAX_EVENTS} events a request.</li>
 *   <li>{@code GET .../api/usage/report?days=7}: administrators' report: per dashboard, views, viewers, load times
 *       (median and 95th percentile), filters used, and its widgets with their loads, load times and actions,
 *       marking those never shown or never used; slowest dashboards first; and the latest previews as role.</li>
 *   <li>{@code GET .../api/usage/roles}: the roles an administrator may preview as.</li>
 * </ul>
 */
@Path( "/studio-dashboards/api/usage" )
public class UsageResource {
  static final int MAX_EVENTS = 200;
  static final int MAX_BODY = 64 * 1024;
  static final int MAX_DAYS = 92;
  static final Set<String> TYPES = Set.of( "view", "load", "action", "filter", "page" );
  private static final Pattern TOKEN = Pattern.compile( "[\\p{L}\\p{N} ._:/()#&+-]{1,200}" );
  /** Widgets that show data or take input: the ones that can be unused. */
  static final Set<String> DATA_WIDGETS = Set.of( "analysis", "kpi", "report", "embed", "prompt" );

  private final UsageStore store;
  private final BooleanSupplier admin;
  private final Supplier<String> user;
  private final Predicate<String> canRead;
  private final Function<String, JsonNode> readDashboard;
  private final Supplier<Long> clock;

  public UsageResource() {
    this( UsageStore.SERVER, LoadTimeQueries::isAdmin, () -> {
      IPentahoSession s = PentahoSessionHolder.getSession();
      return s == null ? null : s.getName();
    }, path -> {
      IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
      return repo != null && repo.getFile( path ) != null;
    }, path -> {
      try {
        return DashboardRenderer.readRepositoryJson( path );
      } catch ( Exception e ) {
        return null;
      }
    }, System::currentTimeMillis );
  }

  UsageResource( UsageStore store, BooleanSupplier admin, Supplier<String> user, Predicate<String> canRead,
                 Function<String, JsonNode> readDashboard, Supplier<Long> clock ) {
    this.store = store;
    this.admin = admin;
    this.user = user;
    this.canRead = canRead;
    this.readDashboard = readDashboard;
    this.clock = clock;
  }

  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response record( String body ) {
    return doRecord( body ).response();
  }

  LoadTimeQueryResource.Reply doRecord( String body ) {
    String who = user.get();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "Too many usage records at once" );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    String path = Json.text( in, "path", "" );
    if ( !path.startsWith( "/" ) || !path.endsWith( ".xboard" ) || path.length() > 1024 || path.contains( ".." ) ) {
      return LoadTimeQueryResource.Reply.error( 400, "path must be a dashboard (.xboard)" );
    }
    JsonNode events = in.path( "events" );
    if ( !events.isArray() || events.size() > MAX_EVENTS ) {
      return LoadTimeQueryResource.Reply.error( 400, "events must be a list of at most " + MAX_EVENTS );
    }
    if ( !canRead.test( path ) ) {
      return LoadTimeQueryResource.Reply.error( 403, "That dashboard can't be read" );
    }
    long now = clock.get();
    List<ObjectNode> records = new ArrayList<>();
    for ( JsonNode e : events ) {
      ObjectNode r = record( e, who, path, now );
      if ( r != null ) {
        records.add( r );
      }
    }
    // a per-user daily cap, so a user calling this in a loop can't fill the disk
    int ok = store.admit( who, records.size(), now );
    if ( ok < records.size() ) {
      records = new ArrayList<>( records.subList( 0, ok ) );
    }
    store.append( records, now );
    return new LoadTimeQueryResource.Reply( 200, Map.of( "recorded", records.size() ) );
  }

  /** One checked record, or null for one that isn't valid: only known kinds and fields, short names, sane numbers. */
  static ObjectNode record( JsonNode e, String user, String path, long now ) {
    String type = Json.text( e, "type", "" );
    if ( !TYPES.contains( type ) ) {
      return null;
    }
    ObjectNode r = Json.MAPPER.createObjectNode();
    r.put( "at", now );
    r.put( "user", user );
    r.put( "path", path );
    r.put( "type", type );
    for ( String f : new String[] { "widget", "parameter", "action", "page" } ) {
      String v = Json.text( e, f, "" );
      if ( !v.isEmpty() ) {
        if ( !TOKEN.matcher( v ).matches() ) {
          return null;
        }
        r.put( f, v );
      }
    }
    if ( e.has( "ms" ) ) {
      long ms = e.path( "ms" ).asLong( -1 );
      if ( !e.path( "ms" ).isNumber() || ms < 0 || ms > 3_600_000 ) {
        return null;
      }
      r.put( "ms", ms );
    }
    if ( e.has( "count" ) ) {
      int c = e.path( "count" ).asInt( -1 );
      if ( !e.path( "count" ).isIntegralNumber() || c < 0 || c > 10_000 ) {
        return null;
      }
      r.put( "count", c );
    }
    if ( ( type.equals( "load" ) || type.equals( "action" ) ) && !r.has( "widget" ) ) {
      return null;
    }
    if ( type.equals( "filter" ) && !r.has( "parameter" ) ) {
      return null;
    }
    return r;
  }

  @GET
  @Path( "/report" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response report( @QueryParam( "days" ) Integer days ) {
    return doReport( days == null ? 7 : days ).response();
  }

  LoadTimeQueryResource.Reply doReport( int days ) {
    if ( !admin.getAsBoolean() ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can see dashboard usage" );
    }
    int d = Math.max( 1, Math.min( MAX_DAYS, days ) );
    Report rep = new Report();
    try {
      store.read( d, clock.get(), rep::add );
    } catch ( IOException e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't read the usage records" );
    }
    return new LoadTimeQueryResource.Reply( 200, rep.build( d, readDashboard ) );
  }

  @GET
  @Path( "/roles" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response roles() {
    try {
      return Json.ok( Map.of( "roles", Preview.roles( Preview.PLATFORM, () -> {
        IUserRoleListService r = PentahoSystem.get( IUserRoleListService.class );
        return r == null ? List.of() : r.getAllRoles();
      } ) ) );
    } catch ( Preview.Refused e ) {
      return Json.error( e.status, e.getMessage() );
    }
  }

  /** The report, built from the records as they are read. */
  static final class Report {
    static final class Widget {
      int loads;
      int actions;
      final List<Long> ms = new ArrayList<>();
    }

    static final class Dashboard {
      int views;
      final Set<String> viewers = new HashSet<>();
      final List<Long> ms = new ArrayList<>();
      final Map<String, Widget> widgets = new HashMap<>();
      final Map<String, Integer> filters = new TreeMap<>();
      final Set<String> pages = new HashSet<>();
    }

    final Map<String, Dashboard> dashboards = new HashMap<>();
    final List<Map<String, Object>> previews = new ArrayList<>();

    void add( JsonNode r ) {
      String path = Json.text( r, "path", "" );
      String type = Json.text( r, "type", "" );
      if ( type.equals( "preview" ) ) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put( "at", r.path( "at" ).asLong() );
        p.put( "admin", Json.text( r, "user", "" ) );
        p.put( "role", Json.text( r, "role", "" ) );
        p.put( "path", path );
        previews.add( p );
        return;
      }
      if ( path.isEmpty() ) {
        return;
      }
      Dashboard d = dashboards.computeIfAbsent( path, k -> new Dashboard() );
      String widget = Json.text( r, "widget", "" );
      switch ( type ) {
        case "view":
          d.views++;
          d.viewers.add( Json.text( r, "user", "" ) );
          if ( r.has( "ms" ) ) {
            d.ms.add( r.path( "ms" ).asLong() );
          }
          break;
        case "load": {
          Widget w = d.widgets.computeIfAbsent( widget, k -> new Widget() );
          w.loads++;
          if ( r.has( "ms" ) ) {
            w.ms.add( r.path( "ms" ).asLong() );
          }
          break;
        }
        case "action":
          d.widgets.computeIfAbsent( widget, k -> new Widget() ).actions++;
          break;
        case "filter":
          d.filters.merge( Json.text( r, "parameter", "" ), 1, Integer::sum );
          if ( !widget.isEmpty() ) {
            d.widgets.computeIfAbsent( widget, k -> new Widget() ).actions++; // a filter control used
          }
          break;
        case "page":
          d.pages.add( Json.text( r, "page", "" ) );
          break;
        default:
      }
    }

    static Long percentile( List<Long> values, double p ) {
      if ( values.isEmpty() ) {
        return null;
      }
      List<Long> s = new ArrayList<>( values );
      Collections.sort( s );
      int i = (int) Math.ceil( p * s.size() ) - 1;
      return s.get( Math.max( 0, Math.min( s.size() - 1, i ) ) );
    }

    Map<String, Object> build( int days, Function<String, JsonNode> readDashboard ) {
      List<Map<String, Object>> out = new ArrayList<>();
      for ( Map.Entry<String, Dashboard> e : dashboards.entrySet() ) {
        Dashboard d = e.getValue();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put( "path", e.getKey() );
        m.put( "views", d.views );
        m.put( "viewers", d.viewers.size() );
        m.put( "medianMs", percentile( d.ms, 0.5 ) );
        m.put( "p95Ms", percentile( d.ms, 0.95 ) );
        m.put( "filters", d.filters );
        // the dashboard's widgets now (read as the administrator): those never shown or never used are named
        JsonNode file = readDashboard.apply( e.getKey() );
        List<Map<String, Object>> widgets = new ArrayList<>();
        Set<String> listed = new HashSet<>();
        if ( file != null ) {
          m.put( "title", Json.text( file, "title", "" ) );
          for ( JsonNode w : file.path( "widgets" ) ) {
            String id = Json.text( w, "id", "" );
            String type = Json.text( w, "type", "" );
            if ( id.isEmpty() || !DATA_WIDGETS.contains( type ) ) {
              continue;
            }
            listed.add( id );
            widgets.add( widget( id, Json.text( w, "title", "" ), type, d.widgets.get( id ) ) );
          }
        } else {
          m.put( "missing", true );
        }
        for ( Map.Entry<String, Widget> w : d.widgets.entrySet() ) {
          if ( !listed.contains( w.getKey() ) ) {
            Map<String, Object> gone = widget( w.getKey(), "", "", w.getValue() );
            gone.put( "removed", true );
            widgets.add( gone );
          }
        }
        m.put( "widgets", widgets );
        m.put( "unused", widgets.stream().filter( w -> Boolean.TRUE.equals( w.get( "neverShown" ) ) || Boolean.TRUE.equals( w.get( "neverUsed" ) ) )
          .filter( w -> !Boolean.TRUE.equals( w.get( "removed" ) ) ).count() );
        out.add( m );
      }
      // slowest first (by the 95th percentile), then the most viewed
      out.sort( ( a, b ) -> {
        Long pa = (Long) a.get( "p95Ms" );
        Long pb = (Long) b.get( "p95Ms" );
        int c = Long.compare( pb == null ? -1 : pb, pa == null ? -1 : pa );
        return c != 0 ? c : Integer.compare( (Integer) b.get( "views" ), (Integer) a.get( "views" ) );
      } );
      previews.sort( ( a, b ) -> Long.compare( (Long) b.get( "at" ), (Long) a.get( "at" ) ) );
      Map<String, Object> r = new LinkedHashMap<>();
      r.put( "days", days );
      r.put( "dashboards", out );
      r.put( "previews", previews.size() > 100 ? previews.subList( 0, 100 ) : previews );
      return r;
    }

    private static Map<String, Object> widget( String id, String title, String type, Widget w ) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "id", id );
      m.put( "title", title );
      m.put( "type", type );
      int loads = w == null ? 0 : w.loads;
      int actions = w == null ? 0 : w.actions;
      m.put( "loads", loads );
      m.put( "actions", actions );
      m.put( "medianMs", w == null ? null : percentile( w.ms, 0.5 ) );
      m.put( "p95Ms", w == null ? null : percentile( w.ms, 0.95 ) );
      m.put( "neverShown", loads == 0 );
      m.put( "neverUsed", loads > 0 && actions == 0 );
      return m;
    }
  }
}
