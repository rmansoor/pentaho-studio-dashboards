/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.crosswalkdata.platform.access.PlatformAccess;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPluginLifecycleListener;
import org.pentaho.platform.api.engine.PluginLifecycleException;
import org.pentaho.studio.common.ExtensionRegistrar;

import java.util.List;

/** Registers the .xboard extension with the repository when the plugin loads (see {@link ExtensionRegistrar}). */
public class DashboardsLifecycleListener implements IPluginLifecycleListener {
  private static final Log LOG = LogFactory.getLog( DashboardsLifecycleListener.class );
  static final ExtensionRegistrar EXTENSIONS = new ExtensionRegistrar( "Studio Dashboards", List.of( "xboard" ) );

  @Override
  public void init() throws PluginLifecycleException {
    // nothing to do before beans are created
  }

  @Override
  public void loaded() throws PluginLifecycleException {
    // Never block server start; GET /system/status re-attempts on demand.
    LOG.warn( "Studio Dashboards: " + EXTENSIONS.ensureRegistered() );
    // smart alerts (CWBA-158): once the scheduler is up, entries of deleted alert schedules leave the state file
    Thread sweep = new Thread( () -> {
      try {
        Thread.sleep( 120_000 );
        PlatformAccess.security().runAsSystem( () -> {
          AlertRunner.sweepAll( AlertState.server() );
          return null;
        } );
      } catch ( InterruptedException e ) {
        Thread.currentThread().interrupt();
      } catch ( Exception e ) {
        LOG.warn( "Studio Dashboards: couldn't tidy the alerts' state", e );
      }
    }, "studio-dashboards-alert-sweep" );
    sweep.setDaemon( true );
    sweep.start();
    // removes the comments of dashboards that were deleted (CWBA-162), in the background
    CommentsPlatform.startSweeps();
    // the embed signing keys stay owner-only, also when made before this was done
    try {
      new EmbedKeys().tighten();
    } catch ( RuntimeException | LinkageError e ) {
      LOG.warn( "Studio Dashboards: couldn't check the embed signing keys' permissions: " + e.getClass().getSimpleName() );
    }
    // CWBA-836: person grants follow changes to the person's account; first catch up on what was missed
    try {
      EmbedAccountChanges accounts = EmbedAccountChanges.server();
      // TODO CWBA-1290: publishing a service still goes to core; PlatformAccess has no register method yet.
      accountListener = org.pentaho.platform.engine.core.system.PentahoSystem.registerObject( accounts,
        org.pentaho.platform.api.engine.security.userroledao.IUserAccountListener.class );
      accounts.checkOnStart();
    } catch ( RuntimeException | LinkageError e ) {
      LOG.error( "Studio Dashboards: embed person grants can't follow account changes: " + e.getClass().getSimpleName() );
    }
  }

  private static volatile org.pentaho.platform.api.engine.IPentahoObjectRegistration accountListener;

  @Override
  public void unLoaded() throws PluginLifecycleException {
    if ( accountListener != null ) {
      accountListener.remove();
      accountListener = null;
    }
    // registrations are in-memory and disappear with the server
    QueryResource.shutdown();
    EventsResource.shutdown();
    CommentsPlatform.stopSweeps();
  }
}
