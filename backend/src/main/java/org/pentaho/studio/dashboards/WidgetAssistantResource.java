package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import org.pentaho.studio.util.Json;

import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The natural-language widget builder's endpoints (CWBA-151).
 * <ul>
 * <li>{@code GET status}: whether the assistant is on (administrators also see the model and whether a key is saved).</li>
 * <li>{@code PUT settings}: administrators turn it on or off, choose the service (Anthropic or OpenAI) and model and
 * save its API key, kept in an administrator's settings file on the server's file system ({@link SettingsFile}). The
 * provider is asked first whether the key works and can use the model (CWBA-207); if not, nothing is saved.</li>
 * <li>{@code POST models}: {@code {provider, apiKey?}} to the models that key, or the saved one, can use
 * (administrators).</li>
 * <li>{@code POST widget}: {@code {request, source, previous?, error?}} to a widget description. {@code source} only
 * names the cube ({@code {kind: "olap", catalog, cube}}) or reporting model ({@code {kind: "meta", domain, model}});
 * the server describes it itself, as the user, through the owning plugin, so the model gets metadata only (names,
 * captions, types, date formats; no data) and only for sources the user can open. Requests are capped in length,
 * sources in size, and each user to {@value #HOURLY_LIMIT} calls an hour. Every request, answer and refusal is
 * logged, on one line.</li>
 * </ul>
 */
@Path( "/studio-dashboards/api/assistant" )
public class WidgetAssistantResource {
  private static final Log LOG = LogFactory.getLog( WidgetAssistantResource.class );
  static final LoadTimeQueries.Store SETTINGS = LoadTimeQueries.adminFile( "widget-assistant.json", "Studio Dashboards widget assistant" );

  private final LoadTimeQueries.Store store;
  private final BooleanSupplier admin;
  private final Function<WidgetAssistant.Settings, WidgetAssistant.Model> models;
  private final Supplier<String> user;
  private final Describer describer;
  private final Quota quota;
  private final ProviderModels providers;

  /** Calls one user may make in an hour (widget and insight requests together). */
  static final int HOURLY_LIMIT = 30;
  /** One quota for the server: it outlives the per-request resource instances. */
  static final Quota QUOTA = new Quota( HOURLY_LIMIT, System::currentTimeMillis );

  /** A source's metadata, for the user: what the owning plugin's {@code GET cube} or {@code GET model} answers. */
  interface Describer {
    JsonNode describe( String kind, JsonNode source ) throws PluginQueries.Failure;
  }

  public WidgetAssistantResource() {
    this( SETTINGS, LoadTimeQueries::isAdmin, WidgetAssistantResource::model, WidgetAssistantResource::sessionUser, WidgetAssistantResource::describeInPlugin, QUOTA, new ProviderModels() );
  }

  WidgetAssistantResource( LoadTimeQueries.Store store, BooleanSupplier admin, Function<WidgetAssistant.Settings, WidgetAssistant.Model> models, Supplier<String> user,
                           ProviderModels providers ) {
    this( store, admin, models, user, ( k, s ) -> {
      throw new PluginQueries.Failure( 501, "no describer" );
    }, new Quota( HOURLY_LIMIT, System::currentTimeMillis ), providers );
  }

  /** Without a provider to ask: for what never saves a key. */
  WidgetAssistantResource( LoadTimeQueries.Store store, BooleanSupplier admin, Function<WidgetAssistant.Settings, WidgetAssistant.Model> models, Supplier<String> user,
                           Describer describer, Quota quota ) {
    this( store, admin, models, user, describer, quota, null );
  }

  WidgetAssistantResource( LoadTimeQueries.Store store, BooleanSupplier admin, Function<WidgetAssistant.Settings, WidgetAssistant.Model> models, Supplier<String> user,
                           Describer describer, Quota quota, ProviderModels providers ) {
    this.store = store;
    this.admin = admin;
    this.models = models;
    this.user = user;
    this.describer = describer;
    this.quota = quota;
    this.providers = providers;
  }

  /** Through {@code xview.query} or {@code xtable.query}, in this request's session: the plugin's own checks apply. */
  static JsonNode describeInPlugin( String kind, JsonNode source ) throws PluginQueries.Failure {
    ObjectNode req = Json.MAPPER.createObjectNode();
    ObjectNode d = req.putObject( "describe" );
    if ( "olap".equals( kind ) ) {
      d.put( "catalog", Json.text( source, "catalog", "" ) ).put( "cube", Json.text( source, "cube", "" ) );
      return Json.parse( PluginQueries.run( "xview", req.toString() ) );
    }
    d.put( "domain", Json.text( source, "domain", "" ) ).put( "model", Json.text( source, "model", "" ) );
    return Json.parse( PluginQueries.run( "xtable", req.toString() ) );
  }

  /** Calls per user in the last hour; a sliding window kept in memory (a restart forgets it). */
  static final class Quota {
    private final int limit;
    private final java.util.function.LongSupplier clock;
    private final Map<String, java.util.ArrayDeque<Long>> calls = new java.util.concurrent.ConcurrentHashMap<>();

    Quota( int limit, java.util.function.LongSupplier clock ) {
      this.limit = limit;
      this.clock = clock;
    }

    /** Counts a call for the user, or answers false when they've had their calls this hour. */
    boolean take( String who ) {
      long now = clock.getAsLong();
      java.util.ArrayDeque<Long> q = calls.computeIfAbsent( who, k -> new java.util.ArrayDeque<>() );
      synchronized ( q ) {
        while ( !q.isEmpty() && q.peekFirst() <= now - 3_600_000L ) {
          q.pollFirst();
        }
        if ( q.size() >= limit ) {
          return false;
        }
        q.addLast( now );
        return true;
      }
    }
  }

  /** The chosen service's model, with its key. */
  static WidgetAssistant.Model model( WidgetAssistant.Settings s ) {
    return WidgetAssistant.OPENAI.equals( s.provider ) ? new OpenAiWidgetModel( s.openaiKey, s.model ) : new ClaudeWidgetModel( s.anthropicKey, s.model );
  }

  private static String sessionUser() {
    IPentahoSession s = PentahoSessionHolder.getSession();
    return s == null ? "?" : s.getName();
  }

  /** Settings that only an administrator could have written; anything else counts as off. */
  WidgetAssistant.Settings settings() throws Exception {
    return store.trusted() ? WidgetAssistant.Settings.parse( store.read() ) : WidgetAssistant.Settings.parse( null );
  }

  @GET
  @Path( "/status" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response status() {
    return status( admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply status( boolean isAdmin ) {
    try {
      return new LoadTimeQueryResource.Reply( 200, settings().view( isAdmin ) );
    } catch ( Exception e ) {
      LOG.warn( "Widget assistant: couldn't read its settings", e );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "enabled", false ) );
    }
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
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can change the widget assistant" );
    }
    JsonNode update;
    try {
      update = Json.parse( body );
    } catch ( RuntimeException e ) {
      // its message could quote the request, key included
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't save the settings: the request couldn't be read" );
    }
    try {
      WidgetAssistant.Settings saved = settings();
      WidgetAssistant.Settings next = saved.with( update );
      if ( needsCheck( saved, next ) ) {
        providers.check( next.provider, next.key(), next.model );
      }
      store.write( next.toJson() );
      LOG.info( "Widget assistant: " + user.get() + " turned it " + ( next.enabled ? "on" : "off" ) + " (" + next.provider + " model " + next.model + ")" );
      return new LoadTimeQueryResource.Reply( 200, next.view( true ) );
    } catch ( ProviderModels.Failure e ) {
      LOG.info( "Widget assistant: refused settings from " + user.get() + ": the provider's check failed (status " + e.providerStatus + ")" );
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() + " Nothing was saved." );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't save the settings: " + e.getMessage() );
    }
  }

  /**
   * Whether to ask the provider before saving. Not without a key, and not when the save only switches something off: a
   * provider that is down must not keep the assistant, or sending data to it, on.
   */
  static boolean needsCheck( WidgetAssistant.Settings saved, WidgetAssistant.Settings next ) {
    if ( next.key().isEmpty() ) {
      return false;
    }
    boolean same = next.provider.equals( saved.provider ) && next.model.equals( saved.model ) && next.key().equals( saved.key() );
    boolean switchesOff = saved.insightsSendData && !next.insightsSendData || saved.askSendsData && !next.askSendsData;
    return !same || next.enabled && !switchesOff;
  }

  /** The longest key or name the models request may carry. */
  static final int MAX_KEY = 1000;

  @POST
  @Path( "/models" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response models( String body ) {
    return models( body, admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply models( String body, boolean isAdmin ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can change the widget assistant" );
    }
    String provider;
    String key;
    try {
      JsonNode in = Json.parse( body );
      provider = Json.text( in, "provider", "" );
      key = Json.text( in, "apiKey", "" ).trim();
      if ( !WidgetAssistant.OPENAI.equals( provider ) && !WidgetAssistant.ANTHROPIC.equals( provider ) || key.length() > MAX_KEY ) {
        return LoadTimeQueryResource.Reply.error( 400, "Name the service, and a key" );
      }
      if ( key.isEmpty() ) {
        WidgetAssistant.Settings s = settings();
        key = WidgetAssistant.OPENAI.equals( provider ) ? s.openaiKey : s.anthropicKey;
      }
    } catch ( Exception e ) {
      // its message could quote the request, key included
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    if ( key.isEmpty() ) {
      return LoadTimeQueryResource.Reply.error( 422, "Enter a key first" );
    }
    try {
      return new LoadTimeQueryResource.Reply( 200, Map.of( "models", providers.list( provider, key ) ) );
    } catch ( ProviderModels.Failure e ) {
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() );
    }
  }

  @POST
  @Path( "/widget" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response widget( String body ) {
    return widget( body, admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply widget( String body, boolean isAdmin ) {
    WidgetAssistant.Settings s;
    try {
      s = settings();
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 503, "The widget assistant isn't available" );
    }
    if ( !s.ready() ) {
      return LoadTimeQueryResource.Reply.error( 403, "The widget assistant is turned off. An administrator can turn it on." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    String request = Json.text( in, "request", "" );
    JsonNode source = in.path( "source" );
    String kind = Json.text( source, "kind", "" );
    String who = user.get();
    String named = WidgetAssistant.oneLine( "olap".equals( kind ) ? Json.text( source, "catalog", "" ) + " / " + Json.text( source, "cube", "" )
      : Json.text( source, "domain", "" ) + " / " + Json.text( source, "model", "" ) );
    if ( !"olap".equals( kind ) && !"meta".equals( kind ) ) {
      return LoadTimeQueryResource.Reply.error( 400, "Name the cube or reporting model to build from" );
    }
    if ( request.length() > WidgetAssistant.MAX_REQUEST ) {
      LOG.info( "Widget assistant: refused " + who + " on " + named + ": request of " + request.length() + " characters" );
      return LoadTimeQueryResource.Reply.error( 422, "That request is too long (at most " + WidgetAssistant.MAX_REQUEST + " characters)." );
    }
    if ( !quota.take( who ) ) {
      LOG.info( "Widget assistant: refused " + who + " on " + named + ": over " + HOURLY_LIMIT + " calls an hour" );
      return LoadTimeQueryResource.Reply.error( 429, "You've used the assistant " + HOURLY_LIMIT + " times in the last hour. Try again later." );
    }
    JsonNode catalog;
    try {
      JsonNode meta = describer.describe( kind, source );
      catalog = "olap".equals( kind ) ? WidgetAssistant.cubeCatalog( meta ) : WidgetAssistant.modelCatalog( meta );
    } catch ( PluginQueries.Failure e ) {
      LOG.info( "Widget assistant: refused " + who + " on " + named + ": the source couldn't be described (" + e.status + " " + WidgetAssistant.oneLine( e.getMessage() ) + ")" );
      return e.status == 400 || e.status == 403 || e.status == 404
        ? LoadTimeQueryResource.Reply.error( 403, "You can't open that source." )
        : LoadTimeQueryResource.Reply.error( 502, "The source couldn't be read just now" + ( isAdmin ? ": " + e.getMessage() : "." ) );
    }
    String asked = WidgetAssistant.oneLine( request.trim() );
    try {
      JsonNode answer = WidgetAssistant.build( models.apply( s ), request, catalog, in.path( "previous" ).isMissingNode() ? null : in.path( "previous" ),
        Json.text( in, "error", null ) );
      LOG.info( "Widget assistant: " + who + " on " + named + " asked \"" + asked + "\" -> " + WidgetAssistant.oneLine( answer.toString() ) );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "answer", answer ) );
    } catch ( WidgetAssistant.Unusable e ) {
      LOG.info( "Widget assistant: " + who + " on " + named + " asked \"" + asked + "\" -> " + WidgetAssistant.oneLine( e.getMessage() ) );
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Widget assistant: " + who + " on " + named + " asked \"" + asked + "\" and it failed", e );
      return LoadTimeQueryResource.Reply.error( 502, "The assistant couldn't answer just now" + ( isAdmin ? ": " + e.getMessage() : ". Try again in a moment." ) );
    }
  }

  /** Model calls one user may make in an hour asking dashboards questions (each step is a call). */
  static final int ASK_HOURLY_LIMIT = 60;
  static final Quota ASK_QUOTA = new Quota( ASK_HOURLY_LIMIT, System::currentTimeMillis );
  /** A question's request, steps and results included. */
  static final int MAX_ASK_BODY = 200_000;

  /**
   * Ask this dashboard (CWBA-157): {@code {question, source, context, steps}} to the next step, either
   * {@code {action: "query", queries}} for the browser to run as the user, or {@code {action: "answer", text, figures}}.
   * Off unless an administrator turned on "Let viewers ask dashboards" (it sends query results, not only names). The
   * cube is described here, as the user; queries name only its fields, and an answer's figures must be values the
   * queries returned. Every step is logged and counts toward the user's hourly asks.
   */
  @POST
  @Path( "/ask" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response ask( String body ) {
    return ask( body, admin.getAsBoolean(), ASK_QUOTA ).response();
  }

  LoadTimeQueryResource.Reply ask( String body, boolean isAdmin, Quota askQuota ) {
    WidgetAssistant.Settings s;
    try {
      s = settings();
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 503, "The assistant isn't available" );
    }
    if ( !s.ready() || !s.askSendsData ) {
      return LoadTimeQueryResource.Reply.error( 403, "Asking dashboards is turned off. An administrator can turn it on." );
    }
    if ( body == null || body.length() > MAX_ASK_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "That question carries too much data." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    String question = Json.text( in, "question", "" );
    JsonNode source = in.path( "source" );
    JsonNode steps = in.path( "steps" );
    String who = user.get();
    if ( !"olap".equals( Json.text( source, "kind", "" ) ) ) {
      return LoadTimeQueryResource.Reply.error( 400, "Questions work on a dashboard's cube" );
    }
    String named = WidgetAssistant.oneLine( Json.text( source, "catalog", "" ) + " / " + Json.text( source, "cube", "" ) );
    if ( question.length() > WidgetAssistant.MAX_REQUEST ) {
      return LoadTimeQueryResource.Reply.error( 422, "That question is too long (at most " + WidgetAssistant.MAX_REQUEST + " characters)." );
    }
    String big = DashboardQuestions.tooBig( steps );
    if ( big != null ) {
      LOG.info( "Ask dashboard: refused " + who + " on " + named + ": " + big );
      return LoadTimeQueryResource.Reply.error( 413, "That question went beyond the limits (" + big + ")." );
    }
    if ( !askQuota.take( who ) ) {
      LOG.info( "Ask dashboard: refused " + who + " on " + named + ": over " + ASK_HOURLY_LIMIT + " steps an hour" );
      return LoadTimeQueryResource.Reply.error( 429, "You've asked " + ASK_HOURLY_LIMIT + " times in the last hour. Try again later." );
    }
    JsonNode catalog;
    try {
      catalog = DashboardQuestions.catalog( describer.describe( "olap", source ) );
    } catch ( PluginQueries.Failure e ) {
      LOG.info( "Ask dashboard: refused " + who + " on " + named + ": the source couldn't be described (" + e.status + ")" );
      return e.status == 400 || e.status == 403 || e.status == 404
        ? LoadTimeQueryResource.Reply.error( 403, "You can't open that source." )
        : LoadTimeQueryResource.Reply.error( 502, "The source couldn't be read just now" + ( isAdmin ? ": " + e.getMessage() : "." ) );
    }
    // logged as metadata only: the question, the answer and the figures are the viewer's data and stay out of the log
    String asked = "a " + question.trim().length() + "-character question";
    int step = steps.size() + 1;
    try {
      JsonNode next = DashboardQuestions.next( models.apply( s ), question, catalog, in.path( "context" ), steps );
      LOG.info( "Ask dashboard: " + who + " on " + named + " asked " + asked + ", step " + step + " -> " + DashboardQuestions.summary( next ) );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "step", next ) );
    } catch ( WidgetAssistant.Unusable e ) {
      LOG.info( "Ask dashboard: " + who + " on " + named + " asked " + asked + ", step " + step + " -> refused an unusable step" );
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() );
    } catch ( Exception e ) {
      // the class and the service's status at WARN; the trace (whose messages can quote the service) only at DEBUG
      LOG.warn( "Ask dashboard: " + who + " on " + named + " asked " + asked + ", step " + step + " and it failed (" + failure( e ) + ")" );
      LOG.debug( "Ask dashboard: step " + step + " failed", e );
      return LoadTimeQueryResource.Reply.error( 502, "The assistant couldn't answer just now" + ( isAdmin ? ": " + e.getMessage() : ". Try again in a moment." ) );
    }
  }

  /** A failure as the WARN line shows it: its class, and the service's HTTP status when it gave one. */
  static String failure( Exception e ) {
    Integer status = null;
    if ( e instanceof com.anthropic.errors.AnthropicServiceException ) {
      status = ( (com.anthropic.errors.AnthropicServiceException) e ).statusCode();
    } else if ( e.getMessage() != null ) {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile( "answered (\\d{3})" ).matcher( e.getMessage() );
      status = m.find() ? Integer.valueOf( m.group( 1 ) ) : null;
    }
    return e.getClass().getSimpleName() + ( status != null ? ", status " + status : "" );
  }

  /**
   * Narrative insights (CWBA-153): {@code {measure, unit, facts}} to {@code {text, worded}}. Off unless an administrator
   * also turned on "word insights" (it sends aggregated values, not only names). The facts are checked to be facts
   * (known kinds and fields, numbers that look like numbers, short labels, at most {@value Insights#MAX_FACTS}) and the
   * template is rebuilt from them here, so no free text from the client reaches the model. A caption with a number
   * the facts don't have comes back as the template ({@code worded: false}). Counts toward the user's hourly calls.
   */
  @POST
  @Path( "/insight" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response insight( String body ) {
    return insight( body, admin.getAsBoolean() ).response();
  }

  static final java.util.Set<String> UNITS = java.util.Set.of( "day", "week", "month", "quarter", "year" );

  LoadTimeQueryResource.Reply insight( String body, boolean isAdmin ) {
    WidgetAssistant.Settings s;
    try {
      s = settings();
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 503, "The widget assistant isn't available" );
    }
    if ( !s.ready() || !s.insightsSendData ) {
      return LoadTimeQueryResource.Reply.error( 403, "Worded insights are turned off. An administrator can turn them on." );
    }
    String who = user.get();
    String measure;
    String unit;
    java.util.List<Map<String, Object>> facts;
    try {
      JsonNode in = Json.parse( body );
      measure = Json.text( in, "measure", "" );
      unit = Json.text( in, "unit", null );
      if ( measure.length() > 100 || measure.chars().anyMatch( c -> c < 0x20 ) || ( unit != null && !UNITS.contains( unit ) ) ) {
        throw new IllegalArgumentException( "Bad measure or unit" );
      }
      facts = Insights.parseFacts( in.path( "facts" ) );
    } catch ( RuntimeException e ) {
      LOG.info( "Widget assistant: refused an insight for " + who + ": " + WidgetAssistant.oneLine( e.getMessage() ) );
      return LoadTimeQueryResource.Reply.error( 400, "Those aren't facts the assistant can word." );
    }
    String template = Insights.phrase( facts, measure, unit );
    if ( !quota.take( who ) ) {
      LOG.info( "Widget assistant: refused an insight for " + who + ": over " + HOURLY_LIMIT + " calls an hour" );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "text", template, "worded", false ) );
    }
    try {
      String text = WidgetAssistant.insight( models.apply( s ), measure, unit, Json.MAPPER.valueToTree( facts ), template );
      LOG.info( "Widget assistant: insight for " + who + " on " + WidgetAssistant.oneLine( measure ) + " -> "
        + ( text == null ? "(rejected, template used)" : WidgetAssistant.oneLine( text ) ) );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "text", text == null ? template : text, "worded", text != null ) );
    } catch ( Exception e ) {
      LOG.warn( "Widget assistant: insight for " + who + " on " + WidgetAssistant.oneLine( measure ) + " failed", e );
      return LoadTimeQueryResource.Reply.error( 502, "The assistant couldn't answer just now" + ( isAdmin ? ": " + e.getMessage() : "." ) );
    }
  }
}
