/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The certified metrics catalog (CWBA-160), see {@link MetricCatalog}.
 * <ul>
 *   <li>GET api/metrics[?catalog&amp;cube | ?domain&amp;model]: the metrics on cubes and report models the caller can read
 *   (CWBA-804), with what the caller may do</li>
 *   <li>POST api/metrics: a new draft (Create Content); its formula is tried on the cube as the caller</li>
 *   <li>PUT api/metrics/{id}: the owner changes a draft, a certifier any metric; names the {@code version} read</li>
 *   <li>PUT / DELETE api/metrics/{id}/certification: certifiers only</li>
 *   <li>DELETE api/metrics/{id}: the owner's draft; certified metrics by certifiers and administrators only</li>
 *   <li>GET / PUT api/metrics/settings: the certifying role and the formula check's time limit; PUT for administrators</li>
 *   <li>GET api/metrics/{id}/usage: the dashboards and saved analyses using the metric that the caller can open (CWBA-803, CWBA-814, {@link MetricUsage});
 *   certifiers and administrators also get how many more there are, never their names</li>
 * </ul>
 * Certifying, removing a certification, changing a certified metric and deleting one are logged on
 * {@code helix.audit.studio-dashboards} with the metric's id and name; formulas are never logged.
 */
@Path( "/studio-dashboards/api/metrics" )
public class MetricsResource {
  private static final Log LOG = LogFactory.getLog( MetricsResource.class );
  static final int MAX_BODY = 16 * 1024;
  static final int DEFAULT_CHECK_SECONDS = 30;
  static final LoadTimeQueries.Store SETTINGS = LoadTimeQueries.adminFile( "metrics.json", "Studio Dashboards metrics catalog settings" );

  /** Who is asking, as the server knows them: name and roles; null when not signed in. */
  interface Identity {
    String name();

    Set<String> roles();
  }

  /** Can the caller read this cube; tries a formula on it as the caller. */
  interface Cubes {
    boolean readable( String catalog, String cube );

    /** Runs the formula once on the cube; throws with the reason when it fails. */
    void check( String catalog, String cube, String formula, int seconds ) throws CheckFailed, TimeoutException;
  }

  /**
   * The report models (CWBA-804), through the reporting plugin in the caller's session: whether the caller can read a
   * model, its columns as they see them, a metric's formula checked, and its inputs queried and worked out once.
   */
  interface Models {
    boolean readable( String domain, String model );

    /** The model's columns as the caller sees them, by id. */
    Map<String, JsonNode> columns( String domain, String model ) throws PluginQueries.Failure;

    /** Why the formula can't be used over these input names, or null. */
    String formulaProblem( String formula, List<String> inputs ) throws PluginQueries.Failure;

    /** Queries the inputs (a few rows) and works the formula out on them as the caller; throws with the reason. */
    void check( String domain, String model, JsonNode inputs, String formula, int seconds ) throws CheckFailed, TimeoutException;
  }

  /** A dashboard or saved analysis as the caller sees it, by file id: {path, title}; null when the caller can't open it or it's gone. */
  interface Dashboards {
    String[] open( String fileId );
  }

  static final class CheckFailed extends Exception {
    CheckFailed( String message ) {
      super( message );
    }
  }

  private final MetricCatalog catalog;
  private final LoadTimeQueries.Store settings;
  private final Supplier<Identity> identity;
  private final BooleanSupplier admin;
  private final BooleanSupplier canCreate;
  private final Cubes cubes;
  private final Models models;
  private final Supplier<MetricUsage> usage;
  private final Dashboards dashboards;

  public MetricsResource() {
    this( MetricCatalog.server(), SETTINGS, MetricsResource::sessionIdentity, LoadTimeQueries::isAdmin, MetricsResource::mayCreate, new PluginCubes(),
      MetricUsage::server, MetricsResource::openAsCaller, new PluginModels() );
  }

  MetricsResource( MetricCatalog catalog, LoadTimeQueries.Store settings, Supplier<Identity> identity, BooleanSupplier admin, BooleanSupplier canCreate, Cubes cubes ) {
    this( catalog, settings, identity, admin, canCreate, cubes, MetricUsage::server, MetricsResource::openAsCaller, new PluginModels() );
  }

  MetricsResource( MetricCatalog catalog, LoadTimeQueries.Store settings, Supplier<Identity> identity, BooleanSupplier admin, BooleanSupplier canCreate, Cubes cubes,
                   Models models ) {
    this( catalog, settings, identity, admin, canCreate, cubes, MetricUsage::server, MetricsResource::openAsCaller, models );
  }

  MetricsResource( MetricCatalog catalog, LoadTimeQueries.Store settings, Supplier<Identity> identity, BooleanSupplier admin, BooleanSupplier canCreate, Cubes cubes,
                   Supplier<MetricUsage> usage, Dashboards dashboards ) {
    this( catalog, settings, identity, admin, canCreate, cubes, usage, dashboards, new PluginModels() );
  }

  MetricsResource( MetricCatalog catalog, LoadTimeQueries.Store settings, Supplier<Identity> identity, BooleanSupplier admin, BooleanSupplier canCreate, Cubes cubes,
                   Supplier<MetricUsage> usage, Dashboards dashboards, Models models ) {
    this.usage = usage;
    this.dashboards = dashboards;
    this.models = models;
    this.catalog = catalog;
    this.settings = settings;
    this.identity = identity;
    this.admin = admin;
    this.canCreate = canCreate;
    this.cubes = cubes;
  }

  // ---- settings ----

  /** The stored settings, or the defaults when unset or not administrator-only. */
  JsonNode stored() {
    try {
      if ( settings.trusted() ) {
        String json = settings.read();
        if ( json != null && !json.isBlank() ) {
          return Json.parse( json );
        }
      }
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't read its settings", e );
    }
    return Json.MAPPER.createObjectNode();
  }

  String certifyRole() {
    return Json.text( stored(), "certifyRole", "" );
  }

  int checkSeconds() {
    int s = stored().path( "checkSeconds" ).asInt( DEFAULT_CHECK_SECONDS );
    return s >= 1 && s <= 300 ? s : DEFAULT_CHECK_SECONDS;
  }

  MetricCatalog.Caller caller() {
    Identity id = identity.get();
    if ( id == null ) {
      return null;
    }
    String role = certifyRole();
    boolean isAdmin = admin.getAsBoolean();
    return new MetricCatalog.Caller( id.name(), isAdmin, !role.isEmpty() && id.roles().contains( role ), canCreate.getAsBoolean() );
  }

  @GET
  @Path( "/settings" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response settings() {
    return settingsReply().response();
  }

  LoadTimeQueryResource.Reply settingsReply() {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "admin", c.admin );
    m.put( "canCertify", c.certifier );
    if ( c.admin ) {
      m.put( "certifyRole", certifyRole() );
      m.put( "checkSeconds", checkSeconds() );
    }
    return new LoadTimeQueryResource.Reply( 200, m );
  }

  @PUT
  @Path( "/settings" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response saveSettings( String body ) {
    return saveSettingsReply( body ).response();
  }

  LoadTimeQueryResource.Reply saveSettingsReply( String body ) {
    MetricCatalog.Caller c = caller();
    if ( c == null || !c.admin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can change the metrics catalog's settings" );
    }
    JsonNode in;
    try {
      in = parse( body );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    }
    String role = Json.text( in, "certifyRole", "" ).trim();
    if ( role.length() > 200 || role.chars().anyMatch( Character::isISOControl ) ) {
      return LoadTimeQueryResource.Reply.error( 400, "The certifying role's name is too long" );
    }
    int seconds = in.path( "checkSeconds" ).asInt( DEFAULT_CHECK_SECONDS );
    if ( seconds < 1 || seconds > 300 ) {
      return LoadTimeQueryResource.Reply.error( 400, "The formula check's time limit is 1 to 300 seconds" );
    }
    try {
      settings.write( Json.MAPPER.createObjectNode().put( "certifyRole", role ).put( "checkSeconds", seconds ).toString() );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't save the settings" );
    }
    Preview.AUDIT.warn( "Metrics catalog: " + c.name + " set the certifying role to '" + role + "'" );
    return settingsReply();
  }

  // ---- the catalog ----

  @GET
  @Produces( MediaType.APPLICATION_JSON )
  public Response list( @QueryParam( "catalog" ) String cat, @QueryParam( "cube" ) String cube, @QueryParam( "domain" ) String domain,
                        @QueryParam( "model" ) String model ) {
    return listReply( cat, cube, domain, model ).response();
  }

  LoadTimeQueryResource.Reply listReply( String cat, String cube ) {
    return listReply( cat, cube, null, null );
  }

  private static boolean given( String s ) {
    return s != null && !s.isEmpty();
  }

  LoadTimeQueryResource.Reply listReply( String cat, String cube, String domain, String model ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    List<ObjectNode> all;
    try {
      all = catalog.all();
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't read it", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metrics catalog couldn't be read" );
    }
    ArrayNode out = Json.MAPPER.createArrayNode();
    Map<String, Boolean> seen = new LinkedHashMap<>();
    boolean cubeAsked = given( cat ) || given( cube );
    boolean modelAsked = given( domain ) || given( model );
    for ( ObjectNode m : all ) {
      boolean onModel = MetricCatalog.onModel( m );
      String first = Json.text( m, onModel ? "domain" : "catalog", "" );
      String second = Json.text( m, onModel ? "model" : "cube", "" );
      if ( onModel ? cubeAsked || ( given( domain ) && !domain.equals( first ) ) || ( given( model ) && !model.equals( second ) )
        : modelAsked || ( given( cat ) && !cat.equals( first ) ) || ( given( cube ) && !cube.equals( second ) ) ) {
        continue;
      }
      // only metrics on sources the caller can read: their names and source names stay hidden from everyone else
      if ( seen.computeIfAbsent( MetricCatalog.sourceKey( m ), k -> readable( m ) ) ) {
        out.add( MetricCatalog.view( c, m ) );
      }
    }
    Map<String, Object> reply = new LinkedHashMap<>();
    reply.put( "metrics", out );
    reply.put( "canCreate", c.canCreate || c.certifier );
    reply.put( "canCertify", c.certifier );
    return new LoadTimeQueryResource.Reply( 200, reply );
  }

  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response create( String body ) {
    return createReply( body ).response();
  }

  LoadTimeQueryResource.Reply createReply( String body ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      if ( !c.canCreate && !c.certifier ) {
        throw new MetricCatalog.Refused( 403, "You need permission to create content to add a metric." );
      }
      JsonNode in = parse( body );
      MetricCatalog.precheck( in );
      if ( !readable( in ) ) {
        throw new MetricCatalog.Refused( 403, MetricCatalog.onModel( in ) ? "You don't have access to this model." : "You don't have access to this cube." );
      }
      String verified = check( in, in );
      ObjectNode m = catalog.create( c, in );
      LOG.info( "Metrics catalog: " + c.name + " added the draft " + Json.text( m, "id", "" ) );
      return reply( c, m, verified );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't save", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metric couldn't be saved" );
    }
  }

  @PUT
  @Path( "/{id}" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response update( @PathParam( "id" ) String id, String body ) {
    return updateReply( id, body ).response();
  }

  LoadTimeQueryResource.Reply updateReply( String id, String body ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      ObjectNode old = visible( id );
      if ( !MetricCatalog.canEdit( c, old ) ) {
        throw new MetricCatalog.Refused( 403, MetricCatalog.certified( old ) ? "Only people who certify metrics can change a certified metric." : "Only the metric's owner can change this draft." );
      }
      JsonNode in = parse( body );
      MetricCatalog.precheck( in, MetricCatalog.onModel( old ) );
      if ( in.path( "version" ).asInt( -1 ) != old.path( "version" ).asInt( 0 ) ) {
        throw new MetricCatalog.Refused( 409, "Someone changed this metric since you opened it. Reload it and try again." );
      }
      String verified = check( old, in );
      ObjectNode m = catalog.update( c, id, in );
      if ( MetricCatalog.certified( m ) ) {
        Preview.AUDIT.warn( "Metrics catalog: " + c.name + " changed the certified metric " + id + " (" + Json.text( m, "name", "" ) + ")" );
      }
      return reply( c, m, verified );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't save", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metric couldn't be saved" );
    }
  }

  @PUT
  @Path( "/{id}/certification" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response certify( @PathParam( "id" ) String id, String body ) {
    return certifyReply( id, body ).response();
  }

  LoadTimeQueryResource.Reply certifyReply( String id, String body ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      visible( id );
      ObjectNode m = catalog.certify( c, id, parse( body ) );
      Preview.AUDIT.warn( "Metrics catalog: " + c.name + " certified " + id + " (" + Json.text( m, "name", "" ) + ")" );
      return reply( c, m, null );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't save", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metric couldn't be saved" );
    }
  }

  @DELETE
  @Path( "/{id}/certification" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response uncertify( @PathParam( "id" ) String id, @QueryParam( "version" ) Integer version ) {
    return uncertifyReply( id, version ).response();
  }

  LoadTimeQueryResource.Reply uncertifyReply( String id, Integer version ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      visible( id );
      ObjectNode in = Json.MAPPER.createObjectNode();
      if ( version != null ) {
        in.put( "version", version );
      }
      ObjectNode m = catalog.uncertify( c, id, in );
      Preview.AUDIT.warn( "Metrics catalog: " + c.name + " removed the certification of " + id + " (" + Json.text( m, "name", "" ) + ")" );
      return reply( c, m, null );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't save", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metric couldn't be saved" );
    }
  }

  @DELETE
  @Path( "/{id}" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response delete( @PathParam( "id" ) String id ) {
    return deleteReply( id ).response();
  }

  LoadTimeQueryResource.Reply deleteReply( String id ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      visible( id );
      ObjectNode m = catalog.delete( c, id );
      String line = "Metrics catalog: " + c.name + " deleted " + ( MetricCatalog.certified( m ) ? "the certified metric " : "the draft " ) + id + " (" + Json.text( m, "name", "" ) + ")";
      if ( MetricCatalog.certified( m ) ) {
        Preview.AUDIT.warn( line );
      } else {
        LOG.info( line );
      }
      Map<String, Object> r = new LinkedHashMap<>();
      r.put( "deleted", id );
      return new LoadTimeQueryResource.Reply( 200, r );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't save", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metric couldn't be saved" );
    }
  }

  // ---- where a metric is used (CWBA-803) ----

  static final int USAGE_LISTED = 200;
  static final long USAGE_KEEP_MS = 60_000;

  @GET
  @Path( "/{id}/usage" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response usage( @PathParam( "id" ) String id ) {
    return usageReply( id ).response();
  }

  /**
   * The dashboards ({@code dashboards}, {@code count}) and saved analyses ({@code analyses}, {@code analysisCount})
   * using the metric that the caller can open, at most {@value #USAGE_LISTED} of each, in path order; the counts count
   * only those. Certifiers and administrators also get {@code more} and {@code analysisMore}: how many the caller can't
   * open, as numbers. Each file is checked as the caller, at most {@code metrics-usage-checks-per-request} per group
   * (at least {@value #USAGE_LISTED}); a reply is kept a minute per user, metric and index.
   */
  LoadTimeQueryResource.Reply usageReply( String id ) {
    MetricCatalog.Caller c = caller();
    if ( c == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      visible( id );
    } catch ( MetricCatalog.Refused e ) {
      return LoadTimeQueryResource.Reply.error( e.status, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Metrics catalog: couldn't read it", e );
      return LoadTimeQueryResource.Reply.error( 500, "The metrics catalog couldn't be read" );
    }
    MetricUsage index = usage.get();
    MetricUsage.Snapshot s = index.current();
    Map<String, Object> r = new LinkedHashMap<>();
    r.put( "metric", id );
    if ( s == null ) {
      r.put( "indexing", true );
      return new LoadTimeQueryResource.Reply( 200, r );
    }
    boolean counts = c.certifier || c.admin;
    Identity who = identity.get();
    String key = c.name + "\n" + ( who == null ? 0 : who.roles().hashCode() ) + "\n" + counts + "\n" + id + "\n" + s.asOf;
    long now = System.currentTimeMillis();
    Object[] hit = index.replies.get( key );
    if ( hit != null && now - (long) hit[0] < USAGE_KEEP_MS ) {
      return new LoadTimeQueryResource.Reply( 200, hit[1] );
    }
    long cap = Math.max( USAGE_LISTED, index.checksPerRequest.getAsLong() );
    r.put( "asOf", s.asOf );
    r.put( "partial", s.partial );
    // dashboards, then saved analyses (CWBA-814): each checked as the caller, each with its own budget of checks
    group( r, "", "dashboards", s.dashboards( id ), cap, counts );
    group( r, "analysis", "analyses", s.analyses( id ), cap, counts );
    if ( index.replies.size() > 10_000 ) {
      index.replies.clear();
    }
    index.replies.put( key, new Object[] { now, r } );
    return new LoadTimeQueryResource.Reply( 200, r );
  }

  /**
   * One group of files: those the caller can open, listed (at most {@value #USAGE_LISTED}) and counted; for certifiers
   * and administrators also how many they can't open and how many weren't checked. Keys: {@code count}, {@code more},
   * {@code unchecked} with the prefix ({@code analysisCount}, ...), and the list under {@code list}.
   */
  private void group( Map<String, Object> r, String prefix, String list, List<String> ids, long cap, boolean counts ) {
    ArrayNode listed = Json.MAPPER.createArrayNode();
    int count = 0;
    int hidden = 0;
    int checked = 0;
    for ( String fileId : ids ) {
      if ( checked >= cap ) {
        break;
      }
      checked++;
      String[] d = dashboards.open( fileId );
      if ( d == null ) {
        hidden++;
        continue;
      }
      count++;
      if ( listed.size() < USAGE_LISTED ) {
        listed.addObject().put( "path", d[0] ).put( "title", d[1] );
      }
    }
    r.put( key( prefix, "count" ), count );
    r.put( list, listed );
    if ( counts ) {
      // certifiers and administrators only: how many more, never which; non-certifiers learn nothing about the rest
      r.put( key( prefix, "more" ), hidden );
      if ( checked < ids.size() ) {
        r.put( key( prefix, "unchecked" ), ids.size() - checked );
      }
    }
  }

  private static String key( String prefix, String name ) {
    return prefix.isEmpty() ? name : prefix + Character.toUpperCase( name.charAt( 0 ) ) + name.substring( 1 );
  }

  /** The file as the signed-in user's repository shows it; null when they can't open it. */
  static String[] openAsCaller( String fileId ) {
    try {
      IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
      RepositoryFile f = repo == null ? null : repo.getFileById( fileId );
      if ( f == null || f.isFolder() ) {
        return null;
      }
      String title = f.getTitle() == null || f.getTitle().isBlank() ? f.getName() : f.getTitle();
      return new String[] { f.getPath(), title };
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  // ---- helpers ----

  /** The metric, when the caller can read its cube; otherwise it's answered as if it didn't exist. */
  private ObjectNode visible( String id ) throws Exception {
    ObjectNode m = catalog.find( id );
    if ( m == null || !readable( m ) ) {
      throw new MetricCatalog.Refused( 404, "There is no such metric." );
    }
    return m;
  }

  private static JsonNode parse( String body ) throws MetricCatalog.Refused {
    if ( body == null || body.length() > MAX_BODY ) {
      throw new MetricCatalog.Refused( 413, "The request is too large" );
    }
    try {
      JsonNode in = Json.parse( body );
      if ( !in.isObject() ) {
        throw new MetricCatalog.Refused( 400, "Couldn't read the request" );
      }
      return in;
    } catch ( RuntimeException e ) {
      throw new MetricCatalog.Refused( 400, "Couldn't read the request" );
    }
  }

  /**
   * Tries the formula on the cube as the caller: a formula that fails is refused. A check that runs out of time
   * doesn't stop the save; the answer says the formula couldn't be verified ("unverified"), otherwise "ok".
   */
  /** Whether the caller can read a metric's source: its cube, or its report model. */
  private boolean readable( JsonNode m ) {
    return MetricCatalog.onModel( m ) ? models.readable( Json.text( m, "domain", "" ), Json.text( m, "model", "" ) )
      : cubes.readable( Json.text( m, "catalog", "" ), Json.text( m, "cube", "" ) );
  }

  /** Checks {@code in}'s formula (and inputs) on {@code source}'s cube or model, as the caller. */
  private String check( JsonNode source, JsonNode in ) throws MetricCatalog.Refused {
    if ( !MetricCatalog.onModel( source ) ) {
      return check( Json.text( source, "catalog", "" ), Json.text( source, "cube", "" ), Json.text( in, "formula", "" ) );
    }
    String domain = Json.text( source, "domain", "" );
    String model = Json.text( source, "model", "" );
    String formula = Json.text( in, "formula", "" ).trim();
    JsonNode inputs = MetricCatalog.inputs( in );
    List<String> names = new java.util.ArrayList<>();
    try {
      // each input a column the caller can see in the model; a sum, average, minimum or maximum of a number
      Map<String, JsonNode> columns = models.columns( domain, model );
      for ( JsonNode i : inputs ) {
        JsonNode col = columns.get( Json.text( i, "column", "" ) );
        if ( col == null ) {
          throw new MetricCatalog.Refused( 400, "The input " + Json.text( i, "name", "" ) + ": " + InlineTables.NO_FIELD );
        }
        String agg = Json.text( i, "agg", "" );
        if ( !"COUNT".equals( agg ) && !"COUNT_DISTINCT".equals( agg ) && !"NUMERIC".equalsIgnoreCase( Json.text( col, "dataType", "NUMERIC" ) ) ) {
          throw new MetricCatalog.Refused( 400, "The input " + Json.text( i, "name", "" ) + " adds up a column that isn't a number; count it instead." );
        }
        names.add( Json.text( i, "name", "" ) );
      }
      String problem = models.formulaProblem( formula, names );
      if ( problem != null ) {
        throw new MetricCatalog.Refused( 400, "The formula can't be used: " + problem );
      }
    } catch ( PluginQueries.Failure e ) {
      throw new MetricCatalog.Refused( e.status == 501 ? 503 : e.status == 403 ? 403 : 502,
        e.status == 501 ? "Metrics on models need Studio Reporting." : e.status == 403 ? "You don't have access to this model." : "The model couldn't be read." );
    }
    try {
      models.check( domain, model, inputs, formula, checkSeconds() );
      return "ok";
    } catch ( TimeoutException e ) {
      return "unverified";
    } catch ( CheckFailed e ) {
      throw new MetricCatalog.Refused( 400, "The metric didn't run on the model: " + e.getMessage() );
    }
  }

  private String check( String cat, String cube, String formula ) throws MetricCatalog.Refused {
    try {
      cubes.check( cat, cube, formula.trim(), checkSeconds() );
      return "ok";
    } catch ( TimeoutException e ) {
      return "unverified";
    } catch ( CheckFailed e ) {
      throw new MetricCatalog.Refused( 400, "The formula didn't run on the cube: " + e.getMessage() );
    }
  }

  private static LoadTimeQueryResource.Reply reply( MetricCatalog.Caller c, ObjectNode m, String verified ) {
    ObjectNode v = MetricCatalog.view( c, m );
    if ( verified != null ) {
      v.put( "check", verified );
    }
    return new LoadTimeQueryResource.Reply( 200, v );
  }

  // ---- the platform ----

  static Identity sessionIdentity() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    IPentahoSession session = PentahoSessionHolder.getSession();
    if ( auth == null || !auth.isAuthenticated() || session == null || session.getName() == null || !session.getName().equals( auth.getName() ) ) {
      return null;
    }
    Set<String> roles = new HashSet<>();
    for ( GrantedAuthority a : auth.getAuthorities() ) {
      roles.add( a.getAuthority() );
    }
    String name = auth.getName();
    return new Identity() {
      @Override
      public String name() {
        return name;
      }

      @Override
      public Set<String> roles() {
        return roles;
      }
    };
  }

  /** Create Content, as the repository's own create action. */
  static boolean mayCreate() {
    IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
    return policy != null && policy.isAllowed( "org.pentaho.repository.create" );
  }

  /** Cube access and the formula check, through the analytics plugin in the caller's session. */
  static final class PluginCubes implements Cubes {
    private static final long KEEP_MS = 60_000;
    private static final ExecutorService CHECKS = Executors.newFixedThreadPool( 2, r -> {
      Thread t = new Thread( r, "studio-dashboards-metric-check" );
      t.setDaemon( true );
      return t;
    } );
    /** Whether a user could read a cube, for a minute: user, catalog, cube to (time, answer). */
    private final Map<String, long[]> readable = new ConcurrentHashMap<>();

    @Override
    public boolean readable( String catalog, String cube ) {
      Identity id = sessionIdentity();
      if ( id == null || catalog == null || cube == null || catalog.isEmpty() || cube.isEmpty() ) {
        return false;
      }
      String key = id.name() + "\n" + id.roles().hashCode() + "\n" + catalog + "\n" + cube;
      long now = System.currentTimeMillis();
      long[] hit = readable.get( key );
      if ( hit != null && now - hit[0] < KEEP_MS ) {
        return hit[1] == 1;
      }
      boolean ok;
      try {
        BuilderResource.PLUGIN_CUBES.describe( catalog, cube );
        ok = true;
      } catch ( PluginQueries.Failure e ) {
        ok = false;
      }
      if ( readable.size() > 10_000 ) {
        readable.clear();
      }
      readable.put( key, new long[] { now, ok ? 1 : 0 } );
      return ok;
    }

    @Override
    public void check( String catalog, String cube, String formula, int seconds ) throws CheckFailed, TimeoutException {
      String mdx = "WITH MEMBER [Measures].[Metric check] AS " + formula + "\nSELECT {[Measures].[Metric check]} ON 0 FROM [" + cube.replace( "]", "]]" ) + "]";
      IPentahoSession session = PentahoSessionHolder.getSession();
      SecurityContext security = SecurityContextHolder.getContext();
      Future<String> f = CHECKS.submit( () -> {
        PentahoSessionHolder.setSession( session );
        SecurityContextHolder.setContext( security );
        try {
          BuilderResource.PLUGIN_CUBES.run( catalog, mdx );
          return null;
        } catch ( PluginQueries.Failure e ) {
          return e.getMessage() == null || e.getMessage().isBlank() ? "the cube refused it" : e.getMessage();
        } finally {
          PentahoSessionHolder.removeSession();
          SecurityContextHolder.clearContext();
        }
      } );
      String failed;
      try {
        failed = f.get( seconds, TimeUnit.SECONDS );
      } catch ( TimeoutException e ) {
        f.cancel( true );
        throw e;
      } catch ( InterruptedException e ) {
        Thread.currentThread().interrupt();
        throw new TimeoutException();
      } catch ( Exception e ) {
        throw new CheckFailed( "the check couldn't run" );
      }
      if ( failed != null ) {
        throw new CheckFailed( failed.length() > 300 ? failed.substring( 0, 300 ) : failed );
      }
    }
  }

  /** Report models, through the reporting plugin in the caller's session (CWBA-804). */
  static final class PluginModels implements Models {
    private static final long KEEP_MS = 60_000;
    private static final ExecutorService CHECKS = Executors.newFixedThreadPool( 2, r -> {
      Thread t = new Thread( r, "studio-dashboards-model-metric-check" );
      t.setDaemon( true );
      return t;
    } );
    /** Whether a user could read a model, for a minute: user, roles, domain, model to (time, answer). */
    private final Map<String, long[]> readable = new ConcurrentHashMap<>();

    @Override
    public boolean readable( String domain, String model ) {
      Identity id = sessionIdentity();
      if ( id == null || domain == null || model == null || domain.isEmpty() || model.isEmpty() ) {
        return false;
      }
      String key = id.name() + "\n" + id.roles().hashCode() + "\n" + domain + "\n" + model;
      long now = System.currentTimeMillis();
      long[] hit = readable.get( key );
      if ( hit != null && now - hit[0] < KEEP_MS ) {
        return hit[1] == 1;
      }
      boolean ok;
      try {
        BuilderResource.PLUGIN.describe( domain, model );
        ok = true;
      } catch ( PluginQueries.Failure e ) {
        ok = false;
      }
      if ( readable.size() > 10_000 ) {
        readable.clear();
      }
      readable.put( key, new long[] { now, ok ? 1 : 0 } );
      return ok;
    }

    @Override
    public Map<String, JsonNode> columns( String domain, String model ) throws PluginQueries.Failure {
      return InlineTables.columns( BuilderResource.PLUGIN.describe( domain, model ) );
    }

    @Override
    public String formulaProblem( String formula, List<String> inputs ) throws PluginQueries.Failure {
      ObjectNode req = Json.MAPPER.createObjectNode();
      ObjectNode c = req.putObject( "check" ).put( "formula", formula );
      inputs.forEach( c.putArray( "inputs" )::add );
      JsonNode out = Json.parse( PluginQueries.run( "xtable.formula", req.toString() ) );
      return out.path( "ok" ).asBoolean( false ) ? null : Json.text( out, "message", "it isn't a valid formula" );
    }

    @Override
    public void check( String domain, String model, JsonNode inputs, String formula, int seconds ) throws CheckFailed, TimeoutException {
      ObjectNode body = Json.MAPPER.createObjectNode().put( "domain", domain ).put( "model", model ).put( "distinct", false ).put( "limit", 5 );
      ArrayNode cols = body.putArray( "columns" );
      List<String> names = new java.util.ArrayList<>();
      for ( JsonNode i : inputs ) {
        cols.addObject().put( "column", Json.text( i, "column", "" ) ).put( "aggregation", Json.text( i, "agg", "" ) );
        names.add( Json.text( i, "name", "" ) );
      }
      body.putArray( "filters" );
      body.putArray( "sorts" );
      IPentahoSession session = PentahoSessionHolder.getSession();
      SecurityContext security = SecurityContextHolder.getContext();
      Future<String> f = CHECKS.submit( () -> {
        PentahoSessionHolder.setSession( session );
        SecurityContextHolder.setContext( security );
        try {
          JsonNode res = BuilderResource.PLUGIN.run( body );
          List<List<Object>> rows = new java.util.ArrayList<>();
          for ( JsonNode r : res.path( "rows" ) ) {
            List<Object> row = new java.util.ArrayList<>();
            r.forEach( v -> row.add( v.isNumber() ? (Object) v.asDouble() : null ) );
            rows.add( row );
          }
          InlineModelCharts.PLUGIN_FORMULAS.evaluate( formula, names, rows );
          return null;
        } catch ( PluginQueries.Failure e ) {
          return e.getMessage() == null || e.getMessage().isBlank() ? "the model refused it" : e.getMessage();
        } finally {
          PentahoSessionHolder.removeSession();
          SecurityContextHolder.clearContext();
        }
      } );
      String failed;
      try {
        failed = f.get( seconds, TimeUnit.SECONDS );
      } catch ( TimeoutException e ) {
        f.cancel( true );
        throw e;
      } catch ( InterruptedException e ) {
        Thread.currentThread().interrupt();
        throw new TimeoutException();
      } catch ( Exception e ) {
        throw new CheckFailed( "the check couldn't run" );
      }
      if ( failed != null ) {
        throw new CheckFailed( failed.length() > 300 ? failed.substring( 0, 300 ) : failed );
      }
    }
  }
}
