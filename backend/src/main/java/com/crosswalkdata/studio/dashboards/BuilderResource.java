/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.studio.common.PluginQueries;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.AnalysisCheck;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The dashboard builder's settings (CWBA-299): whether "Chart or table from data…" lists only certified datasets.
 * Kept in an administrator's settings file on the server's file system ({@link SettingsFile}).
 * <ul>
 *   <li>GET /pentaho/plugin/studio-dashboards/api/builder/settings: {@code {onlyCertified, admin}}</li>
 *   <li>PUT /pentaho/plugin/studio-dashboards/api/builder/settings: administrators only, {@code {onlyCertified}}</li>
 *   <li>POST /pentaho/plugin/studio-dashboards/api/builder/table: runs a table built in the dashboard (CWBA-300),
 *   {@code {query, filters, preview}}, checked by {@link InlineTables} and run as the user</li>
 *   <li>POST /pentaho/plugin/studio-dashboards/api/builder/chart: runs one query of a chart or pivot built in the
 *   dashboard (CWBA-303), {@code {query, mdx}}, checked by {@link InlineCharts}, run as the user and capped</li>
 *   <li>POST /pentaho/plugin/studio-dashboards/api/builder/model-chart: a chart on a metadata model (CWBA-304),
 *   {@code {query, filters}}: a grouped query built by {@link InlineModelCharts} and run as the user (row-level
 *   security in the SQL), answered as a cell set of at most 1,000 points</li>
 * </ul>
 * The switch decides what the picker offers; it isn't a permission. What a user can read is decided by the sources
 * themselves (dataset sharing, Mondrian roles, metadata security), which the builder never goes around.
 */
@Path( "/studio-dashboards/api/builder" )
public class BuilderResource {
  private static final Log LOG = LogFactory.getLog( BuilderResource.class );
  static final LoadTimeQueries.Store SETTINGS = LoadTimeQueries.adminFile( "dashboard-builder.json", "Studio Dashboards builder" );

  private final LoadTimeQueries.Store store;
  private final BooleanSupplier admin;
  private final Supplier<String> user;
  private final Reports reports;
  private final Cubes cubes;
  /** Certified metrics (CWBA-160, CWBA-804) and the formula of a metric on a model; replaceable in tests. */
  Supplier<MetricCatalog> metrics = MetricCatalog::server;
  InlineModelCharts.Formulas formulas = InlineModelCharts.PLUGIN_FORMULAS;

  /** The analytics plugin, in the caller's session: describe a cube, run MDX. */
  interface Cubes {
    JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure;

    JsonNode run( String catalog, String mdx ) throws PluginQueries.Failure;
  }

  static final Cubes PLUGIN_CUBES = new Cubes() {
    @Override
    public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
      return WidgetAssistantResource.describeInPlugin( "olap", Json.MAPPER.createObjectNode().put( "catalog", catalog ).put( "cube", cube ) );
    }

    @Override
    public JsonNode run( String catalog, String mdx ) throws PluginQueries.Failure {
      return Json.parse( PluginQueries.run( "xview", Json.MAPPER.createObjectNode().put( "catalog", catalog ).put( "mdx", mdx ).toString() ) );
    }
  };

  /** The largest request a table may send (its definition and the dashboard's filters). */
  static final int MAX_BODY = 200_000;

  /** The reporting plugin, in the caller's session: describe a model, run a query body. */
  interface Reports {
    JsonNode describe( String domain, String model ) throws PluginQueries.Failure;

    JsonNode run( JsonNode body ) throws PluginQueries.Failure;
  }

  static final Reports PLUGIN = new Reports() {
    @Override
    public JsonNode describe( String domain, String model ) throws PluginQueries.Failure {
      return WidgetAssistantResource.describeInPlugin( "meta", Json.MAPPER.createObjectNode().put( "domain", domain ).put( "model", model ) );
    }

    @Override
    public JsonNode run( JsonNode body ) throws PluginQueries.Failure {
      return Json.parse( PluginQueries.run( "xtable", body.toString() ) );
    }
  };

  public BuilderResource() {
    this( SETTINGS, LoadTimeQueries::isAdmin, BuilderResource::sessionUser, PLUGIN, PLUGIN_CUBES );
  }

  BuilderResource( LoadTimeQueries.Store store, BooleanSupplier admin, Supplier<String> user, Reports reports ) {
    this( store, admin, user, reports, PLUGIN_CUBES );
  }

  BuilderResource( LoadTimeQueries.Store store, BooleanSupplier admin, Supplier<String> user, Reports reports, Cubes cubes ) {
    this.store = store;
    this.admin = admin;
    this.user = user;
    this.reports = reports;
    this.cubes = cubes;
  }

  private static String sessionUser() {
    IPentahoSession s = PentahoSessionHolder.getSession();
    return s == null ? "?" : s.getName();
  }

  /** The stored switch, or off when the file is missing, unreadable, or not administrator-only. */
  boolean onlyCertified() {
    try {
      if ( !store.trusted() ) {
        return false;
      }
      String json = store.read();
      return json != null && !json.isBlank() && Json.parse( json ).path( "onlyCertified" ).asBoolean( false );
    } catch ( Exception e ) {
      LOG.warn( "Dashboard builder: couldn't read its settings", e );
      return false;
    }
  }

  @GET
  @Path( "/settings" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response settings() {
    return settings( admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply settings( boolean isAdmin ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "onlyCertified", onlyCertified() );
    m.put( "admin", isAdmin );
    return new LoadTimeQueryResource.Reply( 200, m );
  }

  @PUT
  @Path( "/settings" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response save( String body ) {
    return save( body, admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply save( String body, boolean isAdmin ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can change the dashboard builder's settings" );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the settings" );
    }
    if ( !in.path( "onlyCertified" ).isBoolean() ) {
      return LoadTimeQueryResource.Reply.error( 400, "onlyCertified must be true or false" );
    }
    boolean only = in.path( "onlyCertified" ).asBoolean();
    try {
      store.write( Json.MAPPER.createObjectNode().put( "onlyCertified", only ).toString() );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't save the settings: " + e.getMessage() );
    }
    LOG.info( "Dashboard builder: " + user.get() + " set only-certified datasets " + ( only ? "on" : "off" ) );
    return settings( true );
  }

  /**
   * CWBA-164: with {@code previewRole} in the body, an administrator's preview as role: the run happens as a stand-in
   * user with only that role ({@link Preview}); anyone else asking is refused.
   */
  static LoadTimeQueryResource.Reply previewed( String body, java.util.function.Supplier<LoadTimeQueryResource.Reply> run ) {
    Preview.Identity preview;
    try {
      JsonNode in = body == null || body.length() > MAX_BODY ? null : Json.parse( body );
      preview = in == null ? null : Preview.identity( Json.text( in, "previewRole", "" ), Json.text( in, "previewPath", "" ), Preview.PLATFORM );
    } catch ( Preview.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( RuntimeException e ) {
      preview = null; // the run itself answers a body it can't read
    }
    return preview == null ? run.get() : preview.run( run );
  }

  @POST
  @Path( "/table" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response table( String body ) {
    return previewed( body, () -> runTable( body ) ).response();
  }

  /**
   * Runs an inline table: checks the definition against the model as this user reads it, builds the query here, and
   * cuts the answer at the table's limit within the server's cap (500 for a preview, 5,000 for a table).
   */
  LoadTimeQueryResource.Reply runTable( String body ) {
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "That table definition is too large." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    JsonNode query = in.path( "query" );
    int cap = in.path( "preview" ).asBoolean( false ) ? InlineTables.PREVIEW_ROWS : InlineTables.TABLE_ROWS;
    String[] src;
    try {
      src = InlineTables.source( query );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    JsonNode model;
    try {
      model = reports.describe( src[0], src[1] );
    } catch ( PluginQueries.Failure e ) {
      // a model the user can't read is refused the same way as one that isn't there
      return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
    }
    ObjectNode q;
    try {
      q = InlineTables.body( query, InlineTables.columns( model ), in.path( "filters" ), cap );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    try {
      int shown = InlineTables.rows( query, cap );
      return new LoadTimeQueryResource.Reply( 200, InlineTables.capped( reports.run( q ), shown, cap ) );
    } catch ( PluginQueries.Failure e ) {
      // the plugin's message can name tables and columns behind the model: administrators see it, the log keeps it
      LOG.info( "Dashboard builder: a table for " + user.get() + " on " + src[0] + " / " + src[1] + " failed (" + e.status + ")" );
      LOG.debug( "Dashboard builder: the reporting plugin answered", e );
      if ( e.status == 403 ) {
        return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
      }
      return LoadTimeQueryResource.Reply.error( 502, "The table couldn't be run" + ( admin.getAsBoolean() ? ": " + e.getMessage() : ". Try again, or ask an administrator." ) );
    }
  }

  @POST
  @Path( "/chart" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response chart( String body ) {
    return previewed( body, () -> runChart( body ) ).response();
  }

  /**
   * Runs one query of an inline chart or pivot: checks the definition against the cube as this user reads it, checks
   * the MDX reads that cube, runs it in the user's session and cuts the cells at the server's cap (1,000 points for
   * a chart, 5,000 cells for a pivot table).
   */
  LoadTimeQueryResource.Reply runChart( String body ) {
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "That chart definition is too large." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    JsonNode query = in.path( "query" );
    String mdx = Json.text( in, "mdx", "" );
    String[] src;
    try {
      src = InlineCharts.source( query );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    JsonNode meta;
    try {
      meta = cubes.describe( src[0], src[1] );
    } catch ( PluginQueries.Failure e ) {
      return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
    }
    try {
      AnalysisCheck.check( query.path( "spec" ), new CubeModel( meta ) );
      InlineCharts.checkMdx( mdx, src[1] );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    try {
      return new LoadTimeQueryResource.Reply( 200, InlineCharts.capped( cubes.run( src[0], mdx ), InlineCharts.cap( query ) ) );
    } catch ( PluginQueries.Failure e ) {
      LOG.info( "Dashboard builder: a chart for " + user.get() + " on " + src[0] + " / " + src[1] + " failed (" + e.status + ")" );
      LOG.debug( "Dashboard builder: the analytics plugin answered", e );
      if ( e.status == 403 ) {
        return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
      }
      return LoadTimeQueryResource.Reply.error( 502, "The chart couldn't be run" + ( admin.getAsBoolean() ? ": " + e.getMessage() : ". Try again, or ask an administrator." ) );
    }
  }

  @POST
  @Path( "/model-chart" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response modelChart( String body ) {
    return previewed( body, () -> runModelChart( body ) ).response();
  }

  /**
   * Runs a chart on a metadata model: checks it against the model as this user reads it, builds the grouped query
   * here and runs it through the reporting plugin in the user's session, so the model's row-level security is in the
   * SQL; answers a cell set of at most 1,000 points.
   */
  LoadTimeQueryResource.Reply runModelChart( String body ) {
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "That chart definition is too large." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    JsonNode query = in.path( "query" );
    String[] src;
    try {
      src = InlineModelCharts.source( query );
      // metrics on the model (CWBA-804): their current definition from the catalog, never one the request carries
      query = InlineWidgets.withModelMetrics( query, metrics );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    JsonNode model;
    try {
      model = reports.describe( src[0], src[1] );
    } catch ( PluginQueries.Failure e ) {
      return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
    }
    InlineModelCharts.Plan plan;
    try {
      plan = InlineModelCharts.plan( query, InlineTables.columns( model ), in.path( "filters" ) );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    try {
      return new LoadTimeQueryResource.Reply( 200, InlineModelCharts.cellSet( InlineModelCharts.measured( reports.run( plan.body ), plan, formulas ), plan ) );
    } catch ( PluginQueries.Failure e ) {
      LOG.info( "Dashboard builder: a model chart for " + user.get() + " on " + src[0] + " / " + src[1] + " failed (" + e.status + ")" );
      LOG.debug( "Dashboard builder: the reporting plugin answered", e );
      if ( e.status == 403 ) {
        return LoadTimeQueryResource.Reply.error( 403, InlineWidgets.noAccess( e ) );
      }
      if ( e.status == 501 ) {
        return LoadTimeQueryResource.Reply.error( 503, InlineWidgets.NO_FORMULAS );
      }
      return LoadTimeQueryResource.Reply.error( 502, "The chart couldn't be run" + ( admin.getAsBoolean() ? ": " + e.getMessage() : ". Try again, or ask an administrator." ) );
    }
  }
}
