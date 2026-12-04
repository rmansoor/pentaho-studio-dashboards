package org.pentaho.studio.dashboards;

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
 * save its API key, kept in an administrator-only file under /etc.</li>
 * <li>{@code POST widget}: {@code {request, catalog, previous?, error?}} to a widget description. The catalog is the
 * source's metadata only (names, captions, types, date formats; no data). Every request and answer is logged.</li>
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

  public WidgetAssistantResource() {
    this( SETTINGS, LoadTimeQueries::isAdmin, WidgetAssistantResource::model, WidgetAssistantResource::sessionUser );
  }

  WidgetAssistantResource( LoadTimeQueries.Store store, BooleanSupplier admin, Function<WidgetAssistant.Settings, WidgetAssistant.Model> models, Supplier<String> user ) {
    this.store = store;
    this.admin = admin;
    this.models = models;
    this.user = user;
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
    try {
      WidgetAssistant.Settings next = settings().with( Json.parse( body ) );
      store.write( next.toJson() );
      LOG.info( "Widget assistant: " + user.get() + " turned it " + ( next.enabled ? "on" : "off" ) + " (" + next.provider + " model " + next.model + ")" );
      return new LoadTimeQueryResource.Reply( 200, next.view( true ) );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't save the settings: " + e.getMessage() );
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
    JsonNode catalog = in.path( "catalog" );
    String who = user.get();
    try {
      JsonNode answer = WidgetAssistant.build( models.apply( s ), request, catalog, in.path( "previous" ).isMissingNode() ? null : in.path( "previous" ),
        Json.text( in, "error", null ) );
      LOG.info( "Widget assistant: " + who + " on " + WidgetAssistant.source( catalog ) + " asked \"" + request.trim() + "\" -> " + answer );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "answer", answer ) );
    } catch ( WidgetAssistant.Unusable e ) {
      LOG.info( "Widget assistant: " + who + " on " + WidgetAssistant.source( catalog ) + " asked \"" + request.trim() + "\" -> " + e.getMessage() );
      return LoadTimeQueryResource.Reply.error( 422, e.getMessage() );
    } catch ( Exception e ) {
      LOG.warn( "Widget assistant: " + who + " on " + WidgetAssistant.source( catalog ) + " asked \"" + request.trim() + "\" and it failed", e );
      return LoadTimeQueryResource.Reply.error( 502, "The assistant couldn't answer just now" + ( isAdmin ? ": " + e.getMessage() : ". Try again in a moment." ) );
    }
  }

  /**
   * Narrative insights (CWBA-153): {@code {measure, unit, facts, template}} to {@code {text, worded}}. The facts were
   * computed in the browser from data the user can see; the model only words them, and a caption with a number the
   * facts don't have comes back as the template ({@code worded: false}). Logged like widget requests.
   */
  @POST
  @Path( "/insight" )
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response insight( String body ) {
    return insight( body, admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply insight( String body, boolean isAdmin ) {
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
    String measure = Json.text( in, "measure", "" );
    String unit = Json.text( in, "unit", null );
    String template = Json.text( in, "template", "" );
    JsonNode facts = in.path( "facts" );
    if ( !facts.isArray() || facts.isEmpty() || facts.toString().length() > 8000 ) {
      return LoadTimeQueryResource.Reply.error( 400, "No facts to word" );
    }
    try {
      String text = WidgetAssistant.insight( models.apply( s ), measure, unit, facts, template );
      LOG.info( "Widget assistant: insight for " + user.get() + " on " + measure + " -> " + ( text == null ? "(rejected, template used)" : text ) );
      return new LoadTimeQueryResource.Reply( 200, Map.of( "text", text == null ? template : text, "worded", text != null ) );
    } catch ( Exception e ) {
      LOG.warn( "Widget assistant: insight for " + user.get() + " on " + measure + " failed", e );
      return LoadTimeQueryResource.Reply.error( 502, "The assistant couldn't answer just now" + ( isAdmin ? ": " + e.getMessage() : "." ) );
    }
  }
}
