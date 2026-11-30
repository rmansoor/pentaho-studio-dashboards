package org.pentaho.studio.dashboards;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.pentaho.platform.api.engine.IPluginManager;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.common.PluginTables;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * GET /pentaho/plugin/studio-dashboards/api/system/status - health, (re)registers the .xboard extension,
 * reports which widget document types the installed plugins can run (analytics-studio, studio-reporting), and the
 * web sites embed widgets may show (settings.xml <code>embed-allowed-hosts</code>).
 */
@Path( "/studio-dashboards/api/system" )
public class SystemResource {
  @GET
  @Path( "/status" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response status() {
    String ext = DashboardsLifecycleListener.EXTENSIONS.ensureRegistered();
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "plugin", "studio-dashboards" );
    m.put( "version", "0.1.0" );
    m.put( "extensions", ext );
    m.put( "extensionsReady", DashboardsLifecycleListener.EXTENSIONS.isReady( ext ) );
    IPluginManager pm = PentahoSystem.get( IPluginManager.class );
    Map<String, Boolean> widgets = new LinkedHashMap<>();
    for ( String e : DashboardRenderer.EXTENSION.values() ) {
      widgets.put( e, pm != null && pm.isBeanRegistered( e + PluginTables.BEAN_SUFFIX ) );
    }
    m.put( "widgetSources", widgets );
    m.put( "embedAllowedHosts", embedAllowedHosts( PentahoSystem.getSystemSetting( SETTINGS, "embed-allowed-hosts", "" ) ) );
    return Json.ok( m );
  }

  static final String SETTINGS = "studio-dashboards/settings.xml";

  /** Splits the settings value on commas and whitespace, dropping blanks. */
  static List<String> embedAllowedHosts( String value ) {
    List<String> hosts = new ArrayList<>();
    if ( value != null ) {
      for ( String h : value.split( "[,\\s]+" ) ) {
        if ( !h.isBlank() ) {
          hosts.add( h.trim().toLowerCase( Locale.ROOT ) );
        }
      }
    }
    return hosts;
  }
}
