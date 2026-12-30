/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import com.crosswalkdata.studio.dashboards.EmbedResource.Reply;
import org.pentaho.studio.util.Json;

import java.net.IDN;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import static com.crosswalkdata.studio.dashboards.EmbedGrants.DAY;
import static com.crosswalkdata.studio.dashboards.EmbedResource.AUDIT;

/**
 * CWBA-836 step 4: the person's side of an embed grant for a named person. The signed-in user sees the grants asked for
 * them, approves one (with their password again, in the same request), declines one, or ends one.
 *
 * <p>Only the person named on a grant may approve it. An approval signs what the person was shown: the page sends back
 * the digest of the grant as listed, and a grant changed since then is refused, so it can be looked at again.</p>
 *
 * <p>The password is read from the request body, checked once and dropped. It is never logged or answered back; the
 * audit only says the check passed or failed. Wrong passwords are counted per signed-in user, in memory (a restart
 * resets the count): after {@link #MAX_TRIES} the user waits {@link #BLOCK_MINUTES} minutes.</p>
 */
final class EmbedPersonReplies {
  private static final Log LOG = LogFactory.getLog( EmbedPersonReplies.class );

  /** Wrong passwords in a row before approving is blocked for a while. */
  static final int MAX_TRIES = 5;
  static final int BLOCK_MINUTES = 15;
  /** Days before a grant's end when the person sees a reminder. */
  static final int REMINDER_DAYS = 10;
  /** How long a declined or ended grant stays on the person's page. */
  static final int SHOWN_AFTER_END_DAYS = 30;

  static final String SSO_MESSAGE = "Approving needs a fresh sign-in, which this server can't do yet for single sign-on "
    + "accounts. Ask your administrator.";
  static final String SSO_SIGN_IN_AGAIN = "To approve, sign in again at your identity provider. You'll come back here; then "
    + "approve within 5 minutes.";
  /** How recent a single sign-on sign-in must be to approve (CWBA-836 step 4b). */
  static final long FRESH_MS = 5 * 60_000L;
  /** Clock difference allowed between this server and the identity provider. */
  static final long SKEW_MS = 60_000L;
  static final String ENDED_BY_PERSON = "ended by the person";
  static final String STOPPED_BY_PERSON = "stopped by the person (Stop all of them now)";
  static final String STOPPED_BY_ADMIN = "stopped by an administrator (Stop all of them now)";

  /** Wrong-password counts per signed-in user: kept in memory, shared by every request. */
  static final class Tries {
    static final Tries SHARED = new Tries();

    private record Count( int wrong, long blockedUntil ) {
    }

    private final Map<String, Count> counts = new ConcurrentHashMap<>();

    /** Minutes left in a block, or 0 when the user may try. */
    long blockedMinutes( String user, long now ) {
      Count c = counts.get( user );
      return c == null || c.blockedUntil <= now ? 0 : Math.max( 1, ( c.blockedUntil - now + 59_999 ) / 60_000 );
    }

    /** One more wrong password; true when it starts a block. */
    boolean wrong( String user, long now ) {
      Count c = counts.compute( user, ( u, old ) -> {
        int n = old == null || old.blockedUntil > 0 && old.blockedUntil <= now ? 1 : old.wrong + 1;
        return new Count( n, n >= MAX_TRIES ? now + BLOCK_MINUTES * 60_000L : 0 );
      } );
      return c.blockedUntil > 0;
    }

    void right( String user ) {
      counts.remove( user );
    }

    void clear() {
      counts.clear();
    }
  }

  private final EmbedResource.Platform p;
  private final EmbedState state;
  private final LongSupplier clock;
  private final EmbedGrants grants;
  private final EmbedAccess access;
  private final Tries tries;
  private final EmbedMail mail;

  EmbedPersonReplies( EmbedResource.Platform p, EmbedState state, LongSupplier clock, EmbedGrants grants, EmbedAccess access,
                      Tries tries, EmbedMail mail ) {
    this.mail = mail;
    this.p = p;
    this.state = state;
    this.clock = clock;
    this.grants = grants;
    this.access = access;
    this.tries = tries;
  }

  // ======== the person's list

  /** The grants asked for the signed-in user: waiting, approved, and those declined or ended in the last 30 days. */
  Reply mineReply() {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    List<Map<String, Object>> rows = new ArrayList<>();
    if ( grants != null ) {
      long now = clock.getAsLong();
      EmbedGrants.Settings s = grants.read();
      for ( EmbedGrants.Grant g : s.grants().values() ) {
        if ( !g.forPerson() || !g.identity().equals( user ) ) {
          continue;
        }
        EmbedGrants.Standing st = grants.standing( g, now );
        boolean over = st == EmbedGrants.Standing.DECLINED || st == EmbedGrants.Standing.ENDED;
        if ( st == EmbedGrants.Standing.LAPSED || over && now - g.person().ended() > SHOWN_AFTER_END_DAYS * DAY ) {
          continue;
        }
        rows.add( row( g, st, user, now ) );
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put( "grants", rows );
    out.put( "reminderDays", REMINDER_DAYS );
    // how approving signs in again: the password here, or a fresh sign-in at the identity provider
    out.put( "signIn", p.singleSignOn() ? "sso" : "password" );
    return Reply.json( 200, out );
  }

  private Map<String, Object> row( EmbedGrants.Grant g, EmbedGrants.Standing st, String user, long now ) {
    EmbedGrants.Person person = g.person();
    Map<String, Object> r = new LinkedHashMap<>();
    r.put( "id", g.id() );
    r.put( "standing", st.name().toLowerCase( java.util.Locale.ROOT ) );
    r.put( "requestedBy", g.createdBy() );
    r.put( "requested", person.requested() );
    r.put( "lapses", st == EmbedGrants.Standing.REQUESTED ? person.requested() + EmbedGrants.REQUEST_DAYS * DAY : null );
    r.put( "approved", st == EmbedGrants.Standing.APPROVED && person.approval() != null ? person.approval().at() : null );
    r.put( "ended", person.ended() > 0 ? person.ended() : null );
    r.put( "endedReason", person.ended() > 0 ? person.endedReason() : null );
    r.put( "sites", g.origins().stream().map( EmbedPersonReplies::site ).toList() );
    List<Map<String, Object>> ds = new ArrayList<>();
    for ( EmbedGrants.Dashboard d : g.dashboards() ) {
      String path = p.pathAs( user, d.fileId() );
      Map<String, Object> dr = new LinkedHashMap<>();
      dr.put( "path", path );
      dr.put( "title", path == null ? null : title( path ) );
      ds.add( dr );
    }
    r.put( "dashboards", ds );
    r.put( "maxHours", g.maxHours() );
    r.put( "expires", g.expires() );
    r.put( "ips", g.ips() );
    r.put( "endsSoon", st == EmbedGrants.Standing.APPROVED && g.expires() - now <= REMINDER_DAYS * DAY );
    Long lastUsed = null;
    String lastIp = null;
    for ( EmbedGrants.Key k : g.keys().values() ) {
      Object[] use = state.lastUse( k.id() );
      if ( use != null && ( lastUsed == null || (Long) use[ 0 ] > lastUsed ) ) {
        lastUsed = (Long) use[ 0 ];
        lastIp = (String) use[ 1 ];
      }
    }
    r.put( "lastUsed", lastUsed );
    r.put( "lastIp", lastIp );
    r.put( "seen", digest( g ) );
    return r;
  }

  /** A site as the person sees it: the whole origin, its host, and the host's xn-- form when it isn't plain ASCII. */
  static Map<String, Object> site( String origin ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "origin", origin );
    String host = null;
    try {
      host = URI.create( origin ).getHost();
    } catch ( RuntimeException e ) {
      // shown as it is
    }
    m.put( "host", host == null ? origin : IDN.toUnicode( host ) );
    String ascii = null;
    if ( host != null ) {
      try {
        String a = IDN.toASCII( host );
        ascii = a.contains( "xn--" ) ? a : null;
      } catch ( IllegalArgumentException e ) {
        ascii = host;
      }
    }
    m.put( "ascii", ascii );
    return m;
  }

  /** What the person is shown of a grant, as one digest: a grant changed after that can't be approved by mistake. */
  static String digest( EmbedGrants.Grant g ) {
    EmbedGrants.Scope s = EmbedGrants.Scope.of( g );
    String text = g.id() + "\n" + s.identity() + "\n" + s.fileIds() + "\n" + s.origins() + "\n" + s.maxHours() + "\n" + s.expires()
      + "\n" + s.ips();
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( text.getBytes( StandardCharsets.UTF_8 ) ) )
        .substring( 0, 32 );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }

  // ======== approve, decline, end

  /**
   * Approves a waiting grant: {@code {"seen": digest, "password": "…", "page": "<path>"}}. The password is checked in
   * this request; a single sign-on user needs a sign-in at their identity provider in the last 5 minutes instead, and
   * otherwise gets the address of a fresh sign-in that comes back to {@code page}.
   */
  Reply approveReply( String gid, String body ) {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    if ( grants == null ) {
      return Reply.error( 404, "There's no such request" );
    }
    String seen;
    String page;
    char[] password;
    try {
      JsonNode n = Json.parse( body == null ? "" : body );
      seen = Json.text( n, "seen", "" );
      page = Json.text( n, "page", "" );
      JsonNode pw = n.get( "password" );
      password = pw == null || !pw.isTextual() ? new char[ 0 ] : pw.asText().toCharArray();
    } catch ( RuntimeException e ) {
      return Reply.error( 400, "Send what you saw and your password" );
    }
    try {
      return approve( user, gid, seen, page, password );
    } finally {
      Arrays.fill( password, '\0' );
    }
  }

  private Reply approve( String user, String gid, String seen, String page, char[] password ) {
    long now = clock.getAsLong();
    long blocked = tries.blockedMinutes( user, now );
    if ( blocked > 0 ) {
      return Reply.error( 429, "Too many wrong passwords. Try again in " + blocked + ( blocked == 1 ? " minute." : " minutes." ) );
    }
    EmbedGrants.Grant g = waiting( user, gid, now );
    if ( g == null ) {
      return Reply.error( 409, "This request isn't waiting for you any more. Look at the list again." );
    }
    if ( !digest( g ).equals( seen ) ) {
      return Reply.error( 409, "This request changed after you opened it. Look at it again before you approve it." );
    }
    EmbedAccess.Problem problem = access.identityProblem( g );
    if ( problem != null ) {
      access.endPersonGrant( gid, problem.reason() );
      return Reply.error( 403, "This grant can't be for you: " + problem.reason() + "." );
    }
    Map<String, Long> modified = new LinkedHashMap<>();
    for ( EmbedGrants.Dashboard d : g.dashboards() ) {
      if ( p.pathAs( user, d.fileId() ) == null ) {
        return Reply.error( 409, "You can't open every dashboard in this request any more, so it can't be approved. Decline it, "
          + "or ask your administrator to change it." );
      }
      modified.put( d.fileId(), p.lastModified( user, d.fileId() ) );
    }
    if ( p.singleSignOn() ) {
      // the gate is the time of the sign-in, even after a fresh sign-in was asked for: a provider may ignore it
      long at = p.signedInAt();
      if ( at <= 0 || now - at > FRESH_MS || at > now + SKEW_MS ) {
        String url = p.freshSignInUrl( page );
        if ( url == null ) {
          return Reply.error( 403, SSO_MESSAGE );
        }
        AUDIT.info( "embed reauth needed user=" + user + " grant=" + gid + " via=sso" );
        Map<String, Object> out = new LinkedHashMap<>();
        out.put( "error", SSO_SIGN_IN_AGAIN );
        out.put( "signInAgain", url );
        return Reply.json( 403, out );
      }
      AUDIT.info( "embed reauth ok user=" + user + " grant=" + gid + " via=sso" );
    } else {
      Reply refused = passwordRefusal( user, gid, password, now );
      if ( refused != null ) {
        return refused;
      }
    }
    return save( user, gid, seen, modified, now );
  }

  /** Checks the password again: null when it is right, else the reply that says why not. */
  private Reply passwordRefusal( String user, String gid, char[] password, long now ) {
    if ( password.length == 0 ) {
      return Reply.error( 400, "Enter your password to approve." );
    }
    EmbedResource.Reauth reauth = p.reauthenticate( user, password );
    if ( reauth == EmbedResource.Reauth.NO_PASSWORD ) {
      return Reply.error( 403, SSO_MESSAGE );
    }
    if ( reauth != EmbedResource.Reauth.OK ) {
      boolean nowBlocked = tries.wrong( user, now );
      AUDIT.info( "embed reauth failed user=" + user + " grant=" + gid + ( nowBlocked ? " blocked=" + BLOCK_MINUTES + "min" : "" ) );
      return Reply.error( 403, nowBlocked
        ? "The password isn't right. After " + MAX_TRIES + " wrong tries, approving is blocked for " + BLOCK_MINUTES + " minutes."
        : "The password isn't right." );
    }
    tries.right( user );
    AUDIT.info( "embed reauth ok user=" + user + " grant=" + gid );
    return null;
  }

  private Reply save( String user, String gid, String seen, Map<String, Long> modified, long now ) {
    EmbedGrants.Grant approved;
    try {
      synchronized ( grants ) {
        EmbedGrants.Settings s = grants.read();
        EmbedGrants.Grant now_ = s.grants().get( gid );
        if ( now_ == null || !digest( now_ ).equals( seen ) ) {
          return Reply.error( 409, "This request changed after you opened it. Look at it again before you approve it." );
        }
        EmbedGrants.Settings next = grants.approve( s, gid, user, modified, now );
        grants.write( next.withoutLapsed( now ) );
        approved = next.grants().get( gid );
      }
    } catch ( EmbedGrants.Invalid e ) {
      return Reply.error( 409, e.getMessage() );
    } catch ( java.io.IOException e ) {
      LOG.error( "Studio Dashboards: the approval of embed grant " + gid + " couldn't be saved: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "The approval couldn't be saved. An administrator can see why in the server log." );
    }
    StringBuilder dashboards = new StringBuilder();
    modified.forEach( ( id, at ) -> dashboards.append( dashboards.length() == 0 ? "" : "," ).append( id ).append( '@' ).append( at ) );
    AUDIT.info( "embed grant-approved grant=" + gid + " user=" + user + " by=" + user + " digest=" + seen + " dashboards=["
      + dashboards + "] origins=" + approved.origins() + " maxHours=" + approved.maxHours() + " expires=" + approved.expires()
      + " ips=" + approved.ips() );
    mail.approved( approved, user );
    return mineReply();
  }

  /** Declines a waiting grant. No password: it only takes access away. */
  Reply declineReply( String gid ) {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    if ( grants == null ) {
      return Reply.error( 404, "There's no such request" );
    }
    long now = clock.getAsLong();
    try {
      synchronized ( grants ) {
        EmbedGrants.Settings s = grants.read();
        if ( waiting( user, gid, now ) == null ) {
          return Reply.error( 409, "This request isn't waiting for you any more. Look at the list again." );
        }
        grants.write( grants.decline( s, gid, user, now ).withoutLapsed( now ) );
      }
    } catch ( EmbedGrants.Invalid e ) {
      return Reply.error( 409, e.getMessage() );
    } catch ( java.io.IOException e ) {
      LOG.error( "Studio Dashboards: embed grant " + gid + " couldn't be declined: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "It couldn't be saved. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed grant-declined grant=" + gid + " user=" + user + " by=" + user );
    return mineReply();
  }

  /** Ends an approved or waiting grant for good: its keys stop at once. No password: it only takes access away. */
  Reply endReply( String gid ) {
    String user = p.user();
    if ( user == null ) {
      return Reply.error( 401, "Sign in first" );
    }
    if ( grants == null ) {
      return Reply.error( 404, "There's no such grant" );
    }
    long now = clock.getAsLong();
    EmbedGrants.Grant g;
    try {
      synchronized ( grants ) {
        EmbedGrants.Settings s = grants.read();
        g = s.grants().get( gid );
        if ( g == null || !g.forPerson() || !g.identity().equals( user ) ) {
          return Reply.error( 404, "There's no such grant" );
        }
        EmbedGrants.Standing st = grants.standing( g, now );
        if ( st != EmbedGrants.Standing.APPROVED && st != EmbedGrants.Standing.REQUESTED ) {
          return Reply.error( 409, "This grant has already ended." );
        }
        grants.write( grants.end( s, gid, ENDED_BY_PERSON, now ).withoutLapsed( now ) );
      }
    } catch ( EmbedGrants.Invalid e ) {
      return Reply.error( 409, e.getMessage() );
    } catch ( java.io.IOException e ) {
      LOG.error( "Studio Dashboards: embed grant " + gid + " couldn't be ended: " + e.getClass().getSimpleName() );
      return Reply.error( 500, "It couldn't be saved. An administrator can see why in the server log." );
    }
    AUDIT.info( "embed grant-ended grant=" + gid + " user=" + user + " by=" + user + " keys=" + g.keys().size() + " reason=\""
      + ENDED_BY_PERSON + "\"" );
    return mineReply();
  }

  /**
   * "Stop all of them now" (CWBA-715) also ends every waiting or approved grant for {@code whose}: the number ended. A
   * failure to save is logged; the caller's revocation of consents still stands.
   */
  int endAll( String whose, String by, String reason ) {
    if ( grants == null ) {
      return 0;
    }
    long now = clock.getAsLong();
    List<EmbedGrants.Grant> ended = new ArrayList<>();
    try {
      synchronized ( grants ) {
        EmbedGrants.Settings s = grants.read();
        if ( s.broken() ) {
          return 0;
        }
        for ( EmbedGrants.Grant g : s.grants().values() ) {
          if ( g.forPerson() && g.identity().equals( whose ) ) {
            EmbedGrants.Standing st = grants.standing( g, now );
            if ( st == EmbedGrants.Standing.APPROVED || st == EmbedGrants.Standing.REQUESTED ) {
              s = grants.end( s, g.id(), reason, now );
              ended.add( g );
            }
          }
        }
        if ( !ended.isEmpty() ) {
          grants.write( s.withoutLapsed( now ) );
        }
      }
    } catch ( EmbedGrants.Invalid | java.io.IOException e ) {
      LOG.error( "Studio Dashboards: the embed grants of " + whose + " couldn't be ended: " + e.getClass().getSimpleName()
        + ". Their keys keep working until they are ended." );
      return 0;
    }
    for ( EmbedGrants.Grant g : ended ) {
      AUDIT.info( "embed grant-ended grant=" + g.id() + " user=" + whose + " by=" + by + " keys=" + g.keys().size() + " reason=\""
        + reason + "\"" );
    }
    return ended.size();
  }

  /** The user's grant {@code gid} while it waits for them; null otherwise. */
  private EmbedGrants.Grant waiting( String user, String gid, long now ) {
    if ( !EmbedGrants.validGrantId( gid ) ) {
      return null;
    }
    EmbedGrants.Grant g = grants.read().grants().get( gid );
    return g != null && g.forPerson() && g.identity().equals( user ) && grants.standing( g, now ) == EmbedGrants.Standing.REQUESTED
      ? g : null;
  }

  private static String title( String path ) {
    String name = path.substring( path.lastIndexOf( '/' ) + 1 );
    return name.toLowerCase( java.util.Locale.ROOT ).endsWith( ".xboard" ) ? name.substring( 0, name.length() - 7 ) : name;
  }
}
