/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

import static com.crosswalkdata.studio.dashboards.EmbedResource.AUDIT;
import static com.crosswalkdata.studio.dashboards.EmbedResource.Reply;

/**
 * CWBA-819: embed grants for service identities, and the address a host site's server asks for tokens at.
 *
 * <p>Administrators (Administer Security) make, change and delete grants and their API keys. A grant names a service
 * identity (a user with the Service Identity role and none of Administer Security, Publish or the administrator role),
 * dashboards the identity can read, sites allowed for those dashboards, a session cap, an expiry, and optionally the
 * addresses the host's server calls from. A key is shown once and kept only as a hash.</p>
 *
 * <p>{@code embed/issue} answers a launch token, the same kind a user's consent gives (CWBA-715), carrying the grant
 * and key ids, so every later request is checked against the grant as it is then ({@link EmbedAccess#check}).</p>
 */
final class EmbedGrantReplies {
  private static final Log LOG = LogFactory.getLog( EmbedGrantReplies.class );

  static final int KEY_PER_MINUTE = 60;
  static final int KEY_PER_HOUR = 1000;
  static final int FAILURES_PER_MINUTE = 10;
  static final String BAD_KEY = "The API key isn't valid.";

  private final EmbedResource.Platform p;
  private final EmbedState state;
  private final EmbedKeys keys;
  private final LongSupplier clock;
  private final EmbedGrants grants;
  private final EmbedAccess access;
  private final EmbedMail mail;

  EmbedGrantReplies( EmbedResource.Platform p, EmbedState state, EmbedKeys keys, LongSupplier clock, EmbedGrants grants,
                     EmbedAccess access, EmbedMail mail ) {
    this.mail = mail;
    this.p = p;
    this.state = state;
    this.keys = keys;
    this.clock = clock;
    this.grants = grants;
    this.access = access;
  }

  // ======== a host site's server: a launch token for a grant

  Reply issueReply( String authorization, String browserOrigin, boolean query, boolean secure, String ip, String body ) {
    if ( p.minutes() <= 0 || grants == null ) {
      return Reply.error( 404, "Not found" );
    }
    String from = ip == null ? "unknown" : ip;
    if ( query ) {
      issueAudit( "refused", null, null, from, "something in the address" );
      return Reply.error( 400, "Send the API key in the Authorization header and the rest in the body, never in the address." );
    }
    if ( browserOrigin != null ) {
      issueAudit( "refused", null, null, from, "called from a browser" );
      return Reply.error( 403, "This address is for a site's server only. A web page may not call it: an API key in a page can be read by anyone." );
    }
    if ( !secure && !loopback( ip ) ) {
      issueAudit( "refused", null, null, from, "not https" );
      return Reply.error( 403, "Use HTTPS: an API key must never cross the network in the clear." );
    }
    if ( state.full( "issue-failures:" + from, FAILURES_PER_MINUTE, 60_000L ) ) {
      issueAudit( "throttled", null, null, from, "too many bad keys" );
      return Reply.error( 429, "Too many requests with a bad API key. Try again in a minute." ).header( "Retry-After", "60" );
    }
    String presented = authorization != null && authorization.regionMatches( true, 0, "Bearer ", 0, 7 )
      ? authorization.substring( 7 ).trim() : null;
    long now = clock.getAsLong();
    StringBuilder why = new StringBuilder();
    EmbedGrants.Match m = grants.find( presented, now, why );
    if ( m == null ) {
      state.count( "issue-failures:" + from, FAILURES_PER_MINUTE, 60_000L );
      issueAudit( "refused", null, null, from, why.toString() );
      return Reply.error( 401, BAD_KEY );
    }
    EmbedGrants.Grant g = m.grant();
    String kid = m.key().id();
    if ( !EmbedGrants.allowedIp( g.ips(), ip ) ) {
      issueAudit( "refused", g, kid, from, "address not listed" );
      return Reply.error( 403, "This key may not be used from this address." );
    }
    if ( !state.count( "key-minute:" + kid, KEY_PER_MINUTE, 60_000L ) || !state.count( "key-hour:" + kid, KEY_PER_HOUR, 3_600_000L ) ) {
      issueAudit( "throttled", g, kid, from, "key rate" );
      return Reply.error( 429, "This key asked for many tokens. Try again in a minute." ).header( "Retry-After", "60" );
    }
    state.used( kid, from );
    if ( g.expires() <= now ) {
      issueAudit( "refused", g, kid, from, "grant expired" );
      return Reply.error( 403, "This grant has expired. An administrator can renew it." );
    }
    JsonNode in;
    try {
      in = Json.parse( body == null || body.isBlank() ? "{}" : body );
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {fileId or path, origin}" );
    }
    String fileId = Json.text( in, "fileId", "" );
    String path = Json.text( in, "path", "" );
    if ( fileId.isEmpty() ) {
      fileId = g.dashboards().stream().filter( d -> d.path().equals( path ) ).map( EmbedGrants.Dashboard::fileId ).findFirst().orElse( "" );
    }
    if ( fileId.isEmpty() || !g.has( fileId ) ) {
      issueAudit( "refused", g, kid, from, "dashboard not in the grant" );
      return Reply.error( 403, "This key may not show that dashboard." );
    }
    List<String> parsed = EmbedHosts.origins( Json.text( in, "origin", "" ) );
    String origin = parsed.size() == 1 ? parsed.get( 0 ) : null;
    if ( origin == null || !g.origins().contains( origin ) || !p.origins().contains( origin ) || !access.allowedFor( fileId ).contains( origin ) ) {
      issueAudit( "refused", g, kid, from, "site not allowed" );
      return Reply.error( 403, "This key may not show that dashboard on that site." );
    }
    String problem = null;
    if ( g.forPerson() && grants.standing( g, now ) != EmbedGrants.Standing.APPROVED ) {
      problem = "grant not approved by the person";
    }
    EmbedAccess.Problem who = problem == null ? access.identityProblem( g ) : null;
    if ( who != null ) {
      problem = who.reason();
      if ( who.ends() ) {
        access.endPersonGrant( g.id(), who.reason() );
      }
    }
    if ( problem == null && !p.enabled( g.identity() ) ) {
      problem = "identity disabled or gone";
    }
    String now_path = problem == null ? p.pathAs( g.identity(), fileId ) : null;
    if ( problem == null && now_path == null ) {
      problem = "identity can't read the dashboard";
    }
    if ( problem != null ) {
      issueAudit( "refused", g, kid, from, problem );
      return Reply.error( 403, "This grant can't be used now. An administrator can see why in the audit log." );
    }
    EmbedKeys.Ring ring = keys.ring();
    if ( ring == null ) {
      return Reply.error( 503, "Embedding isn't available right now. An administrator can see why in the server log." );
    }
    EmbedTokens.Claims c = new EmbedTokens.Claims( ring.current.kid, EmbedTokens.LAUNCH, g.identity(), now_path, fileId, origin, now,
      now + EmbedTokens.LAUNCH_MS, EmbedTokens.newId(), EmbedTokens.newId(), now, g.id(), kid );
    if ( !access.live( c, c.exp ) ) {
      issueAudit( "refused", g, kid, from, "too many live embeddings" );
      return Reply.error( 429, "This grant has as many live embeddings as it may. Try again later." ).header( "Retry-After", "60" );
    }
    AUDIT.info( "embed issued user=" + g.identity() + " jti=" + c.jtiPrefix() + " path=" + now_path + " grant=" + g.id() + " key=" + kid
      + " origin=" + origin + " from=" + from );
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "token", EmbedTokens.sign( ring.current, c ) );
    out.put( "expiresIn", EmbedTokens.LAUNCH_MS / 1000 );
    out.put( "origin", origin );
    return Reply.json( 200, out );
  }

  private static void issueAudit( String event, EmbedGrants.Grant g, String kid, String from, String reason ) {
    AUDIT.info( "embed issue-" + event + ( g == null ? "" : " grant=" + g.id() + " user=" + g.identity() )
      + ( kid == null ? "" : " key=" + kid ) + " from=" + from + " reason=\"" + reason + "\"" );
  }

  static boolean loopback( String ip ) {
    byte[] a = EmbedGrants.address( ip );
    if ( a == null ) {
      return false;
    }
    try {
      return java.net.InetAddress.getByAddress( a ).isLoopbackAddress();
    } catch ( java.net.UnknownHostException e ) {
      return false;
    }
  }

  // ======== administrators

  private Reply notAdmin() {
    return p.user() == null || !p.admin() ? Reply.error( 403, "Only administrators can manage embed grants" ) : null;
  }

  /** The grants as an administrator sees them: never a key, only its id, dates and last use. */
  Reply listReply() {
    Reply no = notAdmin();
    if ( no != null ) {
      return no;
    }
    if ( grants == null ) {
      return Reply.error( 503, "Embed grants aren't available on this server" );
    }
    long now = clock.getAsLong();
    EmbedGrants.Settings s = grants.read();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "broken", s.broken() );
    out.put( "pepperMissing", s.anyKeys() && grants.pepper() == null );
    out.put( "server", p.origins() );
    out.put( "maxHours", p.maxHours() );
    List<Map<String, Object>> rows = new ArrayList<>();
    for ( EmbedGrants.Grant g : s.grants().values() ) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put( "id", g.id() );
      row.put( "kind", g.forPerson() ? "person" : "service" );
      row.put( "identity", g.identity() );
      if ( g.forPerson() ) {
        row.put( "person", personRow( g, now ) );
      }
      EmbedAccess.Problem problem = access.identityProblem( g );
      row.put( "identityProblem", problem == null ? null : problem.reason() );
      List<Map<String, Object>> ds = new ArrayList<>();
      for ( EmbedGrants.Dashboard d : g.dashboards() ) {
        String nowPath = p.pathOf( d.fileId() );
        ds.add( Map.of( "fileId", d.fileId(), "path", nowPath != null ? nowPath : d.path(), "exists", nowPath != null ) );
      }
      row.put( "dashboards", ds );
      row.put( "origins", g.origins() );
      row.put( "maxHours", g.maxHours() );
      row.put( "expires", g.expires() );
      row.put( "expired", g.expires() <= now );
      row.put( "ips", g.ips() );
      row.put( "createdBy", g.createdBy() );
      row.put( "created", g.created() );
      List<Map<String, Object>> ks = new ArrayList<>();
      for ( EmbedGrants.Key k : g.keys().values() ) {
        Map<String, Object> kr = new LinkedHashMap<>();
        kr.put( "id", k.id() );
        kr.put( "created", k.created() );
        kr.put( "expires", k.expires() );
        kr.put( "retireAt", k.retireAt() > 0 ? k.retireAt() : null );
        kr.put( "live", k.live( now ) );
        Object[] use = state.lastUse( k.id() );
        kr.put( "lastUsed", use == null ? null : use[ 0 ] );
        kr.put( "lastIp", use == null ? null : use[ 1 ] );
        ks.add( kr );
      }
      row.put( "keys", ks );
      rows.add( row );
    }
    out.put( "grants", rows );
    return Reply.json( 200, out );
  }

  /**
   * Where a person grant stands, for the administrator's list (CWBA-836): {@code standing} (requested, approved,
   * declined, ended, lapsed), when it was requested and when a request lapses, when it was approved, and when and why
   * it ended.
   */
  private Map<String, Object> personRow( EmbedGrants.Grant g, long now ) {
    EmbedGrants.Standing standing = grants.standing( g, now );
    EmbedGrants.Person person = g.person();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "standing", standing.name().toLowerCase( Locale.ROOT ) );
    out.put( "requested", person.requested() );
    out.put( "lapses", standing == EmbedGrants.Standing.REQUESTED
      ? person.requested() + EmbedGrants.REQUEST_DAYS * EmbedGrants.DAY : null );
    out.put( "approved", standing == EmbedGrants.Standing.APPROVED ? person.approval().at() : null );
    out.put( "ended", person.ended() > 0 ? person.ended() : null );
    out.put( "endedReason", person.endedReason().isEmpty() ? null : person.endedReason() );
    // the administrator's reminder, as the person's (step 4)
    out.put( "endsSoon", standing == EmbedGrants.Standing.APPROVED
      && g.expires() - now <= EmbedPersonReplies.REMINDER_DAYS * EmbedGrants.DAY );
    return out;
  }

  /**
   * Makes ({@code gid} null) or changes a grant: {@code {kind?, identity, dashboards:[paths or {fileId}], origins,
   * maxHours, days, ips}}. A change keeps the grant's keys.
   *
   * <p>{@code kind: "person"} (CWBA-836) asks a named person for a grant: it waits for their approval, with no keys,
   * and needs caller addresses. Changing an approved person grant keeps its approval only while it stays within what
   * was approved; anything wider asks the person again and drops its keys. A grant that was declined, ended or lapsed
   * can't be changed: a new request is needed.
   */
  Reply saveReply( String gid, String body ) {
    Reply no = notAdmin();
    if ( no != null ) {
      return no;
    }
    if ( grants == null ) {
      return Reply.error( 503, "Embed grants aren't available on this server" );
    }
    String admin = p.user();
    long now = clock.getAsLong();
    EmbedGrants.Settings s = grants.read();
    if ( s.broken() ) {
      return Reply.error( 409, "The embed grants file on the server can't be read. Fix or remove it there first; the server log says where." );
    }
    EmbedGrants.Grant old = null;
    if ( gid != null ) {
      old = EmbedGrants.validGrantId( gid ) ? s.grants().get( gid ) : null;
      if ( old == null ) {
        return Reply.error( 404, "There's no such grant" );
      }
    } else if ( s.grants().size() >= EmbedGrants.MAX_GRANTS ) {
      return Reply.error( 400, "This server has " + EmbedGrants.MAX_GRANTS + " grants, the most it may have. Delete one first." );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {identity, dashboards, origins, maxHours, days, ips}" );
    }
    String kind = Json.text( in, "kind", old != null && old.forPerson() ? "person" : "service" );
    if ( !"service".equals( kind ) && !"person".equals( kind ) ) {
      return Reply.error( 400, "A grant is for a service identity or for a person" );
    }
    boolean forPerson = "person".equals( kind );
    if ( old != null && old.forPerson() != forPerson ) {
      return Reply.error( 400, "A grant can't change between a service identity and a person. Make a new grant." );
    }
    if ( old != null && forPerson ) {
      EmbedGrants.Standing standing = grants.standing( old, now );
      if ( standing == EmbedGrants.Standing.DECLINED || standing == EmbedGrants.Standing.ENDED
        || standing == EmbedGrants.Standing.LAPSED ) {
        return Reply.error( 409, "This grant was " + standing.name().toLowerCase( Locale.ROOT )
          + ", so it can't be changed. Ask " + old.identity() + " again with a new grant." );
      }
    }
    String identity = Json.text( in, "identity", "" ).trim();
    if ( identity.isEmpty() || identity.length() > 255 ) {
      return Reply.error( 400, forPerson ? "Name the person" : "Name the service identity" );
    }
    if ( !p.enabled( identity ) ) {
      return Reply.error( 400, "There's no enabled user " + identity );
    }
    if ( forPerson ) {
      if ( p.serviceIdentity( identity ) ) {
        return Reply.error( 400, identity + " has the Service Identity role. Make a service identity grant for them instead." );
      }
      if ( p.privileged( identity ) ) {
        return Reply.error( 400, identity + " is an administrator or may publish, so a grant can't be for them." );
      }
    } else {
      if ( !p.serviceIdentity( identity ) ) {
        return Reply.error( 400, identity + " isn't a service identity. Give them the Service Identity role first (Users & roles)." );
      }
      if ( p.privileged( identity ) ) {
        return Reply.error( 400, identity + " is an administrator or may publish, so they can't be a grant's identity." );
      }
    }
    JsonNode ds = in.path( "dashboards" );
    if ( !ds.isArray() || ds.isEmpty() || ds.size() > EmbedGrants.MAX_DASHBOARDS ) {
      return Reply.error( 400, "Choose 1 to " + EmbedGrants.MAX_DASHBOARDS + " dashboards" );
    }
    List<EmbedGrants.Dashboard> dashboards = new ArrayList<>();
    for ( JsonNode d : ds ) {
      String id = d.isObject() ? Json.text( d, "fileId", "" ) : "";
      String path = d.isTextual() ? d.asText() : Json.text( d, "path", "" );
      if ( id.isEmpty() ) {
        String[] f = path.toLowerCase( Locale.ROOT ).endsWith( ".xboard" ) ? p.file( path ) : null;
        if ( f == null ) {
          return Reply.error( 400, "There's no dashboard at " + path );
        }
        id = f[ 0 ];
      }
      String asIdentity = p.pathAs( identity, id );
      if ( asIdentity == null ) {
        return Reply.error( 400, identity + " can't read the dashboard " + ( path.isEmpty() ? id : path ) + ". Share it with them first." );
      }
      String finalId = id;
      if ( dashboards.stream().anyMatch( x -> x.fileId().equals( finalId ) ) ) {
        return Reply.error( 400, "The dashboard " + asIdentity + " is listed twice" );
      }
      dashboards.add( new EmbedGrants.Dashboard( id, asIdentity ) );
    }
    JsonNode os = in.path( "origins" );
    if ( !os.isArray() || os.isEmpty() || os.size() > EmbedGrants.MAX_SITES ) {
      return Reply.error( 400, "Choose 1 to " + EmbedGrants.MAX_SITES + " sites" );
    }
    List<String> origins = new ArrayList<>();
    for ( JsonNode o : os ) {
      List<String> one = o.isTextual() ? EmbedHosts.origins( o.asText() ) : List.of();
      if ( one.size() != 1 || !p.origins().contains( one.get( 0 ) ) ) {
        return Reply.error( 400, ( o.isTextual() ? o.asText() : "A site" ) + " isn't one of the server's embed sites (embed-host-origins)." );
      }
      for ( EmbedGrants.Dashboard d : dashboards ) {
        if ( !access.allowedFor( d.fileId() ).contains( one.get( 0 ) ) ) {
          return Reply.error( 400, one.get( 0 ) + " may not show " + d.path() + " (Sites per dashboard)." );
        }
      }
      if ( !origins.contains( one.get( 0 ) ) ) {
        origins.add( one.get( 0 ) );
      }
    }
    int maxHours = in.path( "maxHours" ).asInt( 0 );
    if ( maxHours < 1 || maxHours > p.maxHours() ) {
      return Reply.error( 400, "A session lasts between 1 and " + p.maxHours() + " hours (the server's embed-token-max-hours)" );
    }
    int days = in.path( "days" ).asInt( 0 );
    if ( days < 1 || days > EmbedGrants.MAX_GRANT_DAYS ) {
      return Reply.error( 400, "A grant lasts between 1 and " + EmbedGrants.MAX_GRANT_DAYS + " days" );
    }
    JsonNode is = in.path( "ips" );
    if ( !is.isMissingNode() && !is.isArray() || is.size() > EmbedGrants.MAX_IPS ) {
      return Reply.error( 400, "List at most " + EmbedGrants.MAX_IPS + " addresses" );
    }
    List<String> ips = new ArrayList<>();
    for ( JsonNode ip : is ) {
      String entry = EmbedGrants.ipEntry( ip.asText( null ) );
      if ( entry == null ) {
        return Reply.error( 400, ip.asText() + " isn't an address (such as 203.0.113.7) or a block (such as 203.0.113.0/24)" );
      }
      if ( !ips.contains( entry ) ) {
        ips.add( entry );
      }
    }
    String id = old != null ? old.id() : EmbedGrants.newGrantId();
    EmbedGrants.Grant g = new EmbedGrants.Grant( id, identity, List.copyOf( dashboards ), List.copyOf( origins ), maxHours,
      now + days * EmbedGrants.DAY, List.copyOf( ips ), old != null ? old.createdBy() : admin, old != null ? old.created() : now,
      old != null ? old.keys() : Map.of() );
    EmbedGrants.Settings next;
    String event;
    if ( forPerson ) {
      // an approved grant that stays within what was approved keeps its approval and keys; anything else waits again
      EmbedGrants.Grant kept = old != null && grants.standing( old, now ) == EmbedGrants.Standing.APPROVED
        ? g.with( old.person() ) : null;
      if ( kept != null && grants.standing( kept, now ) == EmbedGrants.Standing.APPROVED ) {
        next = s.with( kept );
        event = "changed approval=kept";
      } else {
        try {
          next = grants.request( s, g, now );
        } catch ( EmbedGrants.Invalid e ) {
          return Reply.error( 400, e.getMessage() );
        }
        event = old == null ? "requested" : "changed approval=needed";
      }
    } else {
      Map<String, EmbedGrants.Grant> all = new LinkedHashMap<>( s.grants() );
      all.put( id, g );
      next = new EmbedGrants.Settings( false, Collections.unmodifiableMap( all ) );
      event = old == null ? "created" : "changed";
    }
    try {
      // requests nobody answered in time go with this save
      grants.write( next.withoutLapsed( now ) );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: the embed grants couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The grant couldn't be saved. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed grant-" + event + " by=" + admin + " grant=" + id + " user=" + identity
      + ( forPerson ? " kind=person" : "" ) + " dashboards=" + dashboards.size() + " origins=" + origins
      + " maxHours=" + maxHours + " days=" + days + " ips=" + ( ips.isEmpty() ? "any" : ips.size() ) );
    if ( forPerson && !"changed approval=kept".equals( event ) ) {
      // the person hears of it when the server can mail them; their page shows it either way
      mail.requested( next.grants().get( id ), admin, old != null );
    }
    return listReply();
  }

  Reply deleteReply( String gid ) {
    Reply no = notAdmin();
    if ( no != null ) {
      return no;
    }
    if ( grants == null ) {
      return Reply.error( 503, "Embed grants aren't available on this server" );
    }
    EmbedGrants.Settings s = grants.read();
    if ( s.broken() ) {
      return Reply.error( 409, "The embed grants file on the server can't be read. Fix or remove it there first; the server log says where." );
    }
    EmbedGrants.Grant g = EmbedGrants.validGrantId( gid ) ? s.grants().get( gid ) : null;
    if ( g == null ) {
      return Reply.error( 404, "There's no such grant" );
    }
    Map<String, EmbedGrants.Grant> all = new LinkedHashMap<>( s.grants() );
    all.remove( gid );
    try {
      grants.write( new EmbedGrants.Settings( false, Collections.unmodifiableMap( all ) ) );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: the embed grants couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The grant couldn't be deleted. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed grant-deleted by=" + p.user() + " grant=" + gid + " user=" + g.identity() + " keys=" + g.keys().size() );
    return listReply();
  }

  /** A new key, shown once: {@code {days, replaces?, overlapDays?}}. */
  Reply newKeyReply( String gid, String body ) {
    Reply no = notAdmin();
    if ( no != null ) {
      return no;
    }
    if ( grants == null ) {
      return Reply.error( 503, "Embed grants aren't available on this server" );
    }
    EmbedGrants.Settings s = grants.read();
    if ( s.broken() ) {
      return Reply.error( 409, "The embed grants file on the server can't be read. Fix or remove it there first; the server log says where." );
    }
    if ( !EmbedGrants.validGrantId( gid ) || !s.grants().containsKey( gid ) ) {
      return Reply.error( 404, "There's no such grant" );
    }
    JsonNode in;
    try {
      in = Json.parse( body == null || body.isBlank() ? "{}" : body );
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send {days, replaces, overlapDays}" );
    }
    String replaces = in.path( "replaces" ).isTextual() ? in.path( "replaces" ).asText() : null;
    long now = clock.getAsLong();
    EmbedGrants.NewKey k;
    try {
      k = grants.newKey( s, gid, in.path( "days" ).asInt( EmbedGrants.DEFAULT_KEY_DAYS ), replaces, in.path( "overlapDays" ).asInt( 0 ), now );
      grants.write( k.settings() );
    } catch ( EmbedGrants.Invalid e ) {
      return Reply.error( 400, e.getMessage() );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: an embed API key couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The key couldn't be made. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed key-" + ( replaces == null ? "created" : "rotated" ) + " by=" + p.user() + " grant=" + gid + " key=" + k.keyId()
      + ( replaces == null ? "" : " replaces=" + replaces + " overlapDays=" + in.path( "overlapDays" ).asInt( 0 ) ) );
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "key", k.key() );
    out.put( "keyId", k.keyId() );
    return Reply.json( 200, out );
  }

  Reply revokeKeyReply( String gid, String kid ) {
    Reply no = notAdmin();
    if ( no != null ) {
      return no;
    }
    if ( grants == null ) {
      return Reply.error( 503, "Embed grants aren't available on this server" );
    }
    EmbedGrants.Settings s = grants.read();
    if ( s.broken() ) {
      return Reply.error( 409, "The embed grants file on the server can't be read. Fix or remove it there first; the server log says where." );
    }
    EmbedGrants.Grant g = EmbedGrants.validGrantId( gid ) ? s.grants().get( gid ) : null;
    if ( g == null || kid == null || !g.keys().containsKey( kid ) ) {
      return Reply.error( 404, "There's no such key" );
    }
    Map<String, EmbedGrants.Key> ks = new LinkedHashMap<>( g.keys() );
    ks.remove( kid );
    Map<String, EmbedGrants.Grant> all = new LinkedHashMap<>( s.grants() );
    all.put( gid, g.with( ks ) );
    try {
      grants.write( new EmbedGrants.Settings( false, Collections.unmodifiableMap( all ) ) );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards: the embed grants couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The key couldn't be revoked. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed key-revoked by=" + p.user() + " grant=" + gid + " key=" + kid );
    return listReply();
  }
}
