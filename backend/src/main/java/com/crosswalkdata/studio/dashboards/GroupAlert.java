/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.email.IEmailService;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.util.Emailer;
import org.pentaho.studio.common.UserEmail;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.util.Json;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;

/**
 * Group alerts (CWBA-809): a smart alert ({@link SmartAlert}) its creator shares with a group, a Pentaho role. It is
 * the creator's own schedule of the dashboard with one more job parameter, {@value #PARAM}, naming the role.
 * <p>
 * <b>Every member gets only values computed as themselves.</b> A run evaluates the alert once per member, in a
 * session of that member's own made for that evaluation alone and thrown away after it ({@link Platform#runAs}): the
 * dashboard is read as the member (a member who can't open it is skipped, and only counted), the widget runs with
 * the member's row security, and what's new is sent to the member's own address, plain text, with a line naming the
 * creator and the group and a link to stop these alerts. Nothing computed as one member goes to another, and nothing
 * computed for the members goes to the creator: the creator learns counts only, in the schedule's log. The schedule
 * writes no file and sends no email of its own.
 * <p>
 * <b>Who may make one:</b> administrators, and members of the role, only for roles an administrator listed in
 * {@code alert-group-roles} (none by default: group alerts are off). Checked when the alert is offered
 * ({@link AlertsResource}) and again on every run, so a creator who left the role or a role taken off the list stops it.
 * <p>
 * <b>Limits:</b> a role of more than {@code alert-group-max-members} members doesn't run at all (the creator is told);
 * a creator's group alerts beyond {@code alert-group-max-per-creator} don't run; each member's evaluation counts
 * toward the creator's evaluations per hour and toward {@code alert-group-evaluations-per-hour} for the whole server;
 * members past either are skipped in that run, and counted; a schedule runs at most once per 15 minutes.
 */
final class GroupAlert {
  private static final Log LOG = LogFactory.getLog( GroupAlert.class );
  static final String PARAM = "studioAlertGroup";

  /** Limits from settings.xml (alert-group-*). */
  static final class Limits {
    final int maxMembers;
    final int perCreator;
    final int serverPerHour;

    Limits( int maxMembers, int perCreator, int serverPerHour ) {
      this.maxMembers = maxMembers;
      this.perCreator = perCreator;
      this.serverPerHour = serverPerHour;
    }

    static final Limits DEFAULTS = new Limits( 50, 3, 300 );
  }

  /** What one run did, in counts only: what the creator may learn. */
  static final class Report {
    int members;
    int sent;
    int nothingNew;
    int noAccess;
    int noAddress;
    int optedOut;
    int overLimit;
    int failed;
    /** A reason for the creator when the run didn't run at all. */
    String failure;

    String line() {
      return members + " members: " + sent + " sent, " + nothingNew + " nothing new, " + noAccess + " can't open the dashboard, " + noAddress
        + " without an address, " + optedOut + " stopped these alerts, " + overLimit + " over the hourly limits, " + failed + " couldn't run";
    }
  }

  /** The platform pieces, replaceable in tests. */
  interface Platform {
    /** The role's members, as the system lists them. */
    List<String> members( String role ) throws Exception;

    /** The user's roles. */
    Set<String> roles( String user ) throws Exception;

    boolean admin( String user );

    /** Roles an administrator allows as groups ({@code alert-group-roles}). */
    Set<String> allowed();

    /** The lineage ids of this user's group alert schedules, oldest first; null when they can't be listed. */
    List<String> groupJobs( String user );

    /** Runs the work as the user, in a new session of theirs made for it alone and destroyed after. */
    <T> T runAs( String user, Callable<T> work ) throws Exception;

    /** The dashboard, read as the current user; throws when they can't open it. */
    JsonNode dashboard( String path ) throws Exception;

    /** Fresh sources for one evaluation: nothing one member's run fetched is kept for the next. */
    SmartAlert.Sources sources();

    /** The user's own address, or null. */
    String email( String user );

    /** Sends a plain text email; throws when it couldn't. */
    void send( String to, String subject, String body ) throws Exception;

    /** The server's address, for links; empty for relative links. */
    String base();

    AnomalyDetector.Settings detector();

    AlertState.Limits limits();

    Limits groupLimits();
  }

  private GroupAlert() {
  }

  /** The role a schedule's alert goes to, or null for a personal alert. */
  static String group( Map<String, Object> jobParams ) {
    Object v = jobParams == null ? null : jobParams.get( PARAM );
    if ( v instanceof String[] ) {
      v = ( (String[]) v ).length == 0 ? null : ( (String[]) v )[0];
    } else if ( v instanceof List<?> ) {
      v = ( (List<?>) v ).isEmpty() ? null : ( (List<?>) v ).get( 0 );
    }
    String s = v == null ? "" : String.valueOf( v ).trim();
    return s.isEmpty() || s.length() > 200 ? null : s;
  }

  /** Whether the user may send alerts to this role: it is allowed, and they are an administrator or a member. */
  static boolean mayUse( Platform p, String user, String role ) {
    if ( user == null || role == null || !p.allowed().contains( role ) ) {
      return false;
    }
    if ( p.admin( user ) ) {
      return true;
    }
    try {
      return p.roles( user ).contains( role );
    } catch ( Exception e ) {
      return false;
    }
  }

  /** The roles the user may send alerts to: allowed roles they are in, or every allowed role for an administrator. */
  static Set<String> usable( Platform p, String user ) {
    Set<String> out = new TreeSet<>();
    for ( String role : p.allowed() ) {
      if ( mayUse( p, user, role ) ) {
        out.add( role );
      }
    }
    return out;
  }

  /** One run of a group alert, by its creator's schedule. */
  static Report run( SmartAlert.Config c, String role, String creator, String path, String title, Map<String, Object> jobParams, Platform p, AlertState state,
                     LocalDate today ) {
    Report r = new Report();
    String lineage = jobParams.get( AlertRunner.LINEAGE ) == null ? null : String.valueOf( jobParams.get( AlertRunner.LINEAGE ) );
    AlertRunner.suppress( jobParams );
    if ( lineage == null || path == null ) {
      r.failure = "This group alert can't run: its schedule has no id or no dashboard.";
      return r;
    }
    if ( !mayUse( p, creator, role ) ) {
      r.failure = "This alert's group can't be used: only its members and administrators can send alerts to it, and an administrator must allow it.";
      return r;
    }
    Limits limits = p.groupLimits();
    try {
      List<String> mine = p.groupJobs( creator );
      if ( mine != null && mine.indexOf( lineage ) >= limits.perCreator ) {
        r.failure = "You have more than " + limits.perCreator + " group alerts, the most one person can have, so this one doesn't run.";
        return r;
      }
      if ( state.tooSoon( lineage, creator ) ) {
        return r;
      }
      List<String> members = new ArrayList<>( new TreeSet<>( p.members( role ) ) );
      r.members = members.size();
      if ( members.size() > limits.maxMembers ) {
        r.failure = "The group has " + members.size() + " members, more than the " + limits.maxMembers + " a group alert can go to, so nothing was sent.";
        return r;
      }
      Set<String> stopped = state.optedOut( lineage );
      StudioParams params = StudioParams.parse( jobParams.get( StudioParams.JOB_PARAM ) );
      AnomalyDetector.Settings detector = p.detector();
      AlertState.Limits own = p.limits();
      for ( String member : members ) {
        if ( stopped.contains( member ) ) {
          r.optedOut++;
          continue;
        }
        if ( !state.groupEvaluation( limits.serverPerHour ) || !state.evaluation( creator, own ) ) {
          r.overLimit++;
          continue;
        }
        member( c, role, creator, path, title, member, lineage, params, detector, p, state, today, r );
      }
    } catch ( Exception e ) {
      LOG.warn( "Group alert " + lineage + " couldn't run (" + e.getClass().getSimpleName() + ")" );
      r.failure = "The group alert couldn't run.";
      return r;
    }
    LOG.info( "Group alert " + lineage + ": " + r.line() );
    return r;
  }

  /** One member: everything below runs as them, in a session of their own, and what they see goes to them only. */
  private static void member( SmartAlert.Config c, String role, String creator, String path, String title, String member, String lineage, StudioParams params,
                              AnomalyDetector.Settings detector, Platform p, AlertState state, LocalDate today, Report r ) {
    String[] outcome;
    try {
      outcome = p.runAs( member, () -> {
        JsonNode dash;
        try {
          dash = p.dashboard( path );
        } catch ( Exception e ) {
          return new String[] { "noAccess" };
        }
        SmartAlert.Outcome o = SmartAlert.evaluate( c, dash, params, p.sources(), detector, today );
        List<AnomalyDetector.Flag> fresh = state.fresh( AlertState.memberKey( lineage, member ), creator, o.flags );
        if ( fresh.isEmpty() ) {
          return new String[] { "nothing" };
        }
        o.flags.retainAll( fresh );
        return new String[] { "send", SmartAlert.summary( o, Json.text( dash, "title", title ) ), Json.text( dash, "title", title ) };
      } );
    } catch ( SmartAlert.Refused e ) {
      // most often the member can't read the cube: counted like a dashboard they can't open
      r.noAccess++;
      return;
    } catch ( Exception e ) {
      r.failed++;
      return;
    }
    switch ( outcome[0] ) {
      case "noAccess":
        r.noAccess++;
        return;
      case "nothing":
        r.nothingNew++;
        return;
      default:
        break;
    }
    String to = p.email( member );
    if ( to == null ) {
      r.noAddress++;
      return;
    }
    try {
      p.send( to, "Alert: " + outcome[2], body( outcome[1], creator, role, path, lineage, p.base(), params ) );
      r.sent++;
    } catch ( Exception e ) {
      r.failed++;
    }
  }

  /** The email: the member's own findings, why they got it, the dashboard, and how to stop these alerts. */
  static String body( String summary, String creator, String role, String path, String lineage, String base, StudioParams params ) {
    String link = AlertRunner.link( base, path, params );
    int hash = link.indexOf( '#' );
    String page = hash < 0 ? link : link.substring( 0, hash );
    String stop = page + "?alertStop=" + URLEncoder.encode( lineage, StandardCharsets.UTF_8 );
    return summary + "\n\nThese values are what you can see on the dashboard.\n"
      + "You get this alert because " + creator + " set it up for the group " + role + ".\n\n"
      + "Open the dashboard: " + link + "\n"
      + "Stop these alerts: " + stop + "\n";
  }

  // ---- the platform ----

  static final Platform PLATFORM = new Platform() {
    @Override
    public List<String> members( String role ) throws Exception {
      List<String> m = SecurityHelper.getInstance().runAsSystem( () -> PentahoSystem.get( IUserRoleListService.class ).getUsersInRole( LoadTimeQueries.tenant(), role ) );
      return m == null ? List.of() : m;
    }

    @Override
    public Set<String> roles( String user ) throws Exception {
      List<String> m = SecurityHelper.getInstance().runAsSystem( () -> PentahoSystem.get( IUserRoleListService.class ).getRolesForUser( LoadTimeQueries.tenant(), user ) );
      return m == null ? Set.of() : new LinkedHashSet<>( m );
    }

    @Override
    public boolean admin( String user ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> LoadTimeQueries.isAdminUser( user, LoadTimeQueries.adminRole() ) );
      } catch ( Exception e ) {
        return false;
      }
    }

    @Override
    public Set<String> allowed() {
      return allowedRoles( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, "alert-group-roles", "" ) );
    }

    @Override
    public List<String> groupJobs( String user ) {
      return GroupAlert.groupJobs( user );
    }

    @Override
    public <T> T runAs( String user, Callable<T> work ) throws Exception {
      // SecurityHelper makes a new session for the user and destroys it after, restoring the creator's
      return SecurityHelper.getInstance().runAsUser( user, work );
    }

    @Override
    public JsonNode dashboard( String path ) throws Exception {
      return DashboardRenderer.readRepositoryJson( path );
    }

    @Override
    public SmartAlert.Sources sources() {
      return SmartAlert.Sources.PLATFORM;
    }

    @Override
    public String email( String user ) {
      try {
        return UserEmail.of( user );
      } catch ( RuntimeException e ) {
        return null;
      }
    }

    @Override
    public void send( String to, String subject, String body ) {
      IEmailService service = PentahoSystem.get( IEmailService.class, "IEmailService", PentahoSessionHolder.getSession() );
      if ( service == null || !service.isValid() ) {
        throw new IllegalStateException( "the server's email isn't set up" );
      }
      Emailer e = new Emailer();
      if ( !e.setup() ) {
        throw new IllegalStateException( "the server's email settings couldn't be read" );
      }
      e.setTo( to );
      e.setSubject( subject );
      e.setBody( body );
      if ( !e.send() ) {
        throw new IllegalStateException( "the mail server refused the message" );
      }
    }

    @Override
    public String base() {
      try {
        return PentahoSystem.getApplicationContext().getFullyQualifiedServerURL();
      } catch ( RuntimeException e ) {
        return "/pentaho/";
      }
    }

    @Override
    public AnomalyDetector.Settings detector() {
      return AlertRunner.detectorSettings();
    }

    @Override
    public AlertState.Limits limits() {
      return AlertRunner.limitSettings();
    }

    @Override
    public Limits groupLimits() {
      Limits d = Limits.DEFAULTS;
      return new Limits( AlertRunner.intSetting( "alert-group-max-members", d.maxMembers ), AlertRunner.intSetting( "alert-group-max-per-creator", d.perCreator ),
        AlertRunner.intSetting( "alert-group-evaluations-per-hour", d.serverPerHour ) );
    }
  };

  /** The setting's roles: comma-separated, blanks dropped. */
  static Set<String> allowedRoles( String setting ) {
    Set<String> out = new TreeSet<>();
    if ( setting != null ) {
      Arrays.stream( setting.split( "," ) ).map( String::trim ).filter( s -> !s.isEmpty() && s.length() <= 200 ).forEach( out::add );
    }
    return out;
  }

  /** The user's group alert schedules, by job id. */
  static List<String> groupJobs( String user ) {
    try {
      IScheduler scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
      if ( scheduler == null ) {
        return null;
      }
      List<IJob> jobs = new ArrayList<>( scheduler.getJobs( j -> user != null && user.equals( j.getUserName() ) && j.getJobParams() != null
        && SmartAlert.present( j.getJobParams() ) && group( j.getJobParams() ) != null ) );
      jobs.sort( ( a, b ) -> String.valueOf( a.getJobId() ).compareTo( String.valueOf( b.getJobId() ) ) );
      List<String> out = new ArrayList<>();
      for ( IJob j : jobs ) {
        Object l = j.getJobParams().get( AlertRunner.LINEAGE );
        out.add( l == null ? String.valueOf( j.getJobId() ) : String.valueOf( l ) );
      }
      return out;
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "Group alerts: couldn't list the schedules", e );
      return null;
    }
  }

  /** A group alert schedule by its lineage id, as the system finds it: {owner, role}; null when there's none. */
  static String[] findJob( String lineage ) {
    try {
      return SecurityHelper.getInstance().runAsSystem( () -> {
        IScheduler scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
        if ( scheduler == null ) {
          return null;
        }
        for ( IJob j : scheduler.getJobs( j -> j.getJobParams() != null && lineage.equals( String.valueOf( j.getJobParams().get( AlertRunner.LINEAGE ) ) ) ) ) {
          String role = group( j.getJobParams() );
          if ( role != null && SmartAlert.present( j.getJobParams() ) ) {
            return new String[] { j.getUserName(), role };
          }
        }
        return null;
      } );
    } catch ( Exception e ) {
      LOG.warn( "Group alerts: couldn't look up a schedule", e );
      return null;
    }
  }
}
