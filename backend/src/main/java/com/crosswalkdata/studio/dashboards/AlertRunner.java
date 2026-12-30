/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.scheduler2.IJob;
import org.pentaho.platform.api.scheduler2.IScheduler;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.common.TableBackgroundAction;
import org.pentaho.studio.common.UserEmail;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Runs a smart alert in a scheduled run of a dashboard (CWBA-158): as the schedule's owner, who is the subscriber.
 * <ol>
 *   <li>Limits: the owner's alerts beyond {@code alert-max-per-user} (counted from the scheduler's own jobs) don't run;
 *   a schedule runs at most once per 15 minutes; the owner's evaluations per hour are capped.</li>
 *   <li>The widget is run again as the owner ({@link SmartAlert#evaluate}), so row security applies.</li>
 *   <li>Nothing unusual, or nothing new since the last run ({@link AlertState}): no email and no file.</li>
 *   <li>Something new: the email goes to the owner's own address only ({@link UserEmail}); every other recipient the
 *   schedule names is dropped, because the values quoted are what the owner can see. With no address, only the
 *   file in the owner's folder is kept. The file is a one-page PDF: the summary and the widget.</li>
 * </ol>
 */
final class AlertRunner {
  private static final Log LOG = LogFactory.getLog( AlertRunner.class );
  static final String LINEAGE = IScheduler.RESERVEDMAPKEY_LINEAGE_ID;

  /** The platform pieces, replaceable in tests. */
  interface Platform {
    String user();

    /** The lineage ids of this user's alert schedules, oldest first by job id; null when they can't be listed. */
    List<String> alertJobs( String user );

    Optional<String> email();

    /** The dashboard's address with these filters, or null when the dashboard's path isn't known. */
    String link( Map<String, Object> jobParams, StudioParams params );

    AnomalyDetector.Settings detector();

    AlertState.Limits limits();
  }

  static final Platform PLATFORM = new Platform() {
    @Override
    public String user() {
      IPentahoSession s = PentahoSessionHolder.getSession();
      return s == null ? null : s.getName();
    }

    @Override
    public List<String> alertJobs( String user ) {
      return AlertRunner.alertJobs( user );
    }

    @Override
    public Optional<String> email() {
      return UserEmail.forCurrentUser();
    }

    @Override
    public String link( Map<String, Object> jobParams, StudioParams params ) {
      String path = inputPath( jobParams );
      if ( path == null ) {
        return null;
      }
      String base = PentahoSystem.getApplicationContext().getFullyQualifiedServerURL();
      return AlertRunner.link( base, path, params );
    }

    @Override
    public AnomalyDetector.Settings detector() {
      return detectorSettings();
    }

    @Override
    public AlertState.Limits limits() {
      return limitSettings();
    }
  };

  /** What the run did, for the action. */
  static final class Result {
    /** The PDF to keep and send, or null for none. */
    byte[] pdf;
    /** A reason for the schedule's owner when the run couldn't do its job. */
    String failure;
  }

  private AlertRunner() {
  }

  static Result run( SmartAlert.Config c, JsonNode dash, Map<String, Object> jobParams, Platform p, AlertState state, SmartAlert.Sources src,
                     Supplier<DashboardRenderer> renderer, LocalDate today ) {
    Result r = new Result();
    String user = p.user();
    String lineage = jobParams.get( LINEAGE ) == null ? null : String.valueOf( jobParams.get( LINEAGE ) );
    AlertState.Limits limits = p.limits();
    try {
      if ( lineage != null ) {
        List<String> mine = p.alertJobs( user );
        if ( mine != null ) {
          // entries of the owner's deleted schedules go
          state.sweep( user, mine::contains );
          int at = mine.indexOf( lineage );
          if ( at >= limits.alertsPerUser ) {
            suppress( jobParams );
            r.failure = "You have more than " + limits.alertsPerUser + " alerts, the most one person can have, so this one doesn't run. Delete one you don't need.";
            return r;
          }
        }
        if ( state.tooSoon( lineage, user ) ) {
          suppress( jobParams );
          LOG.info( "Smart alert " + lineage + ": ran less than 15 minutes ago; skipped" );
          return r;
        }
      }
      if ( !state.evaluation( user, limits ) ) {
        suppress( jobParams );
        r.failure = "Your alerts ran " + limits.evaluationsPerHour + " times in the last hour, the most for an hour, so this run was skipped.";
        return r;
      }
      StudioParams params = StudioParams.parse( jobParams.get( StudioParams.JOB_PARAM ) );
      SmartAlert.Outcome o = SmartAlert.evaluate( c, dash, params, src, p.detector(), today );
      List<AnomalyDetector.Flag> fresh = lineage == null ? o.flags : state.fresh( lineage, user, o.flags );
      if ( fresh.isEmpty() ) {
        suppress( jobParams );
        LOG.info( "Smart alert " + ( lineage == null ? "(run now)" : lineage ) + ": nothing " + ( o.flags.isEmpty() ? "unusual" : "new" ) + " in "
          + o.seriesCount + " series; nothing sent" );
        return r;
      }
      o.flags.retainAll( fresh );
      String title = Json.text( dash, "title", "Dashboard" );
      String summary = SmartAlert.summary( o, title );
      String link = p.link( jobParams, params );
      // the values are the owner's: they go to the owner's own address and nowhere else
      for ( String k : TableBackgroundAction.EMAIL_KEYS ) {
        jobParams.remove( k );
      }
      Optional<String> to = p.email();
      if ( to.isPresent() ) {
        jobParams.put( "_SCH_EMAIL_TO", to.get() );
        jobParams.put( "_SCH_EMAIL_SUBJECT", "Alert: " + title );
        jobParams.put( "_SCH_EMAIL_MESSAGE", summary + ( link == null ? "" : "\n\nOpen the dashboard: " + link ) );
      } else {
        LOG.info( "Smart alert " + lineage + ": the owner has no email address set; the result is kept in their folder only" );
      }
      r.pdf = pdf( dash, o, summary, params, renderer.get() );
      LOG.info( "Smart alert " + ( lineage == null ? "(run now)" : lineage ) + ": " + fresh.size() + " unusual series sent" );
    } catch ( SmartAlert.Refused e ) {
      suppress( jobParams );
      r.failure = e.getMessage();
    } catch ( Exception e ) {
      suppress( jobParams );
      LOG.warn( "Smart alert " + lineage + " couldn't run", e );
      r.failure = "The alert couldn't run.";
    }
    return r;
  }

  /** No email and no file. */
  static void suppress( Map<String, Object> jobParams ) {
    for ( String k : TableBackgroundAction.EMAIL_KEYS ) {
      jobParams.remove( k );
    }
  }

  /** The summary and the widget, on one page. */
  static byte[] pdf( JsonNode dash, SmartAlert.Outcome o, String summary, StudioParams params, DashboardRenderer renderer ) throws Exception {
    com.fasterxml.jackson.databind.node.ObjectNode one = (com.fasterxml.jackson.databind.node.ObjectNode) dash.deepCopy();
    com.fasterxml.jackson.databind.node.ArrayNode widgets = one.putArray( "widgets" );
    // plain text: the summary's lines become bullet points; nothing in it is read as markup but the list marker
    String text = "## Alert\n\n" + summary.replace( "*", "" ).replace( "#", "" ).replaceAll( "\n- ", "\n\n- " );
    widgets.addObject().put( "id", "alert-summary" ).put( "type", "text" ).put( "title", "Alert" ).put( "showTitle", false ).put( "text", text );
    widgets.add( o.widget.deepCopy() );
    one.remove( "pages" );
    com.fasterxml.jackson.databind.node.ObjectNode page = one.putArray( "pages" ).addObject().put( "id", "alert" ).put( "title", "Alert" );
    com.fasterxml.jackson.databind.node.ArrayNode lg = page.putObject( "layouts" ).putArray( "lg" );
    lg.addObject().put( "i", "alert-summary" ).put( "x", 0 ).put( "y", 0 ).put( "w", 12 ).put( "h", 4 );
    lg.addObject().put( "i", Json.text( o.widget, "id", "" ) ).put( "x", 0 ).put( "y", 4 ).put( "w", 12 ).put( "h", 10 );
    one.put( "version", 2 );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    renderer.pdf( one, params, out );
    return out.toByteArray();
  }

  static void write( byte[] pdf, OutputStream out ) throws java.io.IOException {
    if ( pdf != null ) {
      out.write( pdf );
    }
  }

  // ---- the platform ----

  /** The current user's alert schedules (job params with an alert), by job id. */
  static List<String> alertJobs( String user ) {
    try {
      IScheduler scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
      if ( scheduler == null ) {
        return null;
      }
      List<IJob> jobs = scheduler.getJobs( j -> user != null && user.equals( j.getUserName() ) && j.getJobParams() != null && SmartAlert.present( j.getJobParams() ) );
      List<IJob> sorted = new ArrayList<>( jobs );
      sorted.sort( ( a, b ) -> String.valueOf( a.getJobId() ).compareTo( String.valueOf( b.getJobId() ) ) );
      List<String> out = new ArrayList<>();
      for ( IJob j : sorted ) {
        Object l = j.getJobParams().get( LINEAGE );
        out.add( l == null ? String.valueOf( j.getJobId() ) : String.valueOf( l ) );
      }
      return out;
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "Smart alerts: couldn't list the schedules", e );
      return null;
    }
  }

  /** The widgets of this dashboard the current user has alerts on, from their own schedules; empty when unknown. */
  static java.util.Set<String> alertWidgets( String user, String path ) {
    java.util.Set<String> out = new java.util.TreeSet<>();
    try {
      IScheduler scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
      if ( scheduler == null || user == null ) {
        return out;
      }
      for ( IJob j : scheduler.getJobs( j -> user.equals( j.getUserName() ) && j.getJobParams() != null && SmartAlert.present( j.getJobParams() ) ) ) {
        if ( path.equals( inputPath( j.getJobParams() ) ) ) {
          try {
            SmartAlert.Config c = SmartAlert.parse( j.getJobParams() );
            if ( c != null ) {
              out.add( c.widget );
            }
          } catch ( SmartAlert.Refused ignored ) {
            // a schedule whose alert can't be read shows no bell
          }
        }
      }
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "Smart alerts: couldn't list the schedules", e );
    }
    return out;
  }

  /** At start, as the system: entries of schedules that no longer exist go. */
  static void sweepAll( AlertState state ) {
    try {
      IScheduler scheduler = PentahoSystem.get( IScheduler.class, "IScheduler2", null );
      if ( scheduler == null ) {
        return;
      }
      List<String> live = new ArrayList<>();
      for ( IJob j : scheduler.getJobs( j -> j.getJobParams() != null && SmartAlert.present( j.getJobParams() ) ) ) {
        Object l = j.getJobParams().get( LINEAGE );
        live.add( l == null ? String.valueOf( j.getJobId() ) : String.valueOf( l ) );
      }
      state.sweep( null, live::contains );
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "Smart alerts: couldn't tidy the state file", e );
    }
  }

  /** The repository path of the scheduled file, from what the scheduler passes. */
  static String inputPath( Map<String, Object> jobParams ) {
    for ( Map.Entry<String, Object> e : jobParams.entrySet() ) {
      Object v = e.getValue();
      if ( v == null ) {
        continue;
      }
      if ( "inputFile".equals( e.getKey() ) && v instanceof String && ( (String) v ).endsWith( ".xboard" ) ) {
        return (String) v;
      }
      try {
        java.lang.reflect.Method m = v.getClass().getMethod( "getInputFilePath" );
        Object path = m.invoke( v );
        if ( path instanceof String && ( (String) path ).endsWith( ".xboard" ) ) {
          return (String) path;
        }
      } catch ( ReflectiveOperationException | RuntimeException ignored ) {
        // not a stream provider
      }
    }
    return null;
  }

  /** The dashboard's view address with the schedule's filters in the hash (CWBA-137: f.<name>=<value>). */
  static String link( String base, String path, StudioParams params ) {
    String id = ":" + String.join( ":", List.of( path.split( "/" ) ).stream().filter( s -> !s.isEmpty() ).toList() );
    StringBuilder sb = new StringBuilder( base.endsWith( "/" ) ? base : base + "/" ).append( "api/repos/" )
      .append( URLEncoder.encode( id, StandardCharsets.UTF_8 ).replace( "%3A", ":" ).replace( "+", "%20" ) ).append( "/xboard.view" );
    JsonNode all = Json.parse( params.toJson() );
    String sep = "#";
    for ( Iterator<Map.Entry<String, JsonNode>> it = all.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      for ( JsonNode v : e.getValue() ) {
        String u = Json.text( v, "u", "" );
        String c = Json.text( v, "c", u );
        String value = u.equals( c ) || u.startsWith( "d:" ) || u.startsWith( "n:" ) ? u : u + "||" + c;
        sb.append( sep ).append( "f." ).append( enc( e.getKey() ) ).append( '=' ).append( enc( value ) );
        sep = "&";
      }
    }
    return sb.toString();
  }

  private static String enc( String s ) {
    return URLEncoder.encode( s, StandardCharsets.UTF_8 ).replace( "+", "%20" );
  }

  // ---- settings.xml ----

  static double doubleSetting( String name, double dflt ) {
    try {
      double v = Double.parseDouble( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, name, "" ).trim() );
      return v > 0 && Double.isFinite( v ) ? v : dflt;
    } catch ( RuntimeException e ) {
      return dflt;
    }
  }

  static int intSetting( String name, int dflt ) {
    long v = QueryResource.longSetting( name, dflt );
    return v > 0 && v < 100_000 ? (int) v : dflt;
  }

  static AnomalyDetector.Settings detectorSettings() {
    AnomalyDetector.Settings d = AnomalyDetector.Settings.DEFAULTS;
    return new AnomalyDetector.Settings( doubleSetting( "alert-threshold-low", d.low ), doubleSetting( "alert-threshold-medium", d.medium ),
      doubleSetting( "alert-threshold-high", d.high ), intSetting( "alert-min-history", d.minHistory ), intSetting( "alert-recent-periods", d.recent ),
      intSetting( "alert-min-seasons", d.minSeasons ), doubleSetting( "alert-flat-change", d.flatChange ) );
  }

  static AlertState.Limits limitSettings() {
    AlertState.Limits d = AlertState.Limits.DEFAULTS;
    return new AlertState.Limits( intSetting( "alert-max-per-user", d.alertsPerUser ), intSetting( "alert-evaluations-per-hour", d.evaluationsPerHour ),
      intSetting( "alert-previews-per-hour", d.previewsPerHour ) );
  }
}
