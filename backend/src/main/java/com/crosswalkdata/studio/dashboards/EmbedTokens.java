/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * CWBA-715: short-lived signed tokens for a dashboard shown in another site.
 *
 * <p>A token is {@code base64url(claims) "." base64url(HMAC-SHA256(key, base64url(claims)))}. The claims:
 * {@code v} (1), {@code kid} (the signing key), {@code typ} ({@code launch} or {@code view}), {@code sub} (the user),
 * {@code path} and {@code fileId} (the one dashboard), {@code origin} (the one host site), {@code iat} and
 * {@code exp} (ms), {@code jti} (this token), {@code sid} (the embedding, the same across refreshes) and {@code auth}
 * (when the user agreed; no refresh goes past {@code auth} plus the absolute cap).</p>
 *
 * <p>A launch token lasts {@link #LAUNCH_MS} and is exchanged once for a view token. Only {@link #verify} reads a
 * token: the signature is compared in constant time before anything else is looked at.</p>
 */
final class EmbedTokens {
  static final int VERSION = 1;
  static final long LAUNCH_MS = 60_000;
  /** Clocks may differ this much between when a token was issued and when it's checked. */
  static final long SKEW_MS = 30_000;
  static final String LAUNCH = "launch";
  static final String VIEW = "view";
  private static final int MAX_LENGTH = 4096;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

  /** A token's checked claims. */
  static final class Claims {
    final String kid;
    final String typ;
    final String sub;
    final String path;
    final String fileId;
    final String origin;
    final long iat;
    final long exp;
    final String jti;
    final String sid;
    final long auth;
    /** CWBA-819: the embed grant the token came from (an API key, not a consent); null for a user's own consent. */
    final String gid;
    /** CWBA-819: the grant's API key that issued it; null for a user's own consent. */
    final String akid;

    Claims( String kid, String typ, String sub, String path, String fileId, String origin, long iat, long exp, String jti, String sid,
            long auth ) {
      this( kid, typ, sub, path, fileId, origin, iat, exp, jti, sid, auth, null, null );
    }

    Claims( String kid, String typ, String sub, String path, String fileId, String origin, long iat, long exp, String jti, String sid,
            long auth, String gid, String akid ) {
      this.kid = kid;
      this.typ = typ;
      this.sub = sub;
      this.path = path;
      this.fileId = fileId;
      this.origin = origin;
      this.iat = iat;
      this.exp = exp;
      this.jti = jti;
      this.sid = sid;
      this.auth = auth;
      this.gid = gid;
      this.akid = akid;
    }

    /** The same token's claims for a new type, lifetime and id (a view token from a launch token, a refresh). */
    Claims next( String newKid, String newTyp, long newIat, long newExp, String newJti ) {
      return new Claims( newKid, newTyp, sub, path, fileId, origin, newIat, newExp, newJti, sid, auth, gid, akid );
    }

    /** The first characters of the token's id: enough to follow it in the audit log, not to use it. */
    String jtiPrefix() {
      return jti.substring( 0, Math.min( 8, jti.length() ) );
    }
  }

  /** Why a token was refused, for the audit log only: the caller always gets the same answer. */
  static final class Refused extends Exception {
    final String reason;

    Refused( String reason ) {
      super( reason, null, false, false );
      this.reason = reason;
    }
  }

  private EmbedTokens() {
  }

  static String newId() {
    byte[] b = new byte[ 18 ];
    RANDOM.nextBytes( b );
    return B64.encodeToString( b );
  }

  static String sign( EmbedKeys.Key key, Claims c ) {
    ObjectNode n = Json.MAPPER.createObjectNode();
    n.put( "v", VERSION ).put( "kid", key.kid ).put( "typ", c.typ ).put( "sub", c.sub ).put( "path", c.path ).put( "fileId", c.fileId )
      .put( "origin", c.origin ).put( "iat", c.iat ).put( "exp", c.exp ).put( "jti", c.jti ).put( "sid", c.sid ).put( "auth", c.auth );
    if ( c.gid != null ) {
      n.put( "gid", c.gid ).put( "akid", c.akid );
    }
    String body = B64.encodeToString( n.toString().getBytes( StandardCharsets.UTF_8 ) );
    return body + "." + B64.encodeToString( mac( key.secret, body ) );
  }

  /**
   * The token's claims when it is well formed, signed by a key in force, of the type wanted, and not expired at
   * {@code now}; else {@link Refused}.
   */
  static Claims verify( String token, String typ, EmbedKeys.Ring ring, long now, long absoluteCapMs ) throws Refused {
    if ( ring == null ) {
      throw new Refused( "no signing keys" );
    }
    if ( token == null || token.isEmpty() || token.length() > MAX_LENGTH ) {
      throw new Refused( "no token" );
    }
    int dot = token.indexOf( '.' );
    if ( dot <= 0 || dot != token.lastIndexOf( '.' ) ) {
      throw new Refused( "malformed" );
    }
    String body = token.substring( 0, dot );
    byte[] given;
    JsonNode n;
    try {
      given = Base64.getUrlDecoder().decode( token.substring( dot + 1 ) );
      n = Json.parse( new String( Base64.getUrlDecoder().decode( body ), StandardCharsets.UTF_8 ) );
    } catch ( RuntimeException e ) {
      throw new Refused( "malformed" );
    }
    EmbedKeys.Key key = ring.find( Json.text( n, "kid", null ) );
    if ( key == null ) {
      throw new Refused( "unknown or retired key" );
    }
    if ( !MessageDigest.isEqual( mac( key.secret, body ), given ) ) {
      throw new Refused( "bad signature" );
    }
    if ( n.path( "v" ).asInt( 0 ) != VERSION ) {
      throw new Refused( "version" );
    }
    if ( !typ.equals( Json.text( n, "typ", "" ) ) ) {
      throw new Refused( "wrong type" );
    }
    Claims c = new Claims( key.kid, typ, Json.text( n, "sub", "" ), Json.text( n, "path", "" ), Json.text( n, "fileId", "" ),
      Json.text( n, "origin", "" ), n.path( "iat" ).asLong( 0 ), n.path( "exp" ).asLong( 0 ), Json.text( n, "jti", "" ),
      Json.text( n, "sid", "" ), n.path( "auth" ).asLong( 0 ), n.path( "gid" ).isTextual() ? n.path( "gid" ).asText() : null,
      n.path( "akid" ).isTextual() ? n.path( "akid" ).asText() : null );
    if ( ( c.gid == null ) != ( c.akid == null ) || c.gid != null && ( c.gid.isBlank() || c.akid.isBlank() ) ) {
      throw new Refused( "incomplete" );
    }
    if ( c.sub.isEmpty() || c.path.isEmpty() || c.fileId.isEmpty() || c.origin.isEmpty() || c.jti.isEmpty() || c.sid.isEmpty() ) {
      throw new Refused( "incomplete" );
    }
    if ( c.iat > now + SKEW_MS || c.auth > c.iat + SKEW_MS ) {
      throw new Refused( "issued in the future" );
    }
    if ( c.exp <= now ) {
      throw new Refused( "expired" );
    }
    if ( c.auth + absoluteCapMs <= now ) {
      throw new Refused( "past the absolute limit" );
    }
    if ( LAUNCH.equals( typ ) && c.exp - c.iat > LAUNCH_MS ) {
      throw new Refused( "launch token lasts too long" );
    }
    return c;
  }

  static byte[] mac( byte[] secret, String body ) {
    try {
      Mac m = Mac.getInstance( "HmacSHA256" );
      m.init( new SecretKeySpec( secret, "HmacSHA256" ) );
      return m.doFinal( body.getBytes( StandardCharsets.US_ASCII ) );
    } catch ( GeneralSecurityException e ) {
      throw new IllegalStateException( "HmacSHA256 is not available", e );
    }
  }
}
