/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.util.Json;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Event-driven refresh and live tiles (CWBA-159).
 *
 * <p>{@code GET /pentaho/plugin/studio-dashboards/api/events?topic=...&topic=...} streams the topics' events as
 * server-sent events ({@code text/event-stream}); see {@link EventHub} for the topics. Each topic is checked as the
 * caller when the stream opens, and those they may not listen to are left out; the first event, {@code ready}, lists
 * the ones accepted:</p>
 * <ul>
 *   <li>{@code etl:*} and {@code olap:flush}: anyone signed in (they say only that something happened);</li>
 *   <li>{@code meta:<domain>}: who may read the domain;</li>
 *   <li>{@code file:<path>}: who may read the file;</li>
 *   <li>{@code live:<channel>}: the roles settings.xml {@code live-channels} gives the channel, and administrators.</li>
 * </ul>
 * <p>A stream ends after {@code events-stream-minutes} (10) and the browser reconnects with Last-Event-ID, missing
 * nothing; a comment is sent every 15 s to keep proxies from closing it. At most {@code events-max-streams} (50)
 * streams are open at once (each holds a server thread); more are answered 503 and those dashboards fall back to
 * their timers.</p>
 *
 * <p>{@code POST .../api/events} publishes: {@code {"event":"nightly-load"}} (topic {@code etl:nightly-load}, e.g. a
 * PDI job's last step) or {@code {"channel":"orders","value":12.5,"at":ms?}} (a live tile point). Administrators and
 * the roles in settings.xml {@code event-publisher-roles} may publish.</p>
 */
@Path( "/studio-dashboards/api/events" )
public class EventsResource {
  private static final Log LOG = LogFactory.getLog( EventsResource.class );

  static final long HEARTBEAT_MS = 15_000;
  static final int MAX_TOPICS = 100;
  private static final AtomicInteger OPEN = new AtomicInteger();

  static String setting( String name, String dflt ) {
    try {
      String v = PentahoSystem.getSystemSetting( SystemResource.SETTINGS, name, dflt );
      return v == null ? dflt : v.trim();
    } catch ( RuntimeException e ) {
      return dflt;
    }
  }

  static long longSetting( String name, long dflt ) {
    try {
      long v = Long.parseLong( setting( name, "" ) );
      return v > 0 ? v : dflt;
    } catch ( NumberFormatException e ) {
      return dflt;
    }
  }

  @GET
  public Response listen( @QueryParam( "topic" ) List<String> topics, @HeaderParam( "Last-Event-ID" ) String lastEventId,
                          @QueryParam( "lastEventId" ) String lastEventIdParam ) {
    Caller caller = Caller.current();
    if ( caller == null ) {
      return Json.error( 401, "Sign in to listen for dashboard events" );
    }
    if ( topics == null || topics.isEmpty() || topics.size() > MAX_TOPICS ) {
      return Json.error( 400, "Name between 1 and " + MAX_TOPICS + " topics" );
    }
    Set<String> accepted = accepted( topics, caller, PLATFORM_ACCESS, setting( "live-channels", "" ) );
    if ( accepted.isEmpty() ) {
      return Json.error( 403, "None of these topics can be listened to" );
    }
    int max = (int) longSetting( "events-max-streams", 50 );
    if ( OPEN.incrementAndGet() > max ) {
      OPEN.decrementAndGet();
      return Response.status( 503 ).header( "Retry-After", "60" ).type( MediaType.APPLICATION_JSON )
        .entity( "{\"error\":\"Too many dashboards are listening for events; this one refreshes on its timer\"}" ).build();
    }
    long last = parseId( lastEventId != null ? lastEventId : lastEventIdParam );
    long until = System.currentTimeMillis() + longSetting( "events-stream-minutes", 10 ) * 60_000;
    EventHub.Listener listener = EventHub.INSTANCE.listen( accepted, last );
    SourceWatch.ensureRunning( () -> longSetting( "events-poll-seconds", 5 ) );
    StreamingOutput stream = out -> {
      try ( EventHub.Listener l = listener ) {
        stream( l, accepted, out, until, HEARTBEAT_MS );
      } finally {
        OPEN.decrementAndGet();
      }
    };
    return Response.ok( stream, "text/event-stream" ).header( "Cache-Control", "no-store" ).header( "X-Accel-Buffering", "no" ).build();
  }

  static long parseId( String s ) {
    try {
      return s == null ? 0 : Math.max( 0, Long.parseLong( s.trim() ) );
    } catch ( NumberFormatException e ) {
      return 0;
    }
  }

  /** Writes the stream until {@code until}, the client goes away, or the listener is dropped. */
  static void stream( EventHub.Listener l, Set<String> accepted, OutputStream out, long until, long heartbeatMs ) throws IOException {
    write( out, "retry: 5000\nevent: ready\ndata: " + Json.MAPPER.writeValueAsString( Map.of( "topics", accepted ) ) + "\n\n" );
    try {
      for ( long now = System.currentTimeMillis(); now < until; now = System.currentTimeMillis() ) {
        EventHub.Event e = l.next( Math.min( heartbeatMs, until - now ) );
        if ( e == null ) {
          write( out, ": keep-alive\n\n" );
          continue;
        }
        write( out, "id: " + e.id + "\nevent: " + e.topic + "\ndata: " + withAt( e ) + "\n\n" );
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
    } catch ( EventHub.Dropped e ) {
      // fell behind: end the stream; the browser reconnects and catches up from the kept events
    }
  }

  /** The event's data with its time added: {@code {...,"at":ms}}. */
  static String withAt( EventHub.Event e ) {
    String d = e.data.trim();
    String at = "\"at\":" + e.at;
    if ( d.equals( "{}" ) ) {
      return "{" + at + "}";
    }
    return d.contains( "\"at\"" ) ? d : d.substring( 0, d.length() - 1 ) + "," + at + "}";
  }

  private static void write( OutputStream out, String s ) throws IOException {
    out.write( s.getBytes( StandardCharsets.UTF_8 ) );
    out.flush();
  }

  /** Who is asking: name, roles and whether they administer the server. */
  static final class Caller {
    final String name;
    final Set<String> roles;
    final boolean admin;

    Caller( String name, Set<String> roles, boolean admin ) {
      this.name = name;
      this.roles = roles;
      this.admin = admin;
    }

    static Caller current() {
      Authentication auth = SecurityContextHolder.getContext().getAuthentication();
      IPentahoSession session = PentahoSessionHolder.getSession();
      if ( auth == null || !auth.isAuthenticated() || session == null || session.getName() == null || !session.getName().equals( auth.getName() ) ) {
        return null;
      }
      Set<String> roles = new HashSet<>();
      for ( GrantedAuthority a : auth.getAuthorities() ) {
        roles.add( a.getAuthority() );
      }
      return new Caller( auth.getName(), roles, LoadTimeQueries.isAdmin() );
    }
  }

  /** Checks only the server can make: may the caller read this domain, this file. */
  interface Access {
    boolean domain( String domain );

    boolean file( String path );
  }

  /** The topics of {@code asked} this caller may listen to, in order, without repeats. */
  static Set<String> accepted( List<String> asked, Caller caller, Access access, String liveChannels ) {
    Map<String, Set<String>> channels = channels( liveChannels );
    Set<String> out = new LinkedHashSet<>();
    for ( String t : asked ) {
      if ( !EventHub.validTopic( t ) || out.contains( t ) ) {
        continue;
      }
      String name = t.substring( t.indexOf( ':' ) + 1 );
      boolean ok;
      if ( t.startsWith( "etl:" ) || t.equals( "olap:flush" ) ) {
        ok = true;
      } else if ( t.startsWith( "meta:" ) ) {
        ok = safely( access::domain, name );
      } else if ( t.startsWith( "file:" ) ) {
        ok = safely( access::file, name );
      } else if ( t.startsWith( "live:" ) ) {
        Set<String> roles = channels.get( name );
        ok = caller.admin || roles != null && ( roles.contains( "Authenticated" ) || roles.stream().anyMatch( caller.roles::contains ) );
      } else {
        ok = false;
      }
      if ( ok ) {
        out.add( t );
      }
    }
    return out;
  }

  private static boolean safely( Predicate<String> check, String name ) {
    try {
      return check.test( name );
    } catch ( RuntimeException e ) {
      return false;
    }
  }

  /** settings.xml {@code live-channels}: {@code orders:Sales|Operations, temps:Authenticated}. */
  static Map<String, Set<String>> channels( String setting ) {
    Map<String, Set<String>> m = new LinkedHashMap<>();
    if ( setting == null ) {
      return m;
    }
    for ( String part : setting.split( "," ) ) {
      int c = part.indexOf( ':' );
      if ( c <= 0 ) {
        continue;
      }
      String name = part.substring( 0, c ).trim();
      if ( !EventHub.NAME.matcher( name ).matches() ) {
        continue;
      }
      Set<String> roles = new LinkedHashSet<>();
      for ( String r : part.substring( c + 1 ).split( "\\|" ) ) {
        if ( !r.isBlank() ) {
          roles.add( r.trim() );
        }
      }
      m.put( name, roles );
    }
    return m;
  }

  /** Whether the caller may publish: administrators, and the roles in settings.xml {@code event-publisher-roles}. */
  static boolean mayPublish( Caller caller, String publisherRoles ) {
    if ( caller == null ) {
      return false;
    }
    if ( caller.admin ) {
      return true;
    }
    for ( String r : publisherRoles == null ? new String[ 0 ] : publisherRoles.split( "[,|]" ) ) {
      if ( !r.isBlank() && caller.roles.contains( r.trim() ) ) {
        return true;
      }
    }
    return false;
  }

  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  public Response publish( String body ) {
    Caller caller = Caller.current();
    if ( !mayPublish( caller, setting( "event-publisher-roles", "" ) ) ) {
      return Json.error( caller == null ? 401 : 403, "Only administrators and event publishers can publish dashboard events" );
    }
    try {
      EventHub.Event e = publish( EventHub.INSTANCE, Json.parse( body ), System.currentTimeMillis() );
      LOG.info( "Studio Dashboards: " + caller.name + " published " + e.topic );
      return Json.ok( Map.of( "id", e.id, "topic", e.topic ) );
    } catch ( Json.BadRequest e ) {
      return Json.error( 400, e.getMessage() );
    }
  }

  /** {@code {"event":name}} or {@code {"channel":name,"value":n,"at"?:ms}}: what goes on the hub, nothing more. */
  static EventHub.Event publish( EventHub hub, JsonNode in, long now ) {
    if ( in.hasNonNull( "event" ) ) {
      String name = in.path( "event" ).asText();
      if ( !EventHub.NAME.matcher( name ).matches() ) {
        throw new Json.BadRequest( "event: letters, digits, '.', '-' or '_', at most 64" );
      }
      return hub.publish( "etl:" + name, "{}" );
    }
    if ( in.hasNonNull( "channel" ) ) {
      String name = in.path( "channel" ).asText();
      if ( !EventHub.NAME.matcher( name ).matches() ) {
        throw new Json.BadRequest( "channel: letters, digits, '.', '-' or '_', at most 64" );
      }
      JsonNode v = in.path( "value" );
      if ( !v.isNumber() || !Double.isFinite( v.asDouble() ) ) {
        throw new Json.BadRequest( "value must be a number" );
      }
      long at = in.path( "at" ).isIntegralNumber() ? in.path( "at" ).asLong() : now;
      return hub.publish( "live:" + name, "{\"value\":" + v.asDouble() + ",\"at\":" + at + "}" );
    }
    throw new Json.BadRequest( "Send {\"event\":name} or {\"channel\":name,\"value\":number}" );
  }

  /** On the server: the metadata repository's own check, and reading the file as the caller. */
  static final Access PLATFORM_ACCESS = new Access() {
    @Override
    public boolean domain( String domain ) {
      try {
        Class<?> api = Class.forName( "org.pentaho.metadata.repository.IMetadataDomainRepository", true, ICacheManager.class.getClassLoader() );
        Object repo = PentahoSystem.get( api, PentahoSessionHolder.getSession() );
        return repo != null && Boolean.TRUE.equals( repo.getClass().getMethod( "hasAccessFor", String.class ).invoke( repo, domain ) );
      } catch ( ReflectiveOperationException | LinkageError e ) {
        return false;
      }
    }

    @Override
    public boolean file( String path ) {
      IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
      return repo != null && repo.getFile( path ) != null;
    }
  };

  /** Stops the watcher when the plugin unloads. */
  static void shutdown() {
    SourceWatch.shutdown();
  }
}
