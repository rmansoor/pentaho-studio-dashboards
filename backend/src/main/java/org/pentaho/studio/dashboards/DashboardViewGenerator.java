package org.pentaho.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IParameterProvider;
import org.pentaho.platform.api.engine.IPluginManager;
import org.pentaho.platform.api.engine.IPluginResourceLoader;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.services.solution.SimpleContentGenerator;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Supplier;

/**
 * The dashboard view perspective (xboard.view, CWBA-156): serves the app page like the other perspectives and
 * sends {@code Content-Security-Policy: frame-ancestors 'self' <origins>}, the origins being settings.xml
 * <code>embed-host-origins</code>. So a dashboard view may be framed by this server and by the listed web sites only.
 */
public class DashboardViewGenerator extends SimpleContentGenerator {
  private static final long serialVersionUID = 1L;
  private static final Log LOG = LogFactory.getLog( DashboardViewGenerator.class );

  static final String HEADER = "Content-Security-Policy";

  private final transient Supplier<List<String>> origins;
  private String relativeFilePath = "resources/web/index.html";
  private String pluginId = "studio-dashboards";

  public DashboardViewGenerator() {
    this( () -> EmbedHosts.origins( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, EmbedHosts.SETTING, "" ) ) );
  }

  DashboardViewGenerator( Supplier<List<String>> origins ) {
    this.origins = origins;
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
    Object response = response();
    if ( response == null ) {
      return;
    }
    String policy = EmbedHosts.frameAncestors( origins.get() );
    try {
      // HttpServletResponse.addHeader: a policy added elsewhere still applies too (browsers enforce every one)
      Method add = response.getClass().getMethod( "addHeader", String.class, String.class );
      add.invoke( response, HEADER, policy );
    } catch ( ReflectiveOperationException e ) {
      LOG.warn( "Studio Dashboards: couldn't send the dashboard view's frame-ancestors policy: " + e );
    }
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
