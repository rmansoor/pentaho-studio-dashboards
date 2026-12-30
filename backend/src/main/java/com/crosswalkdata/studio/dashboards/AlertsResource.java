/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.common.UserEmail;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Smart alerts (CWBA-158), the parts that aren't the scheduler's.
 * <ul>
 *   <li>GET api/alerts/me[?path=]: the caller's own alert address ({@code email}: their setting; {@code fromSignOn}:
 *   whether a verified single sign-on address is used instead), how many alerts they have and the most they may, and
 *   with a dashboard's path the widgets there they have alerts on</li>
 *   <li>PUT api/alerts/me {@code {"email"}}: sets the caller's own address (one plain address, or empty)</li>
 *   <li>POST api/alerts/preview {@code {"path", "alert": {"kind": "anomaly"|"kpi", ...}, "params"?}}: the Test button:
 *   runs the alert now as the caller on a dashboard they can read and answers what it finds. Counts toward the
 *   caller's evaluations per hour and has its own, smaller, hourly limit.</li>
 *   <li>GET api/alerts/groups: the roles the caller may send group alerts to (CWBA-809, {@link GroupAlert}): roles an
 *   administrator allows that the caller is in (every allowed role for an administrator); never a role they aren't in</li>
 *   <li>GET / PUT api/alerts/group-stop?job= ({@code {"job", "stop": true|false}}): a member stops, or starts again, a
 *   group alert sent to them. Who is stopping is always the signed-in user, never something in the request, so no one
 *   stops another's alerts; anyone who isn't a member of the alert's group gets 404.</li>
 * </ul>
 * Alerts themselves are schedules of the dashboard, made, listed and deleted through the platform's scheduler.
 */
@Path( "/studio-dashboards/api/alerts" )
public class AlertsResource {
  private static final Log LOG = LogFactory.getLog( AlertsResource.class );
  static final int MAX_BODY = 16 * 1024;

  /** The platform pieces, replaceable in tests. */
  interface Platform {
    String user();

    Optional<String> own();

    Optional<String> address();

    void setOwn( String email );

    List<String> alertJobs( String user );

    /** The widgets of this dashboard the user has alerts on. */
    java.util.Set<String> alertWidgets( String user, String path );

    /** The dashboard, read as the caller; throws when they can't read it. */
    JsonNode dashboard( String path ) throws Exception;
  }

  static final Platform PLATFORM = new Platform() {
    @Override
    public String user() {
      return AlertRunner.PLATFORM.user();
    }

    @Override
    public Optional<String> own() {
      return UserEmail.own();
    }

    @Override
    public Optional<String> address() {
      return UserEmail.forCurrentUser();
    }

    @Override
    public void setOwn( String email ) {
      UserEmail.setOwn( email );
    }

    @Override
    public List<String> alertJobs( String user ) {
      return AlertRunner.alertJobs( user );
    }

    @Override
    public java.util.Set<String> alertWidgets( String user, String path ) {
      return AlertRunner.alertWidgets( user, path );
    }

    @Override
    public JsonNode dashboard( String path ) throws Exception {
      return DashboardRenderer.readRepositoryJson( path );
    }
  };

  private final Platform platform;
  private final AlertState state;
  private final SmartAlert.Sources sources;
  private final Supplier<AnomalyDetector.Settings> detector;
  private final Supplier<AlertState.Limits> limits;
  private final GroupAlert.Platform groups;
  private final java.util.function.Function<String, String[]> findJob;

  public AlertsResource() {
    this( PLATFORM, AlertState.server(), SmartAlert.Sources.PLATFORM, AlertRunner::detectorSettings, AlertRunner::limitSettings, GroupAlert.PLATFORM, GroupAlert::findJob );
  }

  AlertsResource( Platform platform, AlertState state, SmartAlert.Sources sources, Supplier<AnomalyDetector.Settings> detector, Supplier<AlertState.Limits> limits ) {
    this( platform, state, sources, detector, limits, null, job -> null );
  }

  AlertsResource( Platform platform, AlertState state, SmartAlert.Sources sources, Supplier<AnomalyDetector.Settings> detector, Supplier<AlertState.Limits> limits,
                  GroupAlert.Platform groups, java.util.function.Function<String, String[]> findJob ) {
    this.groups = groups;
    this.findJob = findJob;
    this.platform = platform;
    this.state = state;
    this.sources = sources;
    this.detector = detector;
    this.limits = limits;
  }

  @GET
  @Path( "/me" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response me( @jakarta.ws.rs.QueryParam( "path" ) String path ) {
    return meReply( path ).response();
  }

  LoadTimeQueryResource.Reply meReply() {
    return meReply( null );
  }

  LoadTimeQueryResource.Reply meReply( String path ) {
    String user = platform.user();
    if ( user == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Optional<String> own = platform.own();
    Optional<String> address = platform.address();
    List<String> jobs = platform.alertJobs( user );
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "email", own.orElse( "" ) );
    m.put( "fromSignOn", own.isEmpty() && address.isPresent() );
    m.put( "address", address.orElse( "" ) );
    m.put( "alerts", jobs == null ? null : jobs.size() );
    m.put( "maxAlerts", limits.get().alertsPerUser );
    // the caller's own alerts on this dashboard, for the bell on their widgets
    if ( path != null && path.startsWith( "/" ) && path.endsWith( ".xboard" ) && path.length() <= 1000 ) {
      m.put( "widgets", platform.alertWidgets( user, path ) );
    }
    return new LoadTimeQueryResource.Reply( 200, m );
  }

  @PUT
  @Path( "/me" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response setMe( String body ) {
    return setMeReply( body ).response();
  }

  LoadTimeQueryResource.Reply setMeReply( String body ) {
    if ( platform.user() == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    if ( body == null || body.length() > 1024 ) {
      return LoadTimeQueryResource.Reply.error( 413, "The request is too large" );
    }
    String email;
    try {
      email = Json.text( Json.parse( body ), "email", "" ).trim();
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    if ( !email.isEmpty() && !UserEmail.valid( email ) ) {
      return LoadTimeQueryResource.Reply.error( 400, "Enter one email address, like name@example.com" );
    }
    try {
      platform.setOwn( email );
    } catch ( Exception e ) {
      LOG.warn( "Smart alerts: couldn't save a user's address", e );
      return LoadTimeQueryResource.Reply.error( 500, "The address couldn't be saved" );
    }
    return meReply();
  }

  @POST
  @Path( "/preview" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response preview( String body ) {
    return previewReply( body ).response();
  }

  LoadTimeQueryResource.Reply previewReply( String body ) {
    String user = platform.user();
    if ( user == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "The request is too large" );
    }
    JsonNode in;
    SmartAlert.Config c;
    try {
      in = Json.parse( body );
      String kind = Json.text( in.path( "alert" ), "kind", "" );
      if ( !"anomaly".equals( kind ) && !"kpi".equals( kind ) ) {
        return LoadTimeQueryResource.Reply.error( 400, "An alert is for unusual changes or a threshold" );
      }
      c = SmartAlert.fromJson( kind, in.path( "alert" ) );
    } catch ( SmartAlert.Refused e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    String path = Json.text( in, "path", "" );
    if ( !path.startsWith( "/" ) || !path.endsWith( ".xboard" ) || path.length() > 1000 ) {
      return LoadTimeQueryResource.Reply.error( 400, "Name a dashboard" );
    }
    JsonNode dash;
    try {
      dash = platform.dashboard( path );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 404, "The dashboard wasn't found, or you can't open it" );
    }
    if ( !state.preview( user, limits.get() ) ) {
      return LoadTimeQueryResource.Reply.error( 429, "You tested alerts " + limits.get().previewsPerHour + " times in the last hour, the most for an hour. Try again later." );
    }
    StudioParams params = in.path( "params" ).isObject() ? StudioParams.fromJson( in.path( "params" ) ) : StudioParams.none();
    try {
      SmartAlert.Outcome o = SmartAlert.evaluate( c, dash, params, sources, detector.get(), LocalDate.now() );
      ObjectNode out = Json.MAPPER.createObjectNode();
      out.put( "series", o.seriesCount ).put( "triggered", o.triggered() );
      out.put( "summary", o.triggered() ? SmartAlert.summary( o, Json.text( dash, "title", "Dashboard" ) ) : "" );
      ArrayNode flags = out.putArray( "flags" );
      for ( AnomalyDetector.Flag f : o.flags ) {
        ObjectNode n = flags.addObject().put( "series", f.series ).put( "period", f.period ).put( "value", f.value ).put( "expected", f.expected );
        if ( Double.isFinite( f.z ) ) {
          n.put( "z", Math.round( f.z * 100 ) / 100.0 );
        }
      }
      if ( o.kpiValue != null ) {
        out.put( "value", o.kpiValue ).put( "period", o.kpiPeriod );
      }
      return new LoadTimeQueryResource.Reply( 200, out );
    } catch ( SmartAlert.Refused e ) {
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Smart alerts: a test run failed", e );
      return LoadTimeQueryResource.Reply.error( 500, "The alert couldn't be tested" );
    }
  }

  // ---- group alerts (CWBA-809) ----

  @GET
  @Path( "/groups" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response groups() {
    return groupsReply().response();
  }

  LoadTimeQueryResource.Reply groupsReply() {
    String user = platform.user();
    if ( user == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "roles", groups == null ? List.of() : GroupAlert.usable( groups, user ) );
    m.put( "maxMembers", groups == null ? GroupAlert.Limits.DEFAULTS.maxMembers : groups.groupLimits().maxMembers );
    return new LoadTimeQueryResource.Reply( 200, m );
  }

  @GET
  @Path( "/group-stop" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response groupStop( @jakarta.ws.rs.QueryParam( "job" ) String job ) {
    return groupStopReply( job, null ).response();
  }

  @PUT
  @Path( "/group-stop" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response setGroupStop( String body ) {
    if ( body == null || body.length() > 1024 ) {
      return LoadTimeQueryResource.Reply.error( 413, "The request is too large" ).response();
    }
    try {
      JsonNode in = Json.parse( body );
      return groupStopReply( Json.text( in, "job", "" ), in.path( "stop" ).asBoolean( true ) ).response();
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" ).response();
    }
  }

  /** The signed-in member's own stop switch for a group alert; {@code stop} null only reads it. */
  LoadTimeQueryResource.Reply groupStopReply( String job, Boolean stop ) {
    String user = platform.user();
    if ( user == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    LoadTimeQueryResource.Reply none = LoadTimeQueryResource.Reply.error( 404, "There is no such group alert, or it isn't sent to you" );
    if ( job == null || job.isEmpty() || job.length() > 200 || groups == null ) {
      return none;
    }
    String[] found = findJob.apply( job );
    if ( found == null ) {
      return none;
    }
    boolean member;
    try {
      member = groups.roles( user ).contains( found[1] );
    } catch ( Exception e ) {
      member = false;
    }
    if ( !member ) {
      return none;
    }
    try {
      if ( stop != null ) {
        state.optOut( job, found[0], user, stop );
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "job", job );
      m.put( "creator", found[0] );
      m.put( "group", found[1] );
      m.put( "stopped", state.optedOut( job ).contains( user ) );
      return new LoadTimeQueryResource.Reply( 200, m );
    } catch ( Exception e ) {
      LOG.warn( "Group alerts: couldn't save a member's choice", e );
      return LoadTimeQueryResource.Reply.error( 500, "That couldn't be saved" );
    }
  }
}
