package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The dashboard builder's settings (CWBA-299): whether "Chart or table from data…" lists only certified datasets.
 * Kept in an administrator-only file under /etc; a file someone else could have written counts as the defaults.
 * <ul>
 *   <li>GET /pentaho/plugin/studio-dashboards/api/builder/settings: {@code {onlyCertified, admin}}</li>
 *   <li>PUT /pentaho/plugin/studio-dashboards/api/builder/settings: administrators only, {@code {onlyCertified}}</li>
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

  public BuilderResource() {
    this( SETTINGS, LoadTimeQueries::isAdmin, BuilderResource::sessionUser );
  }

  BuilderResource( LoadTimeQueries.Store store, BooleanSupplier admin, Supplier<String> user ) {
    this.store = store;
    this.admin = admin;
    this.user = user;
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
}
