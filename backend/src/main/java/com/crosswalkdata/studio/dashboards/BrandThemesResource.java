/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
 * Brand themes (CWBA-166), see {@link BrandThemes}.
 * <ul>
 *   <li>GET /pentaho/plugin/studio-dashboards/api/themes: {@code {themes, admin}}, for everyone who opens a dashboard</li>
 *   <li>PUT /pentaho/plugin/studio-dashboards/api/themes: administrators only, {@code {themes}}: the whole list</li>
 * </ul>
 */
@Path( "/studio-dashboards/api/themes" )
public class BrandThemesResource {
  private static final Log LOG = LogFactory.getLog( BrandThemesResource.class );
  /** A list of 20 themes with logos fits well inside this. */
  static final int MAX_BODY = 4 * 1024 * 1024;

  private final LoadTimeQueries.Store store;
  private final BooleanSupplier admin;
  private final Supplier<String> user;

  public BrandThemesResource() {
    this( BrandThemes.SETTINGS, LoadTimeQueries::isAdmin, BrandThemesResource::sessionUser );
  }

  BrandThemesResource( LoadTimeQueries.Store store, BooleanSupplier admin, Supplier<String> user ) {
    this.store = store;
    this.admin = admin;
    this.user = user;
  }

  private static String sessionUser() {
    IPentahoSession s = PentahoSessionHolder.getSession();
    return s == null ? "?" : s.getName();
  }

  @GET
  @Produces( MediaType.APPLICATION_JSON )
  public Response list() {
    return list( admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply list( boolean isAdmin ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "themes", BrandThemes.read( store ) );
    m.put( "admin", isAdmin );
    return new LoadTimeQueryResource.Reply( 200, m );
  }

  @PUT
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response save( String body ) {
    return save( body, admin.getAsBoolean() ).response();
  }

  LoadTimeQueryResource.Reply save( String body, boolean isAdmin ) {
    if ( !isAdmin ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can change the brand themes" );
    }
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "The themes are too large to save" );
    }
    ArrayNode themes;
    try {
      JsonNode in = Json.parse( body );
      themes = BrandThemes.clean( in.path( "themes" ) );
    } catch ( Json.BadRequest e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    try {
      store.write( Json.MAPPER.createObjectNode().set( "themes", themes ).toString() );
    } catch ( Exception e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't save the themes: " + e.getMessage() );
    }
    LOG.info( "Brand themes: " + user.get() + " saved " + BrandThemes.ids( themes ) );
    return list( true );
  }
}
