/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.action.IStreamProcessingAction;
import org.pentaho.platform.api.action.IStreamingAction;
import org.pentaho.platform.api.action.IVarArgsAction;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.common.ScheduleClock;
import org.pentaho.studio.common.ScheduleNotes;
import org.pentaho.studio.common.TableBackgroundAction;
import org.pentaho.studio.util.Json;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Scheduler / "Run in background" action for .xboard (bean {@code xboard.backgroundExecution}): renders the
 * dashboard to PDF with {@link DashboardRenderer}. Job parameter {@code studioParams} carries the schedule's
 * dashboard parameter values (see {@link StudioParams}).
 */
public class DashboardBackgroundAction implements IStreamingAction, IStreamProcessingAction, IVarArgsAction {
  private static final Log LOG = LogFactory.getLog( DashboardBackgroundAction.class );
  private InputStream in;
  private OutputStream out;
  private Map<String, Object> varArgs = new HashMap<>();
  private boolean ok;
  private String failureReason;

  @Override
  public void setInputStream( InputStream inputStream ) {
    this.in = inputStream;
  }

  @Override
  public void setOutputStream( OutputStream outputStream ) {
    this.out = outputStream;
  }

  @Override
  public void setVarArgs( Map<String, Object> args ) {
    this.varArgs = args == null ? new HashMap<>() : args;
  }

  @Override
  public String getMimeType( String streamProperty ) {
    return "application/pdf";
  }

  @Override
  public void execute() throws Exception {
    if ( in == null ) {
      throw new IllegalStateException( "No input file was provided to the Studio Dashboards action" );
    }
    if ( out == null ) {
      throw new IllegalStateException( "No output stream was provided to the Studio Dashboards action" );
    }
    JsonNode f = Json.parse( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    // a smart alert (CWBA-158): sends only when something is unusual, only to the owner
    if ( SmartAlert.present( varArgs ) ) {
      SmartAlert.Config alert;
      try {
        alert = SmartAlert.parse( varArgs );
      } catch ( SmartAlert.Refused e ) {
        AlertRunner.suppress( varArgs );
        failureReason = e.getMessage();
        throw new IllegalArgumentException( e.getMessage() );
      }
      String role = GroupAlert.group( varArgs );
      if ( role != null ) {
        // a group alert (CWBA-809): each member's own values to that member only; the schedule keeps no file
        GroupAlert.Report g = GroupAlert.run( alert, role, AlertRunner.PLATFORM.user(), AlertRunner.inputPath( varArgs ), Json.text( f, "title", "Dashboard" ), varArgs,
          GroupAlert.PLATFORM, AlertState.server(), ScheduleClock.today( varArgs ) );
        if ( g.failure != null ) {
          failureReason = g.failure;
          LOG.warn( "Studio Dashboards: the group alert on '" + Json.text( f, "title", "dashboard" ) + "' didn't run: " + g.failure );
          throw new IllegalStateException( g.failure );
        }
        out.flush();
        ok = true;
        return;
      }
      AlertRunner.Result r = AlertRunner.run( alert, f, varArgs, AlertRunner.PLATFORM, AlertState.server(), SmartAlert.Sources.PLATFORM, () -> {
        DashboardRenderer d = new DashboardRenderer();
        d.today = ScheduleClock.today( varArgs );
        return d;
      }, ScheduleClock.today( varArgs ) );
      if ( r.failure != null ) {
        failureReason = r.failure;
        LOG.warn( "Studio Dashboards: the alert on '" + Json.text( f, "title", "dashboard" ) + "' didn't run: " + r.failure );
        throw new IllegalStateException( r.failure );
      }
      AlertRunner.write( r.pdf, out );
      out.flush();
      ok = true;
      return;
    }
    DashboardRenderer renderer = new DashboardRenderer();
    renderer.today = ScheduleClock.today( varArgs );
    renderer.pdf( f, StudioParams.parse( varArgs.get( StudioParams.JOB_PARAM ) ), out );
    out.flush();
    ScheduleNotes.rowsMayDiffer( varArgs, !renderer.oldRows.isEmpty() );
    if ( !renderer.oldRows.isEmpty() ) {
      TableBackgroundAction.addToEmail( varArgs, "These parts may not match the dashboard on screen: " + String.join( ", ", renderer.oldRows ) + ". The PDF says how to fix it." );
    }
    if ( !renderer.incomplete.isEmpty() ) {
      TableBackgroundAction.addToEmail( varArgs, "Something is missing in these tables: " + String.join( ", ", renderer.incomplete ) + ". The PDF says what." );
    }
    ok = true;
    LOG.info( "Studio Dashboards: rendered dashboard '" + Json.text( f, "title", "dashboard" ) + "' as pdf" );
  }

  /**
   * Counts this run against its owner's limit of background runs going at once on the server (CWBA-482), so one
   * person's many slow runs can't take every scheduler thread. The scheduler finds this method by its name.
   */
  public boolean isLimitedPerPerson() {
    return true;
  }

  @Override
  public boolean isExecutionSuccessful() {
    return ok;
  }

  /** Why the run failed, in plain words for the schedule's owner (CWBA-504); the scheduler finds it by its name. */
  public String getFailureReason() {
    return ok ? null : failureReason;
  }
}
