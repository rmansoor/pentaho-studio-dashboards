package org.pentaho.studio.dashboards;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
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

  /** The administrators' settings files (load-time queries, the assistant, the builder), in that order. */
  static List<SettingsFile> settingsFiles() {
    return List.of( (SettingsFile) LoadTimeQueries.REPOSITORY, (SettingsFile) WidgetAssistantResource.SETTINGS, (SettingsFile) BuilderResource.SETTINGS );
  }

  /**
   * Settings saved in the repository before they moved to the server's file system, waiting for an administrator
   * because nothing shows an administrator wrote them last: {@code {pending: [name]}}. Administrators only.
   */
  @GET
  @Path( "/settings-restore" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response pendingSettings() {
    return restoreReply( LoadTimeQueries.isAdmin(), settingsFiles(), false ).response();
  }

  /** An administrator keeps those settings as they are: {@code {restored: [name]}}. */
  @POST
  @Path( "/settings-restore" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response restoreSettings() {
    return restoreReply( LoadTimeQueries.isAdmin(), settingsFiles(), true ).response();
  }

  static LoadTimeQueryResource.Reply restoreReply( boolean isAdmin, List<SettingsFile> files, boolean restore ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can restore settings" );
    }
    List<String> names = new ArrayList<>();
    try {
      for ( SettingsFile f : files ) {
        if ( restore ? f.pending() && f.restore() : f.pending() ) {
          names.add( f.name() );
        }
      }
    } catch ( java.io.IOException e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't restore the settings: " + e.getMessage() );
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( restore ? "restored" : "pending", names ) );
  }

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
