/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * CWBA-715: a dashboard shown in another site, with a short-lived signed token instead of the user's session.
 *
 * <ol>
 * <li>The host site opens {@code embed/authorize?path&origin&nonce} in a popup. The user, signed in, sees which
 * dashboard and which site, and clicks Allow. The popup posts a launch token (one use, {@link EmbedTokens#LAUNCH_MS})
 * with the nonce to its opener, only if the opener is that site ({@code postMessage}'s exact target origin).</li>
 * <li>The host site frames {@code embed/view} and posts the launch token into it. The view takes it only from its
 * parent frame and exchanges it at {@code embed/session} for a view token, which it renews at {@code embed/refresh}
 * and uses at {@code embed/dashboard} to get the dashboard as the server renders it for that user.</li>
 * </ol>
 *
 * <p>Only {@code authorize}, {@code status}, {@code revoke} and {@code keys/rotate} need a sign-in. The other six addresses answer
 * without a session (the platform's embed chain); each checks the token on every request and runs as its user, so a
 * token never shows more than that user may see. Every check, every time: the feature is on, the host site is still
 * listed, the token is signed by a key in force, of the right type, not expired and not past the absolute cap, the
 * user didn't revoke it and is still enabled, the dashboard is the same file and the user can still read it.</p>
 *
 * <p>The {@code X-Helix-Embed-Parent} header (the origin of the frame's parent, as the browser gave it to the view's
 * script) must be the token's site. It's a consistency check, not a security boundary: whoever holds a token can set
 * it. The protections are the exact target origin of the popup's message, the short single-use launch token, the
 * site bound into the signed token, and frame-ancestors.</p>
 */
@Path( "/studio-dashboards/api/embed" )
public class EmbedResource {
  static final Log AUDIT = LogFactory.getLog( "helix.audit.studio-dashboards.embed" );
  private static final Log LOG = LogFactory.getLog( EmbedResource.class );

  static final String MINUTES_SETTING = "embed-token-minutes";
  static final String MAX_HOURS_SETTING = "embed-token-max-hours";
  static final int MAX_MINUTES = 60;
  static final int DEFAULT_MAX_HOURS = 8;
  static final int MAX_HOURS = 24;
  static final String TOKEN_HEADER = "X-Helix-Embed";
  static final String PARENT_HEADER = "X-Helix-Embed-Parent";
  static final String REFUSED = "This embedded dashboard has expired or isn't allowed here. Open it again from the site.";
  private static final Pattern NONCE = Pattern.compile( "[A-Za-z0-9_-]{16,128}" );

  /** What the resource needs from the server; replaceable in tests. */
  /** CWBA-836: how checking the signed-in user's password again went. */
  enum Reauth { OK, WRONG, NO_PASSWORD }

  interface Platform {
    /** The signed-in user, or null. */
    String user();

    boolean admin();

    /** View token lifetime in minutes; 0 when embedding in other sites is off. */
    int minutes();

    int maxHours();

    /** The sites an administrator lets embed dashboards (embed-host-origins). */
    List<String> origins();

    /** This server's own origin, from its fully qualified URL; null when unknown. */
    String serverOrigin();

    /** The .xboard at this path as the signed-in user reads it: {id, title}, or null. */
    String[] file( String path );

    /** Whether the user can still read this dashboard and it's still the same file. */
    boolean canRead( String user, String path, String fileId );

    /** Whether the user exists and is enabled. */
    boolean enabled( String user );

    /** The dashboard as the server renders it for the user, with its default parameters. */
    byte[] render( String user, String path, String fileId ) throws Exception;

    /** One of the view's files (app.js, app.css), or null. */
    String asset( String name );

    /** Where the dashboard with this repository file id is now, as the signed-in user reads it; null when gone. */
    default String pathOf( String fileId ) {
      return null;
    }

    /** CWBA-819: where the dashboard with this file id is now, as {@code user} reads it; null when gone or not shared. */
    default String pathAs( String user, String fileId ) {
      return null;
    }

    /** CWBA-819: whether the user holds the Service Identity role (and so can't sign in interactively). */
    default boolean serviceIdentity( String user ) {
      return false;
    }

    /** CWBA-819: whether the user holds Administer Security, Publish or the administrator role. Unknown counts as yes. */
    default boolean privileged( String user ) {
      return true;
    }

    /**
     * CWBA-820: runs work on the token's dashboard as its user: the dashboard read as that user, still at the token's
     * path with the token's file id, with its saved version and who is asking (user, roles, locale) for cache keys.
     */
    default <T> T live( String user, String path, String fileId, Live<T> work ) throws Exception {
      throw new SecurityException( "no interactive view on this server" );
    }

    /**
     * CWBA-836: checks the signed-in user's password again. {@link Reauth#NO_PASSWORD} for a single sign-on session,
     * which has no password here. The password is used once and never kept or logged.
     */
    default Reauth reauthenticate( String user, char[] password ) {
      return Reauth.NO_PASSWORD;
    }

    /** CWBA-836: when the dashboard with this file id was last changed, as {@code user} reads it; 0 when unknown. */
    default long lastModified( String user, String fileId ) {
      return 0;
    }

    /** CWBA-836 step 4b: whether the signed-in user signed in through an identity provider (no password here). */
    default boolean singleSignOn() {
      return false;
    }

    /**
     * CWBA-836 step 4b: when the signed-in user last signed in at their identity provider (epoch ms), from the verified
     * ID token's auth_time that helix-sso records; 0 when unknown, missing or not a number: then it isn't fresh.
     */
    default long signedInAt() {
      return 0;
    }

    /** CWBA-836 step 4b: the address of a fresh sign-in at the user's identity provider, coming back to {@code page}. */
    default String freshSignInUrl( String page ) {
      return null;
    }

    /** CWBA-836 step 4b: the user's mail address, when one is known; null otherwise. */
    default String email( String user ) {
      return null;
    }

    /** CWBA-836 step 4b: sends mail, or null when the server's mail settings don't work. */
    default EmbedMail.Mailer mailer() {
      return null;
    }

    /** CWBA-836 step 4b: a full link to a dashboard's page; null when this server's address is unknown. */
    default String dashboardLink( String path ) {
      return null;
    }
  }

  /** Work on one dashboard for the interactive view. */
  @FunctionalInterface
  interface Live<T> {
    T run( EmbedLive live, String version, String scope ) throws Exception;
  }

  /** A reply: status, content type, body (String or byte[]) and headers. */
  static final class Reply {
    final int status;
    final String type;
    final Object body;
    final Map<String, String> headers = new LinkedHashMap<>();

    Reply( int status, String type, Object body ) {
      this.status = status;
      this.type = type;
      this.body = body;
      headers.put( "Cache-Control", "no-store" );
      headers.put( "Referrer-Policy", "no-referrer" );
      headers.put( "X-Content-Type-Options", "nosniff" );
    }

    Reply header( String name, String value ) {
      headers.put( name, value );
      return this;
    }

    static Reply json( int status, Object value ) {
      return new Reply( status, MediaType.APPLICATION_JSON, Json.MAPPER.valueToTree( value ).toString() );
    }

    static Reply error( int status, String message ) {
      return json( status, Map.of( "error", message ) );
    }

    String text() {
      return body instanceof byte[] ? new String( (byte[]) body, StandardCharsets.UTF_8 ) : String.valueOf( body );
    }

    Response build() {
      Response.ResponseBuilder b = Response.status( status ).type( type ).entity( body );
      headers.forEach( b::header );
      return b.build();
    }
  }

  private static volatile EmbedState sharedState;
  private static volatile EmbedKeys sharedKeys;

  private final Platform p;
  private final EmbedState state;
  private final EmbedKeys keys;
  private final LongSupplier clock;
  private final EmbedDashboards sites;
  private final EmbedGrants grants;
  final EmbedAccess access;
  private final EmbedGrantReplies grantReplies;
  private final EmbedPersonReplies personReplies;

  public EmbedResource() {
    this( new ServerPlatform(), shared(), sharedKeys(), System::currentTimeMillis, EmbedDashboards.shared(), EmbedGrants.shared() );
  }

  EmbedResource( Platform p, EmbedState state, EmbedKeys keys, LongSupplier clock ) {
    this( p, state, keys, clock, null );
  }

  /** @param sites the sites per dashboard (CWBA-821); null: none, every dashboard allows the server's list */
  EmbedResource( Platform p, EmbedState state, EmbedKeys keys, LongSupplier clock, EmbedDashboards sites ) {
    this( p, state, keys, clock, sites, null );
  }

  /** @param grants the embed grants and their API keys (CWBA-819); null: none */
  EmbedResource( Platform p, EmbedState state, EmbedKeys keys, LongSupplier clock, EmbedDashboards sites, EmbedGrants grants ) {
    this.p = p;
    this.state = state;
    this.keys = keys;
    this.clock = clock;
    this.sites = sites;
    this.grants = grants;
    this.access = new EmbedAccess( p, state, keys, clock, sites, grants );
    // the server sends mail in the background; tests see each mail as it is sent
    EmbedMail mail = new EmbedMail( p, p instanceof ServerPlatform ? EmbedMail.BACKGROUND : Runnable::run );
    this.grantReplies = new EmbedGrantReplies( p, state, keys, clock, grants, access, mail );
    this.personReplies = new EmbedPersonReplies( p, state, clock, grants, access, EmbedPersonReplies.Tries.SHARED, mail );
  }

  private EmbedDashboards.Settings settings() {
    return sites == null ? EmbedDashboards.Settings.NONE : sites.read();
  }

  /** The sites that may show this dashboard now: the server's list, narrowed by the dashboard's own (CWBA-821). */
  List<String> allowedFor( String fileId ) {
    return access.allowedFor( fileId );
  }

  private static EmbedState shared() {
    if ( sharedState == null ) {
      synchronized ( EmbedResource.class ) {
        if ( sharedState == null ) {
          sharedState = new EmbedState( System::currentTimeMillis, EmbedState.Limits.DEFAULTS,
            () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( SettingsFile.DIR + "/" + EmbedState.REVOCATIONS ) ) );
        }
      }
    }
    return sharedState;
  }

  private static EmbedKeys sharedKeys() {
    if ( sharedKeys == null ) {
      synchronized ( EmbedResource.class ) {
        if ( sharedKeys == null ) {
          sharedKeys = new EmbedKeys();
        }
      }
    }
    return sharedKeys;
  }

  // ======== JAX-RS

  @GET
  @Path( "/authorize" )
  public Response authorize( @QueryParam( "path" ) String path, @QueryParam( "origin" ) String origin, @QueryParam( "nonce" ) String nonce ) {
    return authorizeReply( path, origin, nonce ).build();
  }

  @POST
  @Path( "/authorize" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response consent( String body ) {
    return consentReply( body ).build();
  }

  @GET
  @Path( "/view" )
  public Response view() {
    return viewReply().build();
  }

  @GET
  @Path( "/app.js" )
  public Response script() {
    return assetReply( "app.js", "text/javascript; charset=utf-8" ).build();
  }

  @GET
  @Path( "/app.css" )
  public Response style() {
    return assetReply( "app.css", "text/css; charset=utf-8" ).build();
  }

  @POST
  @Path( "/session" )
  public Response session( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                           @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site ) {
    return sessionReply( token, parent, origin, site ).build();
  }

  @POST
  @Path( "/refresh" )
  public Response refresh( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                           @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site ) {
    return refreshReply( token, parent, origin, site ).build();
  }

  @POST
  @Path( "/dashboard" )
  public Response dashboard( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                             @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site, String body ) {
    return dashboardReply( token, parent, origin, site, body ).build();
  }

  @POST
  @Path( "/layout" )
  public Response layout( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                          @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site ) {
    return layoutReply( token, parent, origin, site ).build();
  }

  @POST
  @Path( "/values" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response values( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                          @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site, String body ) {
    return valuesReply( token, parent, origin, site, body ).build();
  }

  @POST
  @Path( "/widget" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response widget( @HeaderParam( TOKEN_HEADER ) String token, @HeaderParam( PARENT_HEADER ) String parent,
                          @HeaderParam( "Origin" ) String origin, @HeaderParam( "Sec-Fetch-Site" ) String site, String body ) {
    return widgetReply( token, parent, origin, site, body ).build();
  }

  @GET
  @Path( "/status" )
  public Response status( @QueryParam( "path" ) String path ) {
    return statusReply( path ).build();
  }

  @GET
  @Path( "/dashboards" )
  public Response dashboardSites() {
    return dashboardSitesReply().build();
  }

  @PUT
  @Path( "/dashboards" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response saveDashboardSites( String body ) {
    return saveDashboardSitesReply( body ).build();
  }

  @POST
  @Path( "/revoke" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response revoke( String body ) {
    return revokeReply( body ).build();
  }

  @POST
  @Path( "/keys/rotate" )
  public Response rotate() {
    return rotateReply().build();
  }

  /**
   * CWBA-819: a host site's server asks for a launch token with an embed grant's API key, in the Authorization header
   * ({@code Bearer hxe_…}). Server to server only: refused with an Origin header (a browser), over plain http, or with
   * anything in the address.
   */
  @POST
  @Path( "/issue" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response issue( @HeaderParam( "Authorization" ) String authorization, @HeaderParam( "Origin" ) String origin,
                         @Context HttpServletRequest request, String body ) {
    String ip = request == null ? null : request.getRemoteAddr();
    boolean secure = request != null && ( request.isSecure() || "https".equalsIgnoreCase( request.getHeader( "X-Forwarded-Proto" ) ) );
    String query = request == null ? null : request.getQueryString();
    return grantReplies.issueReply( authorization, origin, query != null && !query.isEmpty(), secure, ip, body ).build();
  }

  @GET
  @Path( "/grants" )
  public Response grantList() {
    return grantReplies.listReply().build();
  }

  @POST
  @Path( "/grants" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response grantCreate( String body ) {
    return grantReplies.saveReply( null, body ).build();
  }

  @PUT
  @Path( "/grants/{gid}" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response grantChange( @PathParam( "gid" ) String gid, String body ) {
    return grantReplies.saveReply( gid, body ).build();
  }

  @DELETE
  @Path( "/grants/{gid}" )
  public Response grantDelete( @PathParam( "gid" ) String gid ) {
    return grantReplies.deleteReply( gid ).build();
  }

  @POST
  @Path( "/grants/{gid}/keys" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response keyCreate( @PathParam( "gid" ) String gid, String body ) {
    return grantReplies.newKeyReply( gid, body ).build();
  }

  @DELETE
  @Path( "/grants/{gid}/keys/{kid}" )
  public Response keyRevoke( @PathParam( "gid" ) String gid, @PathParam( "kid" ) String kid ) {
    return grantReplies.revokeKeyReply( gid, kid ).build();
  }

  // ---- CWBA-836: the person's side of a grant for a named person

  @GET
  @Path( "/mine" )
  public Response mine() {
    return personReplies.mineReply().build();
  }

  @POST
  @Path( "/mine/{gid}/approve" )
  @Consumes( MediaType.APPLICATION_JSON )
  public Response approve( @PathParam( "gid" ) String gid, String body ) {
    return personReplies.approveReply( gid, body ).build();
  }

  @POST
  @Path( "/mine/{gid}/decline" )
  public Response decline( @PathParam( "gid" ) String gid ) {
    return personReplies.declineReply( gid ).build();
  }

  @POST
  @Path( "/mine/{gid}/end" )
  public Response end( @PathParam( "gid" ) String gid ) {
    return personReplies.endReply( gid ).build();
  }

  EmbedPersonReplies personReplies() {
    return personReplies;
  }

  // ======== signed in: consent, revoke, rotate

  Reply authorizeReply( String path, String origin, String nonce ) {
    String user = p.user();
    if ( user == null ) {
      return page( 401, "Sign in first", "<p>Sign in to Pentaho, then open this again from the site.</p>", null );
    }
    if ( p.minutes() <= 0 ) {
      return page( 404, "Embedding is off", "<p>This server doesn't let other sites show its dashboards.</p>", null );
    }
    String site = allowedOrigin( origin );
    if ( site == null ) {
      audit( "refused", user, null, origin, "site not listed" );
      return page( 403, "Site not allowed", "<p>This site may not show dashboards from this server. An administrator can add it to "
        + "<code>embed-host-origins</code>.</p>", null );
    }
    if ( nonce == null || !NONCE.matcher( nonce ).matches() ) {
      return page( 400, "Something is missing", "<p>The site didn't send what this page needs. Open it again from the site.</p>", null );
    }
    String[] file = path != null && path.toLowerCase( Locale.ROOT ).endsWith( ".xboard" ) ? p.file( path ) : null;
    if ( file == null ) {
      return page( 404, "Dashboard not found", "<p>The dashboard doesn't exist or isn't shared with you.</p>", null );
    }
    if ( !allowedFor( file[ 0 ] ).contains( site ) ) {
      audit( "refused", user, null, site, "site not allowed for this dashboard" );
      return page( 403, "Site not allowed", "<p>This site may not show this dashboard. An administrator can allow it under "
        + "Sites per dashboard.</p>", null );
    }
    String consent = state.newConsent( new EmbedState.Consent( user, path, file[ 0 ], site, nonce, clock.getAsLong() + EmbedState.CONSENT_MS ) );
    String scriptNonce = EmbedTokens.newId();
    int hours = p.maxHours();
    String body = "<p>The site <strong>" + html( site ) + "</strong> wants to show the dashboard <strong>" + html( file[ 1 ] )
      + "</strong>.</p><p>It will show what you can see, as you, for up to " + hours + ( hours == 1 ? " hour" : " hours" )
      + ". It can't change anything. You can stop every site that shows your dashboards from Studio Dashboards at any time.</p>"
      + "<p class=\"actions\"><button id=\"allow\" type=\"button\">Allow</button> <button id=\"deny\" type=\"button\">Don't allow</button></p>"
      + "<p id=\"status\" role=\"status\"></p>"
      + "<script type=\"application/json\" id=\"data\">" + jsonForScript( Json.MAPPER.createObjectNode().put( "consent", consent ) ) + "</script>"
      + "<script nonce=\"" + scriptNonce + "\">" + CONSENT_SCRIPT + "</script>";
    return page( 200, "Show this dashboard on another site?", body, scriptNonce );
  }

  Reply consentReply( String body ) {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {consent, allow}" );
    }
    EmbedState.Consent c = state.takeConsent( Json.text( in, "consent", null ), user );
    if ( c == null ) {
      return Reply.error( 400, "This page has expired. Open it again from the site." );
    }
    if ( !in.path( "allow" ).asBoolean( false ) ) {
      audit( "declined", user, null, c.origin, null );
      return Reply.json( 200, Map.of( "denied", true, "nonce", c.nonce, "origin", c.origin ) );
    }
    if ( p.minutes() <= 0 || allowedOrigin( c.origin ) == null || !allowedFor( c.fileId ).contains( c.origin )
      || !p.canRead( user, c.path, c.fileId ) ) {
      audit( "refused", user, null, c.origin, "changed since the consent was shown" );
      return Reply.error( 403, "This can't be allowed any more. Open it again from the site." );
    }
    if ( !state.mint( user ) ) {
      audit( "refused", user, null, c.origin, "too many tokens this hour" );
      return Reply.error( 429, "You've allowed many embeddings this hour. Try again later." );
    }
    EmbedKeys.Ring ring = keys.ring();
    if ( ring == null ) {
      return Reply.error( 503, "Embedding isn't available right now. An administrator can see why in the server log." );
    }
    long now = clock.getAsLong();
    String sid = EmbedTokens.newId();
    if ( !state.live( user, sid, now + EmbedTokens.LAUNCH_MS ) ) {
      audit( "refused", user, null, c.origin, "too many live embeddings" );
      return Reply.error( 429, "Too many sites show your dashboards right now. Stop some, or wait for them to end." );
    }
    EmbedTokens.Claims claims = new EmbedTokens.Claims( ring.current.kid, EmbedTokens.LAUNCH, user, c.path, c.fileId, c.origin, now,
      now + EmbedTokens.LAUNCH_MS, EmbedTokens.newId(), sid, now );
    audit( "issued", user, claims, c.origin, null );
    return Reply.json( 200, Map.of( "token", EmbedTokens.sign( ring.current, claims ), "nonce", c.nonce, "origin", c.origin ) );
  }

  Reply statusReply() {
    return statusReply( null );
  }

  /**
   * For the signed-in user: whether other sites may show dashboards, which, and for how long at most. With the path
   * of a dashboard the user can read, the sites that may show that one (CWBA-821).
   */
  Reply statusReply( String path ) {
    if ( p.user() == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    List<String> server = p.origins();
    List<String> origins = server;
    if ( path != null && !path.isBlank() ) {
      String[] file = p.file( path );
      origins = file == null ? List.of() : allowedFor( file[ 0 ] );
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "enabled", p.minutes() > 0 && !server.isEmpty() );
    out.put( "origins", p.minutes() > 0 ? origins : List.of() );
    out.put( "hours", p.maxHours() );
    out.put( "admin", p.admin() );
    return Reply.json( 200, out );
  }

  // ======== administrators: sites per dashboard (CWBA-821)

  /** The settings as an administrator edits them, with where each dashboard is now. */
  Reply dashboardSitesReply() {
    if ( p.user() == null || !p.admin() ) {
      return Reply.error( 403, "Only administrators can see the sites per dashboard" );
    }
    List<String> server = p.origins();
    EmbedDashboards.Settings s = settings();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "broken", s.broken() );
    out.put( "server", server );
    out.put( "restricted", s.restricted() );
    List<Map<String, Object>> rows = new ArrayList<>();
    s.dashboards().forEach( ( id, e ) -> {
      Map<String, Object> row = new LinkedHashMap<>();
      String now = p.pathOf( id );
      row.put( "fileId", id );
      row.put( "path", now != null ? now : e.path() );
      row.put( "exists", now != null );
      row.put( "origins", e.origins() );
      rows.add( row );
    } );
    out.put( "dashboards", rows );
    return Reply.json( 200, out );
  }

  /**
   * Saves the settings whole: {@code {restricted:[sites], dashboards:[{fileId | path, origins:[sites]}]}}. Every site
   * must be one of the server's; a dashboard named by path must exist. Audit: one line per change, who, which
   * dashboard, the sites added and removed.
   */
  Reply saveDashboardSitesReply( String body ) {
    String user = p.user();
    if ( user == null || !p.admin() ) {
      return Reply.error( 403, "Only administrators can change the sites per dashboard" );
    }
    if ( sites == null ) {
      return Reply.error( 503, "The sites per dashboard can't be saved on this server" );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {restricted:[sites], dashboards:[{fileId or path, origins:[sites]}]}" );
    }
    if ( !in.isObject() || !in.path( "dashboards" ).isArray() && !in.path( "dashboards" ).isMissingNode() ) {
      return Reply.error( 400, "Send {restricted:[sites], dashboards:[{fileId or path, origins:[sites]}]}" );
    }
    com.fasterxml.jackson.databind.node.ObjectNode file = Json.MAPPER.createObjectNode().put( "version", 1 );
    file.set( "restricted", in.path( "restricted" ).isMissingNode() ? Json.MAPPER.createArrayNode() : in.path( "restricted" ) );
    com.fasterxml.jackson.databind.node.ObjectNode dashboards = file.putObject( "dashboards" );
    for ( JsonNode d : in.path( "dashboards" ) ) {
      String id = Json.text( d, "fileId", "" );
      String path = Json.text( d, "path", "" );
      if ( id.isEmpty() ) {
        String[] f = path.toLowerCase( Locale.ROOT ).endsWith( ".xboard" ) ? p.file( path ) : null;
        if ( f == null ) {
          return Reply.error( 400, "There's no dashboard at " + path );
        }
        id = f[ 0 ];
      } else {
        String now = p.pathOf( id );
        path = now != null ? now : path;
      }
      if ( dashboards.has( id ) ) {
        return Reply.error( 400, "The dashboard " + path + " is listed twice" );
      }
      dashboards.putObject( id ).put( "path", path ).set( "origins", d.path( "origins" ) );
    }
    EmbedDashboards.Settings before = settings();
    EmbedDashboards.Settings after;
    try {
      after = sites.write( file, p.origins() );
    } catch ( EmbedDashboards.Invalid e ) {
      return Reply.error( 400, e.getMessage() );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: the embed sites per dashboard couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The sites per dashboard couldn't be saved. An administrator can see why in the server log." );
    }
    auditChanges( user, before, after );
    return dashboardSitesReply();
  }

  private static void auditChanges( String user, EmbedDashboards.Settings before, EmbedDashboards.Settings after ) {
    if ( before.broken() ) {
      AUDIT.info( "embed sites-replaced-broken-file by=" + user );
    }
    auditDiff( user, "restricted", new ArrayList<>( before.restricted() ), new ArrayList<>( after.restricted() ), true );
    java.util.Set<String> ids = new java.util.LinkedHashSet<>( before.dashboards().keySet() );
    ids.addAll( after.dashboards().keySet() );
    for ( String id : ids ) {
      EmbedDashboards.Entry b = before.dashboards().get( id );
      EmbedDashboards.Entry a = after.dashboards().get( id );
      if ( b == null ) {
        AUDIT.info( "embed sites-listed by=" + user + " dashboard=" + id + " added=" + a.origins() + " removed=[]" );
      } else if ( a == null ) {
        AUDIT.info( "embed sites-unlisted by=" + user + " dashboard=" + id + " added=[] removed=" + b.origins() );
      } else {
        auditDiff( user, "dashboard=" + id, b.origins(), a.origins(), false );
      }
    }
  }

  private static void auditDiff( String user, String what, List<String> before, List<String> after, boolean restricted ) {
    List<String> added = new ArrayList<>( after );
    added.removeAll( before );
    List<String> removed = new ArrayList<>( before );
    removed.removeAll( after );
    if ( !added.isEmpty() || !removed.isEmpty() ) {
      AUDIT.info( "embed " + ( restricted ? "sites-restricted" : "sites-changed" ) + " by=" + user + ( restricted ? "" : " " + what )
        + " added=" + added + " removed=" + removed );
    }
  }

  Reply revokeReply( String body ) {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    String whose = user;
    try {
      String named = body == null || body.isBlank() ? "" : Json.text( Json.parse( body ), "user", "" );
      if ( !named.isEmpty() && !named.equals( user ) ) {
        if ( !p.admin() ) {
          return Reply.error( 403, "Only administrators can stop another user's embeddings" );
        }
        whose = named;
      }
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {} or {user}" );
    }
    try {
      state.revokeAll( whose );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: embeddings of " + whose + " couldn't be stopped: " + e.getMessage() );
      return Reply.error( 500, "The embeddings couldn't be stopped. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed revoked-all user=" + whose + " by=" + user );
    // CWBA-836: the person's grants end too, so their keys stop at once
    int ended = personReplies.endAll( whose, user, whose.equals( user ) ? EmbedPersonReplies.STOPPED_BY_PERSON
      : EmbedPersonReplies.STOPPED_BY_ADMIN );
    return Reply.json( 200, Map.of( "revoked", whose, "grantsEnded", ended ) );
  }

  Reply rotateReply() {
    String user = p.user();
    if ( user == null || !p.admin() ) {
      return Reply.error( 403, "Only administrators can rotate the embed signing key" );
    }
    EmbedKeys.Ring r = keys.rotate();
    if ( r == null ) {
      return Reply.error( 500, "The key couldn't be rotated. The server log says why." );
    }
    AUDIT.info( "embed key-rotated kid=" + r.current.kid + " by=" + user );
    return Reply.json( 200, Map.of( "kid", r.current.kid ) );
  }

  // ======== no session: the view and its token

  Reply viewReply() {
    if ( p.minutes() <= 0 ) {
      return Reply.error( 404, "Not found" );
    }
    List<String> origins = p.origins();
    String ancestors = origins.isEmpty() ? "'none'" : String.join( " ", origins );
    String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,"
      + "initial-scale=1\"><title>Dashboard</title><link rel=\"stylesheet\" href=\"app.css\"></head><body>"
      + "<main id=\"helix-embed\" aria-busy=\"true\"><p class=\"status\" role=\"status\">Loading…</p></main>"
      + "<script src=\"app.js\"></script></body></html>";
    return new Reply( 200, "text/html; charset=utf-8", html )
      .header( "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' blob:; "
        + "object-src blob:; frame-src blob:; base-uri 'none'; form-action 'none'; frame-ancestors " + ancestors );
  }

  Reply assetReply( String name, String type ) {
    if ( p.minutes() <= 0 ) {
      return Reply.error( 404, "Not found" );
    }
    String text = p.asset( name );
    return text == null ? Reply.error( 404, "Not found" ) : new Reply( 200, type, text );
  }

  Reply sessionReply( String token, String parent, String origin, String site ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.LAUNCH, parent, origin, site );
      if ( !state.useLaunch( c.jti, c.exp ) ) {
        throw new EmbedTokens.Refused( "launch token used again" );
      }
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    return viewToken( c, "exchanged" );
  }

  Reply refreshReply( String token, String parent, String origin, String site ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.VIEW, parent, origin, site );
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    return viewToken( c, "refreshed" );
  }

  Reply dashboardReply( String token, String parent, String origin, String site ) {
    return dashboardReply( token, parent, origin, site, null );
  }

  /** The PDF; with {@code {params}} in the body, rendered with those values once each is checked as for a widget. */
  Reply dashboardReply( String token, String parent, String origin, String site, String body ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.VIEW, parent, origin, site );
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    JsonNode asked;
    try {
      asked = body == null || body.isBlank() ? null : Json.parse( body ).path( "params" );
    } catch ( RuntimeException e ) {
      return fail( 400, c, "dashboard: not JSON" );
    }
    if ( asked != null && !asked.isMissingNode() && !asked.isNull() && asked.size() > 0 ) {
      return dashboardWithParams( c, asked );
    }
    // CWBA-819: a grant's embeddings all show the same thing (one identity, default parameters): one render serves them
    String cacheKey = c.gid == null ? c.sid : "grant:" + c.gid + ":" + c.fileId;
    byte[] pdf = state.cached( c.sub, cacheKey );
    if ( pdf == null ) {
      String busy = c.gid == null ? state.startRender( c.sub, c.sid ) : access.limit( c, "render" );
      if ( busy != null ) {
        audit( "throttled", c.sub, c, c.origin, busy );
        return fail( 429, c, "dashboard: " + busy );
      }
      try {
        pdf = p.render( c.sub, c.path, c.fileId );
        state.cache( c.sub, cacheKey, pdf );
      } catch ( Exception e ) {
        LOG.warn( "Studio Dashboards: an embedded dashboard couldn't be rendered: " + e.getClass().getSimpleName() );
        return fail( 500, c, "dashboard: " + e.getClass().getSimpleName() );
      } finally {
        if ( c.gid == null ) {
          state.done( c.sub );
        } else {
          access.done( c );
        }
      }
      audit( "rendered", c.sub, c, c.origin, null );
    }
    return new Reply( 200, "application/pdf", pdf ).header( "Content-Disposition", "inline; filename=\"dashboard.pdf\"" );
  }

  // ======== the interactive view (CWBA-820)

  static final String BAD_REQUEST = "This request can't be answered.";
  static final String TOO_MANY = "Too many requests. Try again shortly.";
  static final String FAILED = "This couldn't be shown. Try again in a minute.";
  private static final java.security.SecureRandom IDS = new java.security.SecureRandom();

  /**
   * An error answer: a fixed text for the status and a correlation id, nothing else. The reason goes to the audit log
   * with the id, the token's jti prefix and never a parameter value.
   */
  private static Reply fail( int status, EmbedTokens.Claims c, String reason ) {
    byte[] b = new byte[ 6 ];
    IDS.nextBytes( b );
    StringBuilder id = new StringBuilder();
    for ( byte x : b ) {
      id.append( String.format( "%02x", x ) );
    }
    AUDIT.info( "embed failed status=" + status + " id=" + id + ( c == null ? "" : " user=" + c.sub + " jti=" + c.jtiPrefix() + " path=" + c.path )
      + " reason=\"" + reason.replace( "\"", "'" ) + "\"" );
    String text = status == 401 ? REFUSED : status == 429 ? TOO_MANY : status >= 500 ? FAILED : BAD_REQUEST;
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "error", text );
    out.put( "id", id.toString() );
    Reply r = Reply.json( status, out );
    return status == 429 ? r.header( "Retry-After", "60" ) : r;
  }

  /**
   * The limits of the grant the token was issued under (CWBA-819), beside the embedding's own: null when allowed, else
   * the limit hit. A user's own token (a consent) has no grant: nothing more is counted.
   */
  String grantLimit( EmbedTokens.Claims c, String kind ) {
    return access.limit( c, kind );
  }

  /** After a call {@link #grantLimit} let through as {@code kind}: hands back what it holds (only a render turn). */
  void grantDone( EmbedTokens.Claims c, String kind ) {
    access.done( c, kind );
  }

  /** Runs an interactive call under the embedding's and the grant's limits, as the token's user. */
  private Reply interactive( EmbedTokens.Claims c, String kind, String combination, Live<Reply> work ) {
    String limit = state.startLive( c.sub, c.sid, kind, combination );
    if ( limit == null ) {
      String grant = grantLimit( c, kind );
      if ( grant != null ) {
        state.liveDone( c.sid );
        limit = "grant " + grant;
      }
    }
    if ( limit != null ) {
      audit( "throttled", c.sub, c, c.origin, limit );
      return fail( 429, c, kind + ": " + limit );
    }
    try {
      return p.live( c.sub, c.path, c.fileId, work );
    } catch ( EmbedLive.Refused e ) {
      return fail( 400, c, e.getMessage() );
    } catch ( DashboardRenderer.NotShown e ) {
      return fail( 422, c, kind + ": the widget can't be shown" );
    } catch ( SecurityException e ) {
      return fail( 401, c, kind + ": the dashboard isn't readable" );
    } catch ( Exception e ) {
      LOG.warn( "Studio Dashboards: an embedded view call failed: " + e.getClass().getSimpleName() );
      return fail( 500, c, kind + ": " + e.getClass().getSimpleName() );
    } finally {
      grantDone( c, kind );
      state.liveDone( c.sid );
    }
  }

  /** What the embedded page draws: widgets, their places and titles, text, and the parameters a reader may change. */
  Reply layoutReply( String token, String parent, String origin, String site ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.VIEW, parent, origin, site );
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    return interactive( c, "layout", null, ( live, version, scope ) -> {
      com.fasterxml.jackson.databind.node.ObjectNode out = live.layout();
      out.put( "version", version );
      return new Reply( 200, MediaType.APPLICATION_JSON, out.toString() );
    } );
  }

  /**
   * The values a list parameter offers the token's user: {@code {param, search?, parents?}}; {@code parents} holds the
   * values of the parameters it depends on, which narrow the list (CWBA-837).
   */
  Reply valuesReply( String token, String parent, String origin, String site, String body ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.VIEW, parent, origin, site );
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    JsonNode in;
    try {
      in = Json.parse( body == null ? "" : body );
    } catch ( RuntimeException e ) {
      return fail( 400, c, "values: not JSON" );
    }
    String param = Json.text( in, "param", "" );
    String search = Json.text( in, "search", "" );
    if ( param.isEmpty() || param.length() > 200 || search.length() > 100 || !onlyKeys( in, "param", "search", "parents" ) ) {
      return fail( 400, c, "values: send {param, search?, parents?}" );
    }
    JsonNode parents = in.path( "parents" );
    return interactive( c, "values", null, ( live, version, scope ) -> {
      String key = "values\n" + scope + "\n" + c.fileId + "\n" + version + "\n" + param + "\n" + sorted( parents );
      String all = state.answer( key );
      if ( all == null ) {
        all = EmbedLive.valuesAnswer( live.values( param, null, parents ) ).toString();
        state.keep( key, all );
      }
      if ( search.isBlank() ) {
        return new Reply( 200, MediaType.APPLICATION_JSON, all );
      }
      String q = search.trim().toLowerCase( Locale.ROOT );
      com.fasterxml.jackson.databind.node.ObjectNode out = Json.MAPPER.createObjectNode();
      com.fasterxml.jackson.databind.node.ArrayNode found = out.putArray( "values" );
      JsonNode parsed = Json.parse( all );
      for ( JsonNode v : parsed.path( "values" ) ) {
        if ( Json.text( v, "c", "" ).toLowerCase( Locale.ROOT ).contains( q ) ) {
          found.add( v );
        }
      }
      out.put( "more", parsed.path( "more" ).asBoolean( false ) );
      return new Reply( 200, MediaType.APPLICATION_JSON, out.toString() );
    } );
  }

  /** One widget's data: {@code {widget, params?, drill?}}, every value checked as the token's user. */
  Reply widgetReply( String token, String parent, String origin, String site, String body ) {
    EmbedTokens.Claims c;
    try {
      c = check( token, EmbedTokens.VIEW, parent, origin, site );
    } catch ( EmbedTokens.Refused e ) {
      return refused( e, token );
    }
    JsonNode in;
    try {
      in = Json.parse( body == null ? "" : body );
    } catch ( RuntimeException e ) {
      return fail( 400, c, "widget: not JSON" );
    }
    String widget = Json.text( in, "widget", "" );
    if ( !in.isObject() || widget.isEmpty() || widget.length() > 100 || !onlyKeys( in, "widget", "params", "drill" ) ) {
      return fail( 400, c, "widget: send {widget, params?, drill?}" );
    }
    String combination = Json.MAPPER.createObjectNode().put( "w", widget ).set( "p", sorted( in.path( "params" ) ) ).toString()
      + in.path( "drill" ).toString();
    return interactive( c, "widget", combination, ( live, version, scope ) -> {
      StudioParams params = live.checked( in.path( "params" ) );
      JsonNode drill = live.drill( widget, in.path( "drill" ) );
      String key = "widget\n" + scope + "\n" + c.fileId + "\n" + version + "\n" + widget + "\n" + EmbedLive.canonical( params ) + "\n"
        + ( drill == null ? "" : drill.toString() );
      String answer = state.answer( key );
      if ( answer == null ) {
        answer = EmbedLive.answer( live.widget( widget, params, drill ), live.levels( widget, drill ) ).toString();
        state.keep( key, answer );
      }
      return new Reply( 200, MediaType.APPLICATION_JSON, answer );
    } );
  }

  private Reply dashboardWithParams( EmbedTokens.Claims c, JsonNode asked ) {
    String busy = c.gid == null ? state.startRender( c.sub, c.sid ) : grantLimit( c, "render" );
    if ( busy != null ) {
      audit( "throttled", c.sub, c, c.origin, busy );
      return fail( 429, c, "dashboard: " + busy );
    }
    try {
      return interactive( c, "widget", sorted( asked ).toString(), ( live, version, scope ) -> {
        byte[] pdf = live.pdf( live.checked( asked ) );
        audit( "rendered", c.sub, c, c.origin, null );
        return new Reply( 200, "application/pdf", pdf ).header( "Content-Disposition", "inline; filename=\"dashboard.pdf\"" );
      } );
    } finally {
      if ( c.gid == null ) {
        state.done( c.sub );
      } else {
        grantDone( c, "render" );
      }
    }
  }

  private static JsonNode sorted( JsonNode params ) {
    if ( !params.isObject() ) {
      return params;
    }
    com.fasterxml.jackson.databind.node.ObjectNode out = Json.MAPPER.createObjectNode();
    java.util.TreeMap<String, JsonNode> m = new java.util.TreeMap<>();
    params.fields().forEachRemaining( e -> m.put( e.getKey(), e.getValue() ) );
    m.forEach( out::set );
    return out;
  }

  private static boolean onlyKeys( JsonNode in, String... allowed ) {
    if ( !in.isObject() ) {
      return false;
    }
    java.util.Set<String> ok = java.util.Set.of( allowed );
    java.util.Iterator<String> names = in.fieldNames();
    while ( names.hasNext() ) {
      if ( !ok.contains( names.next() ) ) {
        return false;
      }
    }
    return true;
  }

  private Reply viewToken( EmbedTokens.Claims c, String event ) {
    EmbedKeys.Ring ring = keys.ring();
    if ( ring == null ) {
      return fail( 401, c, "no signing key" );
    }
    long now = clock.getAsLong();
    long capMs = cap();
    if ( c.gid != null ) {
      try {
        capMs = Math.min( capMs, access.grant( c ).maxHours() * 3_600_000L );
      } catch ( EmbedTokens.Refused e ) {
        audit( "refused", c.sub, c, c.origin, e.reason );
        return Reply.error( 401, REFUSED );
      }
    }
    long exp = Math.min( now + Math.min( p.minutes(), MAX_MINUTES ) * 60_000L, c.auth + capMs );
    if ( exp - now < EmbedTokens.SKEW_MS ) {
      audit( "refused", c.sub, c, c.origin, "past the absolute limit" );
      return fail( 401, c, "past the absolute limit" );
    }
    if ( !access.live( c, exp ) ) {
      audit( "refused", c.sub, c, c.origin, "too many live embeddings" );
      return fail( 429, c, "too many live embeddings" );
    }
    EmbedTokens.Claims v = c.next( ring.current.kid, EmbedTokens.VIEW, now, exp, EmbedTokens.newId() );
    audit( event, c.sub, v, c.origin, null );
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "token", EmbedTokens.sign( ring.current, v ) );
    out.put( "expiresIn", ( exp - now ) / 1000 );
    out.put( "title", title( c.path ) );
    out.put( "origin", c.origin );
    return Reply.json( 200, out );
  }

  /** Every check of a token-carrying request (CWBA-819: {@link EmbedAccess#check}); the claims, or why not (audit only). */
  EmbedTokens.Claims check( String token, String typ, String parent, String origin, String site ) throws EmbedTokens.Refused {
    return access.check( token, typ, parent, origin, site );
  }

  private Reply refused( EmbedTokens.Refused e, String token ) {
    return fail( 401, null, "refused: " + e.reason + ( token == null ? " (no token)" : "" ) );
  }

  private long cap() {
    int h = p.maxHours();
    return Math.max( 1, Math.min( MAX_HOURS, h <= 0 ? DEFAULT_MAX_HOURS : h ) ) * 3_600_000L;
  }

  private String allowedOrigin( String origin ) {
    if ( origin == null ) {
      return null;
    }
    List<String> parsed = EmbedHosts.origins( origin );
    return parsed.size() == 1 && p.origins().contains( parsed.get( 0 ) ) ? parsed.get( 0 ) : null;
  }

  static void audit( String event, String user, EmbedTokens.Claims c, String origin, String reason ) {
    AUDIT.info( "embed " + event + " user=" + user + ( c == null ? "" : " jti=" + c.jtiPrefix() + " path=" + c.path )
      + ( c == null || c.gid == null ? "" : " grant=" + c.gid + " key=" + c.akid ) + " origin=" + origin
      + ( reason == null ? "" : " reason=\"" + reason + "\"" ) );
  }

  private static String title( String path ) {
    String name = path.substring( path.lastIndexOf( '/' ) + 1 );
    return name.toLowerCase( Locale.ROOT ).endsWith( ".xboard" ) ? name.substring( 0, name.length() - 7 ) : name;
  }

  // ======== pages

  static final String CONSENT_SCRIPT = "(function(){var d=JSON.parse(document.getElementById('data').textContent);"
    + "var s=document.getElementById('status');var bs=[document.getElementById('allow'),document.getElementById('deny')];"
    + "function answer(allow){bs.forEach(function(b){b.disabled=true;});s.textContent='One moment…';"
    + "var target=new URL('authorize',location.href).href;"
    + "fetch('../../../../api/csrf/token?url='+encodeURIComponent(target),{credentials:'same-origin'}).then(function(r){"
    + "var h={'Content-Type':'application/json'};var n=r.headers.get('X-CSRF-HEADER'),t=r.headers.get('X-CSRF-TOKEN');if(r.ok&&n&&t){h[n]=t;}"
    + "return fetch('authorize',{method:'POST',credentials:'same-origin',headers:h,body:JSON.stringify({consent:d.consent,allow:allow})});"
    + "}).then(function(r){return r.json().then(function(j){return {ok:r.ok,j:j};});}).then(function(x){"
    + "if(!x.ok){s.textContent=x.j.error||'This could not be allowed.';return;}"
    + "if(!window.opener){s.textContent='Open this again from the site.';return;}"
    + "window.opener.postMessage(x.j.denied?{type:'helix-embed-denied',nonce:x.j.nonce}:{type:'helix-embed-launch',token:x.j.token,nonce:x.j.nonce},x.j.origin);"
    + "s.textContent=x.j.denied?'Not allowed. You can close this window.':'Allowed. You can close this window.';window.close();"
    + "}).catch(function(){s.textContent='This could not be allowed. Try again.';bs.forEach(function(b){b.disabled=false;});});}"
    + "bs[0].addEventListener('click',function(){answer(true);});bs[1].addEventListener('click',function(){answer(false);});})();";

  static final String CONSENT_STYLE = "body{font:15px/1.5 system-ui,sans-serif;color:#1f2933;max-width:34rem;margin:2.5rem auto;padding:0 1rem}"
    + "h1{font-size:1.25rem}code{font-size:.9em}.actions{margin-top:1.5rem}button{font:inherit;padding:.45rem 1rem;border-radius:6px;"
    + "border:1px solid #8a94a6;background:#fff;cursor:pointer}#allow{background:#1d4ed8;border-color:#1d4ed8;color:#fff}"
    + "button:focus-visible{outline:3px solid #f59e0b;outline-offset:2px}";

  /** A page of the consent flow: never framed, no other site's resources, scripts only with this page's nonce. */
  static Reply page( int status, String title, String body, String scriptNonce ) {
    String styleNonce = EmbedTokens.newId();
    String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,"
      + "initial-scale=1\"><title>" + html( title ) + "</title><style nonce=\"" + styleNonce + "\">" + CONSENT_STYLE + "</style></head><body><h1>"
      + html( title ) + "</h1>" + body + "</body></html>";
    return new Reply( status, "text/html; charset=utf-8", html )
      .header( "Content-Security-Policy", "default-src 'none'; style-src 'nonce-" + styleNonce + "'; script-src "
        + ( scriptNonce == null ? "'none'" : "'nonce-" + scriptNonce + "'" ) + "; connect-src 'self'; base-uri 'none'; form-action 'none'; "
        + "frame-ancestors 'none'" )
      .header( "X-Frame-Options", "DENY" );
  }

  static String html( String s ) {
    StringBuilder b = new StringBuilder();
    for ( char ch : String.valueOf( s ).toCharArray() ) {
      switch ( ch ) {
        case '<': b.append( "&lt;" ); break;
        case '>': b.append( "&gt;" ); break;
        case '&': b.append( "&amp;" ); break;
        case '"': b.append( "&quot;" ); break;
        case '\'': b.append( "&#39;" ); break;
        default: b.append( ch );
      }
    }
    return b.toString();
  }

  /** JSON safe inside a script element: no "&lt;/script", no HTML comments. */
  static String jsonForScript( JsonNode n ) {
    return n.toString().replace( "<", "\\u003c" ).replace( ">", "\\u003e" ).replace( "&", "\\u0026" );
  }

  // ======== the server

  static final class ServerPlatform implements Platform {
    @Override
    public String user() {
      IPentahoSession s = PentahoSessionHolder.getSession();
      return s == null || !s.isAuthenticated() ? null : s.getName();
    }

    @Override
    public boolean admin() {
      return LoadTimeQueries.isAdmin();
    }

    @Override
    public int minutes() {
      long v = QueryResource.longSetting( MINUTES_SETTING, 0 );
      return (int) Math.max( 0, Math.min( MAX_MINUTES, v ) );
    }

    @Override
    public int maxHours() {
      long v = QueryResource.longSetting( MAX_HOURS_SETTING, DEFAULT_MAX_HOURS );
      return (int) Math.max( 1, Math.min( MAX_HOURS, v ) );
    }

    @Override
    public List<String> origins() {
      return EmbedHosts.origins( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, EmbedHosts.SETTING, "" ) );
    }

    @Override
    public String serverOrigin() {
      try {
        URI u = URI.create( PentahoSystem.getApplicationContext().getFullyQualifiedServerURL() );
        if ( u.getScheme() == null || u.getHost() == null ) {
          return null;
        }
        int port = u.getPort();
        boolean dflt = port < 0 || ( "https".equals( u.getScheme() ) && port == 443 ) || ( "http".equals( u.getScheme() ) && port == 80 );
        return ( u.getScheme() + "://" + u.getHost() + ( dflt ? "" : ":" + port ) ).toLowerCase( Locale.ROOT );
      } catch ( RuntimeException e ) {
        return null;
      }
    }

    @Override
    public String[] file( String path ) {
      try {
        IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
        RepositoryFile f = repo.getFile( path );
        return f == null || f.isFolder() ? null : new String[] { String.valueOf( f.getId() ), title( f.getName() ) };
      } catch ( RuntimeException e ) {
        return null;
      }
    }

    @Override
    public boolean canRead( String user, String path, String fileId ) {
      try {
        return SecurityHelper.getInstance().runAsUser( user, () -> {
          String[] f = file( path );
          return f != null && f[ 0 ].equals( fileId );
        } );
      } catch ( Exception e ) {
        return false;
      }
    }

    @Override
    public Reauth reauthenticate( String user, char[] password ) {
      org.springframework.security.core.Authentication now =
        org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
      if ( now == null || user == null || !user.equals( now.getName() ) ) {
        return Reauth.WRONG;
      }
      if ( singleSignOn( now ) ) {
        return Reauth.NO_PASSWORD;
      }
      try {
        org.springframework.security.authentication.AuthenticationManager manager = PentahoSystem.get(
          org.springframework.security.authentication.AuthenticationManager.class, "authenticationManager",
          PentahoSessionHolder.getSession() );
        if ( manager == null ) {
          return Reauth.WRONG;
        }
        org.springframework.security.core.Authentication checked = manager.authenticate(
          org.springframework.security.authentication.UsernamePasswordAuthenticationToken.unauthenticated( user, new String( password ) ) );
        return checked != null && checked.isAuthenticated() && user.equals( checked.getName() ) ? Reauth.OK : Reauth.WRONG;
      } catch ( org.springframework.security.core.AuthenticationException e ) {
        return Reauth.WRONG;
      } catch ( RuntimeException e ) {
        // never the exception itself: it may carry the request
        LOG.warn( "Studio Dashboards: the password of " + user + " couldn't be checked again (" + e.getClass().getSimpleName() + ")" );
        return Reauth.WRONG;
      }
    }

    /** helix-sso's sign-in keeps the identity provider in the authentication's details (HelixOidcLoginFilter). */
    static final String SSO_REGISTRATION_DETAIL = "helix.sso.registration";
    /** When the person last signed in at the identity provider (epoch ms), from the verified ID token (helix-sso). */
    static final String SSO_AUTH_TIME_DETAIL = "helix.sso.auth_time";

    /**
     * A session signed in through an identity provider, which has no password here. helix-sso turns its sign-in into a
     * plain user name and password token and names the provider in the details; other single sign-on modules keep
     * their own OAuth 2, OpenID Connect or SAML authentication.
     */
    static boolean singleSignOn( org.springframework.security.core.Authentication a ) {
      if ( a.getDetails() instanceof Map<?, ?> details && details.get( SSO_REGISTRATION_DETAIL ) != null ) {
        return true;
      }
      for ( Class<?> c = a.getClass(); c != null; c = c.getSuperclass() ) {
        String n = c.getName();
        if ( n.contains( ".oauth2." ) || n.contains( ".saml2." ) || n.contains( "Oidc" ) ) {
          return true;
        }
      }
      return false;
    }

    @Override
    public long lastModified( String user, String fileId ) {
      try {
        return SecurityHelper.getInstance().runAsUser( user, () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
          RepositoryFile f = repo.getFileById( fileId );
          return f == null || f.getLastModifiedDate() == null ? 0L : f.getLastModifiedDate().getTime();
        } );
      } catch ( Exception e ) {
        return 0;
      }
    }

    /** The signed-in user's authentication details, when they are helix-sso's (plain strings); null otherwise. */
    private static Map<?, ?> ssoDetails() {
      org.springframework.security.core.Authentication a =
        org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
      return a != null && a.getDetails() instanceof Map<?, ?> d && d.get( SSO_REGISTRATION_DETAIL ) != null ? d : null;
    }

    @Override
    public boolean singleSignOn() {
      org.springframework.security.core.Authentication a =
        org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
      return a != null && singleSignOn( a );
    }

    @Override
    public long signedInAt() {
      Map<?, ?> d = ssoDetails();
      Object v = d == null ? null : d.get( SSO_AUTH_TIME_DETAIL );
      return parseTime( v );
    }

    /** A recorded sign-in time, or 0 when it is missing or not a whole positive number. */
    static long parseTime( Object v ) {
      if ( !( v instanceof String s ) || !s.matches( "[0-9]{1,15}" ) ) {
        return 0;
      }
      return Long.parseLong( s );
    }

    @Override
    public String freshSignInUrl( String page ) {
      Map<?, ?> d = ssoDetails();
      Object id = d == null ? null : d.get( SSO_REGISTRATION_DETAIL );
      if ( !( id instanceof String reg ) || !reg.matches( "[A-Za-z0-9._-]{1,100}" ) ) {
        return null;
      }
      String context = "";
      try {
        String base = PentahoSystem.getApplicationContext().getFullyQualifiedServerURL();
        context = base == null ? "" : URI.create( base ).getPath();
      } catch ( RuntimeException e ) {
        // the context path stays empty
      }
      context = context == null ? "" : context.replaceAll( "/+$", "" );
      String url = context + "/oauth2/authorization/" + reg + "?reauth=1";
      // helix-sso checks the return again: a path under this server only
      return page != null && page.startsWith( context + "/" ) && !page.startsWith( "//" )
        ? url + "&return=" + java.net.URLEncoder.encode( page, StandardCharsets.UTF_8 ) : url;
    }

    @Override
    public String email( String user ) {
      try {
        return org.pentaho.studio.common.UserEmail.of( user );
      } catch ( RuntimeException e ) {
        return null;
      }
    }

    @Override
    public EmbedMail.Mailer mailer() {
      org.pentaho.platform.api.email.IEmailService service =
        PentahoSystem.get( org.pentaho.platform.api.email.IEmailService.class, "IEmailService", PentahoSessionHolder.getSession() );
      if ( service == null || !service.isValid() ) {
        return null;
      }
      return ( to, subject, body ) -> {
        org.pentaho.platform.util.Emailer e = new org.pentaho.platform.util.Emailer();
        if ( !e.setup() ) {
          throw new IllegalStateException( "the server's email settings couldn't be read" );
        }
        e.setTo( to );
        e.setSubject( subject );
        e.setBody( body );
        if ( !e.send() ) {
          throw new IllegalStateException( "the mail server refused the message" );
        }
      };
    }

    @Override
    public String dashboardLink( String path ) {
      return new CommentsPlatform().link( path );
    }

    @Override
    public boolean enabled( String user ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          org.springframework.security.core.userdetails.UserDetailsService users =
            PentahoSystem.get( org.springframework.security.core.userdetails.UserDetailsService.class );
          if ( users == null ) {
            return false;
          }
          org.springframework.security.core.userdetails.UserDetails d = users.loadUserByUsername( user );
          return d != null && d.isEnabled() && d.isAccountNonLocked() && d.isAccountNonExpired();
        } );
      } catch ( Exception e ) {
        return false;
      }
    }

    @Override
    public <T> T live( String user, String path, String fileId, Live<T> work ) throws Exception {
      return SecurityHelper.getInstance().runAsUser( user, () -> {
        IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
        RepositoryFile f = repo.getFile( path );
        if ( f == null || f.isFolder() || !String.valueOf( f.getId() ).equals( fileId ) ) {
          throw new SecurityException( "not readable" );
        }
        // the saved version: a new save changes it, so nothing kept from before the change is served
        String version = ( f.getVersionId() == null ? "" : String.valueOf( f.getVersionId() ) ) + "@"
          + ( f.getLastModifiedDate() == null ? "" : f.getLastModifiedDate().getTime() );
        String scope = new PlatformSources( false ).scope();
        if ( scope == null ) {
          throw new SecurityException( "no session" );
        }
        JsonNode dash = DashboardRenderer.readRepositoryJson( path );
        EmbedLive live = new EmbedLive( dash, BuilderResource.PLUGIN_CUBES, BuilderResource.PLUGIN, DashboardRenderer::readRepositoryJson,
          DashboardRenderer::new );
        return work.run( live, version, scope );
      } );
    }

    @Override
    public byte[] render( String user, String path, String fileId ) throws Exception {
      return SecurityHelper.getInstance().runAsUser( user, () -> {
        String[] f = file( path );
        if ( f == null || !f[ 0 ].equals( fileId ) ) {
          throw new SecurityException( "not readable" );
        }
        JsonNode dash = DashboardRenderer.readRepositoryJson( path );
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new DashboardRenderer().pdf( dash, StudioParams.none(), out );
        return out.toByteArray();
      } );
    }

    @Override
    public String pathOf( String fileId ) {
      try {
        IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
        RepositoryFile f = repo.getFileById( fileId );
        return f == null || f.isFolder() ? null : f.getPath();
      } catch ( RuntimeException e ) {
        return null;
      }
    }

    @Override
    public String pathAs( String user, String fileId ) {
      try {
        return SecurityHelper.getInstance().runAsUser( user, () -> pathOf( fileId ) );
      } catch ( Exception e ) {
        return null;
      }
    }

    @Override
    public boolean serviceIdentity( String user ) {
      java.util.Collection<String> roles = roles( user );
      return roles != null && roles.contains( serviceRole() );
    }

    @Override
    public boolean privileged( String user ) {
      java.util.Collection<String> roles = roles( user );
      if ( roles == null ) {
        return true;
      }
      String adminRole = PentahoSystem.get( String.class, "singleTenantAdminAuthorityName", null );
      if ( roles.contains( adminRole == null ? "Administrator" : adminRole ) ) {
        return true;
      }
      try {
        return SecurityHelper.getInstance().runAsUser( user, () -> {
          org.pentaho.platform.api.engine.IAuthorizationPolicy policy = PentahoSystem.get( org.pentaho.platform.api.engine.IAuthorizationPolicy.class );
          return policy == null || policy.isAllowed( "org.pentaho.security.administerSecurity" )
            || policy.isAllowed( "org.pentaho.security.publish" );
        } );
      } catch ( Exception e ) {
        return true;
      }
    }

    /** The role that marks a service identity: the platform's {@code service-identity-role} (pentaho.xml), or "Service Identity". */
    static String serviceRole() {
      String r = PentahoSystem.getSystemSetting( "service-identity-role", "Service Identity" );
      return r == null || r.isBlank() ? "Service Identity" : r.trim();
    }

    /** The user's roles, or null when they can't be read. */
    private static java.util.Collection<String> roles( String user ) {
      try {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          org.springframework.security.core.userdetails.UserDetailsService users =
            PentahoSystem.get( org.springframework.security.core.userdetails.UserDetailsService.class );
          if ( users == null ) {
            return null;
          }
          java.util.List<String> out = new java.util.ArrayList<>();
          users.loadUserByUsername( user ).getAuthorities().forEach( a -> out.add( a.getAuthority() ) );
          return out;
        } );
      } catch ( Exception e ) {
        return null;
      }
    }

    @Override
    public String asset( String name ) {
      if ( !"app.js".equals( name ) && !"app.css".equals( name ) ) {
        return null;
      }
      try ( InputStream in = EmbedResource.class.getResourceAsStream( "embed/" + name ) ) {
        return in == null ? null : new String( in.readAllBytes(), StandardCharsets.UTF_8 );
      } catch ( IOException e ) {
        return null;
      }
    }
  }
}
