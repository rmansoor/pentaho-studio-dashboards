/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * CWBA-819: the one check every embed address makes for a token (CWBA-715's, CWBA-820's), and the limits of tokens that
 * came from an embed grant's API key.
 *
 * <p>{@link #check} does, every time: embedding is on; the request comes from this server's own embed page; the token
 * is signed by a key in force, of the type wanted, not expired and not past the absolute cap; its frame parent is its
 * site; the site is still listed for the server and for the dashboard (CWBA-821); the user didn't revoke it and is
 * still enabled; the dashboard is the same file and the user can still read it. For a token from a grant also: the
 * grant and its key are still there and in force, the grant still names this identity, dashboard and site, its own
 * session cap isn't passed, and the identity still holds the Service Identity role and none of Administer Security,
 * Publish or the administrator role. A user's own consent may not be used by a service identity.</p>
 *
 * <p>{@link #limit} is for addresses that read data: a grant's tokens share per-grant limits (renders at once,
 * requests a minute); a user's own token has none here (CWBA-715's per-embedding limits still apply). A "render"
 * turn that was given is handed back with {@link #done}.</p>
 */
final class EmbedAccess {
  /** Per grant: embeddings alive at once. */
  static final int GRANT_LIVE = 200;
  /** Per grant: renders at once. */
  static final int GRANT_RENDERS_AT_ONCE = 4;
  /** Per grant: data requests (widget, values, layout) a minute. */
  static final int GRANT_REQUESTS_PER_MINUTE = 600;
  static final List<String> KINDS = List.of( "widget", "values", "layout", "render" );

  private final EmbedResource.Platform p;
  private final EmbedState state;
  private final EmbedKeys keys;
  private final LongSupplier clock;
  private final EmbedDashboards sites;
  private final EmbedGrants grants;

  EmbedAccess( EmbedResource.Platform p, EmbedState state, EmbedKeys keys, LongSupplier clock, EmbedDashboards sites,
               EmbedGrants grants ) {
    this.p = p;
    this.state = state;
    this.keys = keys;
    this.clock = clock;
    this.sites = sites;
    this.grants = grants;
  }

  /** The sites that may show this dashboard now: the server's list, narrowed by the dashboard's own (CWBA-821). */
  List<String> allowedFor( String fileId ) {
    return ( sites == null ? EmbedDashboards.Settings.NONE : sites.read() ).allowed( fileId, p.origins() );
  }

  /** The token's claims when every check passes; else why not (for the audit log only: callers answer the same way). */
  EmbedTokens.Claims check( String token, String typ, String parent, String origin, String site ) throws EmbedTokens.Refused {
    if ( p.minutes() <= 0 ) {
      throw new EmbedTokens.Refused( "embedding is off" );
    }
    String own = p.serverOrigin();
    if ( own == null || origin == null || !own.equalsIgnoreCase( origin.trim() ) ) {
      throw new EmbedTokens.Refused( "not from this server's own embed page" );
    }
    if ( site != null && !site.isBlank() && !"same-origin".equalsIgnoreCase( site.trim() ) ) {
      throw new EmbedTokens.Refused( "not a same-origin request" );
    }
    EmbedTokens.Claims c = EmbedTokens.verify( token, typ, keys.ring(), clock.getAsLong(), cap() );
    if ( parent == null || !c.origin.equals( parent.trim().toLowerCase( Locale.ROOT ) ) ) {
      throw new EmbedTokens.Refused( "framed by another site" );
    }
    if ( !p.origins().contains( c.origin ) ) {
      throw new EmbedTokens.Refused( "site no longer listed" );
    }
    if ( !allowedFor( c.fileId ).contains( c.origin ) ) {
      throw new EmbedTokens.Refused( "site not allowed for this dashboard" );
    }
    if ( state.revoked( c.sub, c.auth ) ) {
      throw new EmbedTokens.Refused( "revoked" );
    }
    if ( !p.enabled( c.sub ) ) {
      if ( c.gid != null ) {
        endPersonGrant( c.gid, "the person was disabled or removed" );
      }
      throw new EmbedTokens.Refused( "user disabled or gone" );
    }
    if ( c.gid != null ) {
      grant( c );
    } else if ( p.serviceIdentity( c.sub ) ) {
      throw new EmbedTokens.Refused( "a service identity can't consent" );
    }
    if ( !p.canRead( c.sub, c.path, c.fileId ) ) {
      throw new EmbedTokens.Refused( "dashboard moved, replaced or no longer shared" );
    }
    return c;
  }

  /** The grant checks of a token from an API key; the grant when they pass. */
  EmbedGrants.Grant grant( EmbedTokens.Claims c ) throws EmbedTokens.Refused {
    long now = clock.getAsLong();
    EmbedGrants.Settings s = grants == null ? EmbedGrants.Settings.NONE : grants.read();
    if ( s.broken() ) {
      throw new EmbedTokens.Refused( "grants file unusable" );
    }
    EmbedGrants.Grant g = s.grants().get( c.gid );
    if ( g == null ) {
      throw new EmbedTokens.Refused( "grant revoked" );
    }
    EmbedGrants.Key k = g.keys().get( c.akid );
    if ( k == null || !k.live( now ) ) {
      throw new EmbedTokens.Refused( "API key revoked, replaced or expired" );
    }
    if ( g.expires() <= now ) {
      throw new EmbedTokens.Refused( "grant expired" );
    }
    if ( g.forPerson() && grants.standing( g, now ) != EmbedGrants.Standing.APPROVED ) {
      throw new EmbedTokens.Refused( "grant not approved by the person" );
    }
    if ( !g.identity().equals( c.sub ) || !g.has( c.fileId ) || !g.origins().contains( c.origin ) ) {
      throw new EmbedTokens.Refused( "no longer in the grant" );
    }
    if ( c.auth + g.maxHours() * 3_600_000L <= now ) {
      throw new EmbedTokens.Refused( "past the grant's session limit" );
    }
    Problem why = identityProblem( g );
    if ( why != null ) {
      if ( why.ends() ) {
        endPersonGrant( g.id(), why.reason() );
      }
      throw new EmbedTokens.Refused( why.reason() );
    }
    return g;
  }

  /** Why a grant's user can't use it now, and whether that ends the grant for good (CWBA-836: person grants). */
  record Problem( String reason, boolean ends ) {
  }

  /**
   * Why this grant's user can't use it now; null when they can. A service grant needs a service identity without
   * privileges. A person grant needs a person: never a service identity, never one with Administer Security, Publish or
   * the administrator role, and enabled. For a person, each of those ends the grant: it doesn't come back when the role
   * goes.
   */
  Problem identityProblem( EmbedGrants.Grant g ) {
    if ( !g.forPerson() ) {
      String why = identityProblem( g.identity() );
      return why == null ? null : new Problem( why, false );
    }
    if ( p.serviceIdentity( g.identity() ) ) {
      return new Problem( "the person holds the Service Identity role", true );
    }
    if ( p.privileged( g.identity() ) ) {
      return new Problem( "the person is an administrator or may publish", true );
    }
    if ( !p.enabled( g.identity() ) ) {
      return new Problem( "the person was disabled or removed", true );
    }
    return null;
  }

  /** Ends a person grant after a refusal that ends it, and audits it; a service grant is left as it is. */
  void endPersonGrant( String gid, String reason ) {
    EmbedGrants.Grant ended = grants == null ? null : grants.endAndSave( gid, reason, clock.getAsLong() );
    if ( ended != null ) {
      EmbedResource.AUDIT.info( "embed grant-ended grant=" + gid + " user=" + ended.identity() + " reason=\"" + reason + "\"" );
    }
  }

  /** Why this user can't be a service grant's identity now; null when they can. */
  String identityProblem( String user ) {
    if ( !p.serviceIdentity( user ) ) {
      return "identity isn't a service identity";
    }
    if ( p.privileged( user ) ) {
      return "identity is an administrator or may publish";
    }
    return null;
  }

  /**
   * Whether a token from a grant may make one more request of this kind (widget, values, layout, render): null when it
   * may, else the name of the limit hit. Always null for a user's own token. A "render" turn is handed back with
   * {@link #done}.
   */
  String limit( EmbedTokens.Claims c, String kind ) {
    if ( !KINDS.contains( kind ) ) {
      return "unknown kind";
    }
    if ( c.gid == null ) {
      return null;
    }
    if ( "render".equals( kind ) ) {
      String busy = state.startRender( key( c ), c.sid, GRANT_RENDERS_AT_ONCE );
      return busy == null ? null : "grant renders " + busy;
    }
    return state.count( "grant-requests:" + c.gid, GRANT_REQUESTS_PER_MINUTE, 60_000L ) ? null : "grant requests per minute";
  }

  /** Hands back a "render" turn {@link #limit} gave. */
  void done( EmbedTokens.Claims c ) {
    done( c, "render" );
  }

  /**
   * After a call {@link #limit} let through as {@code kind}: only "render" holds a turn to hand back; the other kinds
   * are counted per minute and hold nothing.
   */
  void done( EmbedTokens.Claims c, String kind ) {
    if ( c.gid != null && "render".equals( kind ) ) {
      state.done( key( c ) );
    }
  }

  /** Starts or extends an embedding: per user for a consent, per grant for an API key's token. */
  boolean live( EmbedTokens.Claims c, long until ) {
    return c.gid == null ? state.live( c.sub, c.sid, until ) : state.live( key( c ), c.sid, until, GRANT_LIVE );
  }

  static String key( EmbedTokens.Claims c ) {
    return "grant:" + c.gid;
  }

  long cap() {
    int h = p.maxHours();
    return Math.max( 1, Math.min( EmbedResource.MAX_HOURS, h <= 0 ? EmbedResource.DEFAULT_MAX_HOURS : h ) ) * 3_600_000L;
  }
}
