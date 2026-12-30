/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.OTHER;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.SERVER;

/** CWBA-819: embed grants for service identities, their API keys, and the tokens a key gets. */
class EmbedGrantsTest {

  static final String KIOSK = "kiosk";
  static final String IP = "203.0.113.7";

  /** The CWBA-715 fake server, with service identities and privileged users. */
  static final class Fake extends EmbedResourceTest.Fake {
    Set<String> services = new HashSet<>( Set.of( KIOSK ) );
    Set<String> privileged = new HashSet<>( Set.of( "admin" ) );

    Fake() {
      readers.add( KIOSK );
      enabled.add( KIOSK );
      readers.add( "admin" );
      enabled.add( "admin" );
    }

    @Override public boolean serviceIdentity( String u ) { return services.contains( u ); }
    @Override public boolean privileged( String u ) { return privileged.contains( u ); }
    @Override public String pathAs( String u, String id ) { return readers.contains( u ) && fileId.equals( id ) ? PATH : null; }

    /** CWBA-836: each user's password; a user signed in through single sign-on has none here. */
    java.util.Map<String, String> passwords = new java.util.HashMap<>();
    boolean singleSignOn;
    long modified = 1_700_000_000_000L;

    @Override public EmbedResource.Reauth reauthenticate( String u, char[] password ) {
      if ( singleSignOn ) {
        return EmbedResource.Reauth.NO_PASSWORD;
      }
      return u.equals( user ) && new String( password ).equals( passwords.get( u ) ) ? EmbedResource.Reauth.OK : EmbedResource.Reauth.WRONG;
    }

    @Override public long lastModified( String u, String id ) { return modified; }

    /** CWBA-836 step 4b: the single sign-on sign-in time and the fresh sign-in address, mail and links. */
    long signedInAt;
    String freshSignIn;
    java.util.Map<String, String> emails = new java.util.HashMap<>();
    boolean mailWorks = true;
    java.util.List<String[]> sent = new java.util.ArrayList<>();

    @Override public boolean singleSignOn() { return singleSignOn; }
    @Override public long signedInAt() { return signedInAt; }
    @Override public String freshSignInUrl( String page ) { return freshSignIn == null ? null : freshSignIn + "&return=" + page; }
    @Override public String email( String u ) { return emails.get( u ); }
    @Override public EmbedMail.Mailer mailer() {
      return mailWorks ? ( to, subject, body ) -> sent.add( new String[] { to, subject, body } ) : null;
    }
    @Override public String dashboardLink( String path ) { return "https://bi.example/pentaho/api/repos/:public:Sales.xboard/xboard.view"; }
  }

  final AtomicLong now = new AtomicLong( 1_800_000_000_000L );
  Fake p;
  Path dir;
  EmbedGrants grants;
  EmbedState state;
  EmbedResource r;

  @BeforeEach
  void setUp() throws Exception {
    dir = Files.createTempDirectory( "grants" );
    p = new Fake();
    p.user = "admin";
    p.admin = true;
    grants = new EmbedGrants( () -> dir.resolve( EmbedGrants.FILE ), () -> dir.resolve( EmbedGrants.PEPPER ) );
    state = new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) );
    r = new EmbedResource( p, state, new EmbedKeys( () -> dir.resolve( EmbedKeys.FILE ), now::get ), now::get, null, grants );
  }

  // ---- helpers

  EmbedGrantReplies replies() throws Exception {
    java.lang.reflect.Field f = EmbedResource.class.getDeclaredField( "grantReplies" );
    f.setAccessible( true );
    return (EmbedGrantReplies) f.get( r );
  }

  String grant( String body ) throws Exception {
    EmbedResource.Reply reply = replies().saveReply( null, body );
    assertEquals( 200, reply.status, reply.text() );
    JsonNode gs = Json.parse( reply.text() ).path( "grants" );
    return gs.get( gs.size() - 1 ).path( "id" ).asText();
  }

  String grant() throws Exception {
    return grant( "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST + "\"],\"maxHours\":4,\"days\":30}" );
  }

  String key( String gid ) throws Exception {
    EmbedResource.Reply reply = replies().newKeyReply( gid, "{\"days\":90}" );
    assertEquals( 200, reply.status, reply.text() );
    return Json.parse( reply.text() ).path( "key" ).asText();
  }

  EmbedResource.Reply issue( String key ) throws Exception {
    return replies().issueReply( "Bearer " + key, null, false, true, IP, "{\"path\":\"" + PATH + "\",\"origin\":\"" + HOST + "\"}" );
  }

  String launch( String key ) throws Exception {
    EmbedResource.Reply reply = issue( key );
    assertEquals( 200, reply.status, reply.text() );
    return Json.parse( reply.text() ).path( "token" ).asText();
  }

  String view( String key ) throws Exception {
    EmbedResource.Reply s = r.sessionReply( launch( key ), HOST, SERVER, "same-origin" );
    assertEquals( 200, s.status, s.text() );
    return Json.parse( s.text() ).path( "token" ).asText();
  }

  EmbedResource.Reply dashboard( String view ) {
    return r.dashboardReply( view, HOST, SERVER, "same-origin" );
  }

  // ---- the whole way

  @Test
  void aKeyShowsTheGrantsDashboardAsTheServiceIdentityOnly() throws Exception {
    String key = key( grant() );
    assertTrue( key.startsWith( "hxe_" ) );
    EmbedResource.Reply pdf = dashboard( view( key ) );
    assertEquals( 200, pdf.status, pdf.text() );
    assertEquals( List.of( KIOSK ), p.renderedAs );
    // the claims say where the token came from
    EmbedTokens.Claims c = r.access.check( view( key ), EmbedTokens.VIEW, HOST, SERVER, "same-origin" );
    assertEquals( KIOSK, c.sub );
    assertNotNull( c.gid );
    assertNotNull( c.akid );
  }

  @Test
  void theKeyIsShownOnceAndKeptOnlyAsAHash() throws Exception {
    String gid = grant();
    String key = key( gid );
    String file = Files.readString( dir.resolve( EmbedGrants.FILE ), StandardCharsets.UTF_8 );
    // hxe_<hex id>_<secret>: the secret is base64url and may itself hold '_', so cut after the id, not at the last '_'
    String secret = key.substring( key.indexOf( '_', EmbedGrants.PREFIX.length() ) + 1 );
    assertEquals( 43, secret.length(), key );
    assertFalse( file.contains( secret ) );
    assertFalse( replies().listReply().text().contains( secret ) );
    assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( dir.resolve( EmbedGrants.PEPPER ) ) ) );
    assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( dir.resolve( EmbedGrants.FILE ) ) ) );
  }

  // ---- who may be a grant's identity

  @Test
  void onlyAServiceIdentityThatIsntPrivilegedCanBeNamed() throws Exception {
    p.readers.add( "bob" );
    assertEquals( 400, replies().saveReply( null, "{\"identity\":\"bob\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30}" ).status, "a real person isn't a service identity" );
    p.services.add( "admin" );
    EmbedResource.Reply admin = replies().saveReply( null, "{\"identity\":\"admin\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\""
      + HOST + "\"],\"maxHours\":4,\"days\":30}" );
    assertEquals( 400, admin.status );
    assertTrue( admin.text().contains( "administrator or may publish" ) );
    p.readers.remove( KIOSK );
    assertEquals( 400, replies().saveReply( null, "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30}" ).status, "the identity must be able to read the dashboard" );
  }

  @Test
  void anIdentityThatLaterBecomesPrivilegedOrLosesTheRoleIsRefusedEverywhere() throws Exception {
    String key = key( grant() );
    String v = view( key );
    p.privileged.add( KIOSK );
    EmbedResourceTest.refused( dashboard( v ) );
    assertEquals( 403, issue( key ).status );
    p.privileged.remove( KIOSK );
    p.services.remove( KIOSK );
    EmbedResourceTest.refused( dashboard( v ) );
    assertEquals( 403, issue( key ).status );
  }

  @Test
  void aServiceIdentityCantUseAUsersOwnConsent() throws Exception {
    p.user = KIOSK;
    p.admin = false;
    EmbedResource.Reply page = r.authorizeReply( PATH, HOST, EmbedResourceTest.NONCE );
    String html = page.text();
    int at = html.indexOf( "\"consent\":\"" ) + 11;
    EmbedResource.Reply launch = r.consentReply( "{\"consent\":\"" + html.substring( at, html.indexOf( '"', at ) ) + "\",\"allow\":true}" );
    assertEquals( 200, launch.status, launch.text() );
    EmbedResourceTest.refused( r.sessionReply( Json.parse( launch.text() ).path( "token" ).asText(), HOST, SERVER, "same-origin" ) );
  }

  @Test
  void onlyAdministratorsManageGrants() throws Exception {
    String gid = grant();
    p.admin = false;
    p.user = "bob";
    assertEquals( 403, replies().listReply().status );
    assertEquals( 403, replies().saveReply( null, "{}" ).status );
    assertEquals( 403, replies().newKeyReply( gid, "{}" ).status );
    assertEquals( 403, replies().deleteReply( gid ).status );
    assertEquals( 403, replies().revokeKeyReply( gid, "000000000000" ).status );
  }

  // ---- what a key may ask for

  @Test
  void aKeyGetsNothingOutsideItsGrant() throws Exception {
    p.origins.add( OTHER );
    String key = key( grant() );
    EmbedGrantReplies g = replies();
    assertEquals( 403, g.issueReply( "Bearer " + key, null, false, true, IP, "{\"path\":\"/public/Other.xboard\",\"origin\":\"" + HOST + "\"}" ).status );
    assertEquals( 403, g.issueReply( "Bearer " + key, null, false, true, IP, "{\"fileId\":\"id-2\",\"origin\":\"" + HOST + "\"}" ).status );
    assertEquals( 403, g.issueReply( "Bearer " + key, null, false, true, IP, "{\"path\":\"" + PATH + "\",\"origin\":\"" + OTHER + "\"}" ).status,
      "a site of the server's but not of the grant" );
    // nothing lets the caller name another user
    EmbedResource.Reply ok = g.issueReply( "Bearer " + key, null, false, true, IP,
      "{\"path\":\"" + PATH + "\",\"origin\":\"" + HOST + "\",\"user\":\"alice\",\"sub\":\"alice\"}" );
    assertEquals( 200, ok.status );
    assertEquals( KIOSK, r.access.check( Json.parse( r.sessionReply( Json.parse( ok.text() ).path( "token" ).asText(), HOST, SERVER,
      "same-origin" ).text() ).path( "token" ).asText(), EmbedTokens.VIEW, HOST, SERVER, "same-origin" ).sub );
  }

  @Test
  void theKeyGoesOnlyInTheHeaderOverHttpsFromAServer() throws Exception {
    String key = key( grant() );
    EmbedGrantReplies g = replies();
    String body = "{\"path\":\"" + PATH + "\",\"origin\":\"" + HOST + "\"}";
    assertEquals( 400, g.issueReply( "Bearer " + key, null, true, true, IP, body ).status, "anything in the address" );
    assertEquals( 403, g.issueReply( "Bearer " + key, HOST, false, true, IP, body ).status, "from a browser" );
    assertEquals( 403, g.issueReply( "Bearer " + key, null, false, false, IP, body ).status, "plain http" );
    assertEquals( 200, g.issueReply( "Bearer " + key, null, false, false, "127.0.0.1", body ).status, "this computer, trying it out" );
    assertEquals( 401, g.issueReply( "Basic " + key, null, false, true, IP, body ).status );
    assertEquals( 401, g.issueReply( null, null, false, true, IP, body ).status );
  }

  @Test
  void badKeysAreRefusedTheSameWayAndThrottledPerAddress() throws Exception {
    String key = key( grant() );
    String body = "{\"path\":\"" + PATH + "\",\"origin\":\"" + HOST + "\"}";
    EmbedGrantReplies g = replies();
    String wrong = key.substring( 0, key.length() - 3 ) + ( key.endsWith( "AAA" ) ? "BBB" : "AAA" );
    for ( String bad : List.of( wrong, "hxe_nonsense", "hxe_000000000000_" + "A".repeat( 43 ) ) ) {
      EmbedResource.Reply reply = g.issueReply( "Bearer " + bad, null, false, true, "198.51.100.9", body );
      assertEquals( 401, reply.status );
      assertEquals( "{\"error\":\"" + EmbedGrantReplies.BAD_KEY + "\"}", reply.text() );
    }
    for ( int i = 3; i < EmbedGrantReplies.FAILURES_PER_MINUTE; i++ ) {
      g.issueReply( "Bearer " + wrong, null, false, true, "198.51.100.9", body );
    }
    assertEquals( 429, g.issueReply( "Bearer " + key, null, false, true, "198.51.100.9", body ).status, "even the right key, from there" );
    assertEquals( 200, g.issueReply( "Bearer " + key, null, false, true, IP, body ).status, "another address isn't held up" );
    now.addAndGet( 61_000 );
    assertEquals( 200, g.issueReply( "Bearer " + key, null, false, true, "198.51.100.9", body ).status );
  }

  @Test
  void anIpListLimitsWhereAKeyMayBeUsedFrom() throws Exception {
    String gid = grant( "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30,\"ips\":[\"203.0.113.0/24\",\"2001:db8::1\"]}" );
    String key = key( gid );
    String body = "{\"path\":\"" + PATH + "\",\"origin\":\"" + HOST + "\"}";
    assertEquals( 200, replies().issueReply( "Bearer " + key, null, false, true, "203.0.113.200", body ).status );
    assertEquals( 200, replies().issueReply( "Bearer " + key, null, false, true, "2001:db8:0:0::1", body ).status );
    assertEquals( 403, replies().issueReply( "Bearer " + key, null, false, true, "203.0.114.1", body ).status );
    assertEquals( 400, replies().saveReply( gid, "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30,\"ips\":[\"example.com\"]}" ).status, "a host name is never looked up" );
  }

  @Test
  void keyRatesAndLiveEmbeddingsAreCapped() throws Exception {
    String key = key( grant() );
    for ( int i = 0; i < EmbedGrantReplies.KEY_PER_MINUTE; i++ ) {
      assertEquals( 200, issue( key ).status );
    }
    assertEquals( 429, issue( key ).status );
  }

  // ---- revocation, rotation, expiry

  @Test
  void revokingAKeyOrDeletingTheGrantEndsItsEmbeddingsAtOnce() throws Exception {
    String gid = grant();
    String key = key( gid );
    String other = key( gid );
    String v = view( key );
    String w = view( other );
    String kid = key.substring( 4, 16 );
    assertEquals( 200, replies().revokeKeyReply( gid, kid ).status );
    EmbedResourceTest.refused( dashboard( v ) );
    assertEquals( 401, issue( key ).status );
    assertEquals( 200, dashboard( w ).status, "the grant's other key still works" );
    assertEquals( 200, replies().deleteReply( gid ).status );
    EmbedResourceTest.refused( dashboard( w ) );
    assertEquals( 401, issue( other ).status );
  }

  @Test
  void aReplacedKeyWorksForItsOverlapThenStops() throws Exception {
    String gid = grant();
    String old = key( gid );
    EmbedResource.Reply rotated = replies().newKeyReply( gid, "{\"days\":90,\"replaces\":\"" + old.substring( 4, 16 ) + "\",\"overlapDays\":2}" );
    assertEquals( 200, rotated.status, rotated.text() );
    String fresh = Json.parse( rotated.text() ).path( "key" ).asText();
    assertEquals( 200, issue( old ).status );
    now.addAndGet( 2 * EmbedGrants.DAY + 1 );
    assertEquals( 401, issue( old ).status );
    assertEquals( 200, issue( fresh ).status );
    assertEquals( 400, replies().newKeyReply( gid, "{\"replaces\":\"" + fresh.substring( 4, 16 ) + "\",\"overlapDays\":8}" ).status,
      "at most 7 days" );
  }

  @Test
  void expiredKeysAndGrantsAndTheGrantsOwnSessionCapEndThings() throws Exception {
    String gid = grant();
    String key = key( gid );
    String v = view( key );
    now.addAndGet( 4 * 3_600_000L + 1 );
    EmbedResourceTest.refused( dashboard( v ) );
    now.addAndGet( 30 * EmbedGrants.DAY );
    assertEquals( 403, issue( key ).status, "the grant expired" );
    now.addAndGet( 60 * EmbedGrants.DAY );
    assertEquals( 401, issue( key ).status, "the key expired" );
  }

  @Test
  void narrowingTheGrantOrTheSitesPerDashboardCutsExistingTokens() throws Exception {
    p.origins.add( OTHER );
    String gid = grant( "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST + "\",\"" + OTHER
      + "\"],\"maxHours\":4,\"days\":30}" );
    String v = view( key( gid ) );
    assertEquals( 200, replies().saveReply( gid, "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + OTHER
      + "\"],\"maxHours\":4,\"days\":30}" ).status );
    EmbedResourceTest.refused( dashboard( v ) );
  }

  // ---- limits of a grant's tokens (shared with CWBA-820's addresses)

  @Test
  void aGrantsTokensSharePerGrantLimits() throws Exception {
    String key = key( grant() );
    EmbedTokens.Claims c = r.access.check( view( key ), EmbedTokens.VIEW, HOST, SERVER, "same-origin" );
    for ( int i = 0; i < EmbedAccess.GRANT_REQUESTS_PER_MINUTE; i++ ) {
      assertNull( r.access.limit( c, "widget" ) );
    }
    assertEquals( "grant requests per minute", r.access.limit( c, "values" ) );
    assertEquals( "unknown kind", r.access.limit( c, "anything" ) );
    EmbedTokens.Claims own = new EmbedTokens.Claims( "k", EmbedTokens.VIEW, "alice", PATH, "id-1", HOST, 0, 1, "j", "s", 0 );
    assertNull( own.gid );
    assertNull( r.access.limit( own, "values" ), "a user's own token has no grant limits" );
  }

  @Test
  void theInteractiveViewCountsAgainstTheGrant() throws Exception {
    // CWBA-820's hooks: every interactive call is one of the grant's 600 requests a minute
    String key = key( grant() );
    String v = view( key );
    EmbedTokens.Claims c = r.access.check( v, EmbedTokens.VIEW, HOST, SERVER, "same-origin" );
    for ( int i = 0; i < EmbedAccess.GRANT_REQUESTS_PER_MINUTE; i++ ) {
      assertNull( r.grantLimit( c, "values" ) );
    }
    EmbedResource.Reply layout = r.layoutReply( v, HOST, SERVER, "same-origin" );
    assertEquals( 429, layout.status, layout.text() );
    now.addAndGet( 61_000 );
    assertNotEquals( 429, r.layoutReply( v, HOST, SERVER, "same-origin" ).status );
  }

  @Test
  void anInteractiveCallHandsBackNoRenderTurnItNeverTook() throws Exception {
    String key = key( grant() );
    EmbedTokens.Claims c = r.access.check( view( key ), EmbedTokens.VIEW, HOST, SERVER, "same-origin" );
    for ( int i = 0; i < EmbedAccess.GRANT_RENDERS_AT_ONCE; i++ ) {
      assertNull( r.grantLimit( c, "render" ) );
    }
    assertNotNull( r.grantLimit( c, "render" ) );
    r.grantDone( c, "widget" );
    r.grantDone( c, "values" );
    assertNotNull( r.grantLimit( c, "render" ), "a widget call frees no render turn" );
    r.grantDone( c, "render" );
    assertNull( r.grantLimit( c, "render" ) );
  }

  @Test
  void oneRenderServesTheGrantsEmbeddingsOfADashboard() throws Exception {
    String key = key( grant() );
    assertEquals( 200, dashboard( view( key ) ).status );
    assertEquals( 200, dashboard( view( key ) ).status );
    assertEquals( 1, p.renders );
  }

  // ---- the files

  @Test
  void aMissingPepperFailsEveryKeyClosedAndIsNeverMadeAgainByItself() throws Exception {
    String gid = grant();
    String key = key( gid );
    Files.delete( dir.resolve( EmbedGrants.PEPPER ) );
    assertEquals( 401, issue( key ).status );
    EmbedResource.Reply again = replies().newKeyReply( gid, "{}" );
    assertEquals( 400, again.status );
    assertTrue( again.text().contains( "pepper" ) );
    assertFalse( Files.exists( dir.resolve( EmbedGrants.PEPPER ) ) );
    assertTrue( Json.parse( replies().listReply().text() ).path( "pepperMissing" ).asBoolean() );
    // with every key revoked, a new key may make a new pepper
    assertEquals( 200, replies().revokeKeyReply( gid, key.substring( 4, 16 ) ).status );
    assertEquals( 200, replies().newKeyReply( gid, "{}" ).status );
  }

  @Test
  void anUnreadableGrantsFileFailsClosedAndIsntOverwritten() throws Exception {
    String key = key( grant() );
    Files.writeString( dir.resolve( EmbedGrants.FILE ), "{\"version\":1,\"grants\":{\"x\":" );
    assertEquals( 401, issue( key ).status );
    assertEquals( 409, replies().saveReply( null, "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30}" ).status );
    assertEquals( "{\"version\":1,\"grants\":{\"x\":", Files.readString( dir.resolve( EmbedGrants.FILE ) ) );
  }

  @Test
  void ipListsMatchExactlyOrByBlock() {
    assertTrue( EmbedGrants.allowedIp( List.of(), "198.51.100.1" ) );
    assertTrue( EmbedGrants.allowedIp( List.of( "10.0.0.0/8" ), "10.255.0.1" ) );
    assertFalse( EmbedGrants.allowedIp( List.of( "10.0.0.0/8" ), "11.0.0.1" ) );
    assertFalse( EmbedGrants.allowedIp( List.of( "10.0.0.1" ), "10.0.0.2" ) );
    assertFalse( EmbedGrants.allowedIp( List.of( "10.0.0.0/8" ), "::ffff:0a00:0001x" ) );
    assertNull( EmbedGrants.ipEntry( "10.0.0.0/33" ) );
    assertNull( EmbedGrants.ipEntry( "localhost" ) );
    assertEquals( "2001:db8::/32", EmbedGrants.ipEntry( "2001:DB8::/32" ) );
  }
}
