/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IParameterProvider;
import org.pentaho.platform.api.engine.IPluginManager;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.services.solution.SimpleContentGenerator;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * The dashboard view perspective (xboard.view, CWBA-156): serves the app page like the other perspectives and
 * sends {@code Content-Security-Policy: frame-ancestors 'self' <origins>}, the origins being settings.xml
 * <code>embed-host-origins</code> narrowed by the dashboard's own sites (CWBA-821). So a dashboard view may be framed
 * by this server and by the sites allowed for that dashboard only; when the dashboard can't be found, by this server
 * only.
 */
public class DashboardViewGenerator extends SimpleContentGenerator {
  private static final long serialVersionUID = 1L;
  private static final Log LOG = LogFactory.getLog( DashboardViewGenerator.class );

  /** The sites that may frame the dashboard with this file id (null: unknown), never more than the server's list. */
  private final transient java.util.function.Function<String, List<String>> origins;
  private String relativeFilePath = "resources/web/index.html";
  private String pluginId = "studio-dashboards";

  public DashboardViewGenerator() {
    this( DashboardViewGenerator::allowed );
  }

  DashboardViewGenerator( java.util.function.Function<String, List<String>> origins ) {
    this.origins = origins;
  }

  /** On the server: the sites allowed for the dashboard with this repository file id. */
  static List<String> allowed( String fileId ) {
    if ( fileId == null ) {
      return List.of();
    }
    try {
      List<String> server = EmbedHosts.origins( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, EmbedHosts.SETTING, "" ) );
      return EmbedDashboards.shared().read().allowed( fileId, server );
    } catch ( RuntimeException e ) {
      LOG.warn( "Studio Dashboards: the sites allowed to frame a dashboard couldn't be worked out, so only this server may: "
        + e.getClass().getSimpleName() );
      return List.of();
    }
  }

  @Override
  public void createContent( OutputStream out ) throws Exception {
    sendFrameAncestors();
    IPluginManager pm = PentahoSystem.get( IPluginManager.class );
    IPluginResourceLoader loader = PentahoSystem.get( IPluginResourceLoader.class );
    String file = relativeFilePath.startsWith( "/" ) ? relativeFilePath : "/" + relativeFilePath;
    try ( InputStream in = loader.getResourceAsStream( pm.getClassLoader( pluginId ), file ) ) {
      in.transferTo( out );
    }
    out.flush();
  }

  /** Before any byte is written, so the header goes out with the page. */
  void sendFrameAncestors() {
    EmbedHosts.sendFrameAncestors( response(), origins.apply( dashboardFileId() ) );
  }

  /** The repository file id of the dashboard being viewed (the platform's "file" path parameter); null when none. */
  String dashboardFileId() {
    return fileId( parameterProviders == null ? null : parameterProviders.get( "path" ) );
  }

  static String fileId( IParameterProvider path ) {
    Object f = path == null ? null : path.getParameter( "file" );
    if ( f instanceof org.pentaho.platform.api.repository2.unified.RepositoryFile rf && !rf.isFolder() && rf.getId() != null ) {
      return String.valueOf( rf.getId() );
    }
    return null;
  }

  private Object response() {
    IParameterProvider path = parameterProviders == null ? null : parameterProviders.get( "path" );
    return path == null ? null : path.getParameter( "httpresponse" );
  }

  @Override
  public String getMimeType() {
    return "text/html";
  }

  @Override
  public Log getLogger() {
    return LOG;
  }

  public void setRelativeFilePath( String relativeFilePath ) {
    this.relativeFilePath = relativeFilePath;
  }

  public void setPluginId( String pluginId ) {
    this.pluginId = pluginId;
  }
}
