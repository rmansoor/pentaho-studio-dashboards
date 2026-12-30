/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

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
 * web sites embed widgets may show (settings.xml <code>embed-allowed-hosts</code>) and the web sites that may embed
 * dashboards (<code>embed-host-origins</code>, CWBA-156).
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
    // CWBA-156: the web sites that may embed this server's dashboards; the view talks only to these
    m.put( "embedHostOrigins", EmbedHosts.origins( PentahoSystem.getSystemSetting( SETTINGS, EmbedHosts.SETTING, "" ) ) );
    return Json.ok( m );
  }

  static final String SETTINGS = "studio-dashboards/settings.xml";

  /** The administrators' settings files (load-time queries, the assistant, the builder), in that order. */
  static List<SettingsFile> settingsFiles() {
    return List.of( (SettingsFile) LoadTimeQueries.REPOSITORY, (SettingsFile) WidgetAssistantResource.SETTINGS, (SettingsFile) BuilderResource.SETTINGS );
  }

  /**
   * Settings saved in the repository before they moved to the server's file system, waiting for an administrator
   * because nothing shows an administrator wrote them last, each with what it would restore, for review:
   * {@code {pending: [{name, preview}]}}. Administrators only. A key is never shown, only whether there is one.
   */
  @GET
  @Path( "/settings-restore" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response pendingSettings() {
    return pendingReply( LoadTimeQueries.isAdmin(), settingsFiles() ).response();
  }

  /**
   * An administrator keeps the copies they ticked after reviewing them: {@code {restore: [name]}} to
   * {@code {restored: [name]}}. Nothing is restored that isn't named, or isn't waiting.
   */
  @POST
  @Path( "/settings-restore" )
  @jakarta.ws.rs.Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response restoreSettings( String body ) {
    return restoreReply( LoadTimeQueries.isAdmin(), settingsFiles(), body ).response();
  }

  static LoadTimeQueryResource.Reply pendingReply( boolean isAdmin, List<SettingsFile> files ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can restore settings" );
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for ( SettingsFile f : files ) {
      String json = f.waiting();
      if ( json != null ) {
        Map<String, Object> one = new LinkedHashMap<>();
        one.put( "name", f.name() );
        one.put( "preview", preview( f.name(), json ) );
        out.add( one );
      }
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "pending", out ) );
  }

  /**
   * What a waiting copy holds, as an administrator reviews it: every load-time query's name, connection and full SQL
   * (as written, even ones the list would reject); the assistant's switches (its AI provider is set in the Console, so a
   * copy never restores one, and no key is shown); the builder's switch.
   */
  static Object preview( String name, String json ) {
    try {
      com.fasterxml.jackson.databind.JsonNode in = Json.parse( json );
      switch ( name ) {
        case "load-time-queries.json": {
          List<Map<String, Object>> qs = new ArrayList<>();
          com.fasterxml.jackson.databind.JsonNode list = in.isArray() ? in : in.path( "queries" );
          for ( com.fasterxml.jackson.databind.JsonNode q : list ) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put( "name", Json.text( q, "name", Json.text( q, "id", "" ) ) );
            m.put( "connection", Json.text( q, "connection", "" ) );
            m.put( "sql", Json.text( q, "sql", "" ) );
            qs.add( m );
          }
          return Map.of( "queries", qs );
        }
        case "widget-assistant.json":
          return WidgetAssistant.Settings.parse( json ).restoreView();
        case "dashboard-builder.json":
          return Map.of( "onlyCertified", in.path( "onlyCertified" ).asBoolean( false ) );
        default:
          return Map.of( "error", "Not a settings file Studio Dashboards knows" );
      }
    } catch ( RuntimeException e ) {
      return Map.of( "error", "The saved copy couldn't be read" );
    }
  }

  static LoadTimeQueryResource.Reply restoreReply( boolean isAdmin, List<SettingsFile> files, String body ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can restore settings" );
    }
    java.util.Set<String> ticked = new java.util.HashSet<>();
    try {
      Json.parse( body == null || body.isBlank() ? "{}" : body ).path( "restore" ).forEach( n -> ticked.add( n.asText() ) );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    if ( ticked.isEmpty() ) {
      return LoadTimeQueryResource.Reply.error( 400, "Tick the settings to restore after reviewing them" );
    }
    List<String> names = new ArrayList<>();
    try {
      for ( SettingsFile f : files ) {
        if ( ticked.contains( f.name() ) && f.pending() && f.restore() ) {
          names.add( f.name() );
        }
      }
    } catch ( java.io.IOException e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't restore the settings: " + e.getMessage() );
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "restored", names ) );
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
