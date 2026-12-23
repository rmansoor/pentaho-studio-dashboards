package org.pentaho.studio.dashboards;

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
    // removes the comments of dashboards that were deleted (CWBA-162), in the background
    CommentsPlatform.startSweeps();
  }

  @Override
  public void unLoaded() throws PluginLifecycleException {
    // registrations are in-memory and disappear with the server
    QueryResource.shutdown();
    EventsResource.shutdown();
    CommentsPlatform.stopSweeps();
  }
}
