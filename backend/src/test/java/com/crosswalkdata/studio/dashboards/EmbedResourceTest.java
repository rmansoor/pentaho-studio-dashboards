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
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-715: dashboards in another site with a short-lived signed token. */
class EmbedResourceTest {

  static final String HOST = "https://portal.example.com";
  static final String OTHER = "https://evil.example.net";
  static final String SERVER = "https://helix.example.com";
  static final String PATH = "/public/Sales.xboard";
  static final String NONCE = "n0nce-n0nce-n0nce-1";

  /** A server in memory: one dashboard, users who may read it, a renderer that counts. */
  static class Fake implements EmbedResource.Platform {
    String user = "alice";
    boolean admin;
    int minutes = 10;
    int maxHours = 8;
    List<String> origins = new ArrayList<>( List.of( HOST ) );
    String fileId = "id-1";
    Set<String> readers = new HashSet<>( Set.of( "alice", "bob" ) );
    Set<String> enabled = new HashSet<>( Set.of( "alice", "bob" ) );
    int renders;
    final List<String> renderedAs = new ArrayList<>();

    @Override public String user() { return user; }
    @Override public boolean admin() { return admin; }
    @Override public int minutes() { return minutes; }
    @Override public int maxHours() { return maxHours; }
    @Override public List<String> origins() { return origins; }
    @Override public String serverOrigin() { return SERVER; }
    @Override public String[] file( String path ) {
      return PATH.equals( path ) && readers.contains( user ) ? new String[] { fileId, "Sales <b>2026</b>" } : null;
    }
    @Override public boolean canRead( String u, String path, String id ) {
      return PATH.equals( path ) && readers.contains( u ) && fileId.equals( id );
    }
    @Override public boolean enabled( String u ) { return enabled.contains( u ); }
    @Override public byte[] render( String u, String path, String id ) {
      renders++;
      renderedAs.add( u );
      return ( "%PDF for " + u ).getBytes( StandardCharsets.UTF_8 );
    }
    @Override public String asset( String name ) { return "app.js".equals( name ) ? "/* js */" : null; }
    @Override public String pathOf( String id ) { return fileId.equals( id ) ? PATH : null; }

    // the interactive view (CWBA-820): the dashboard as its user reads it, at a saved version
    EmbedLive liveView;
    String version = "v1";
    final List<String> liveAs = new ArrayList<>();

    @Override public <T> T live( String u, String path, String id, EmbedResource.Live<T> work ) throws Exception {
      if ( !canRead( u, path, id ) || liveView == null ) {
        throw new SecurityException( "not readable" );
      }
      liveAs.add( u );
      return work.run( liveView, version, "scope:" + u );
    }
  }

  final AtomicLong now = new AtomicLong( 1_800_000_000_000L );
  Fake p;
  Path dir;
  EmbedKeys keys;
  EmbedState state;
  EmbedResource r;

  @BeforeEach
  void setUp() throws Exception {
    dir = Files.createTempDirectory( "embed" );
    p = new Fake();
    keys = new EmbedKeys( () -> dir.resolve( EmbedKeys.FILE ), now::get );
    state = new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) );
    r = new EmbedResource( p, state, keys, now::get );
  }

  // ---- helpers

  String consentId() {
    EmbedResource.Reply page = r.authorizeReply( PATH, HOST, NONCE );
    assertEquals( 200, page.status, page.text() );
    String html = page.text();
    int at = html.indexOf( "\"consent\":\"" ) + 11;
    return html.substring( at, html.indexOf( '"', at ) );
  }

  String launch() {
    EmbedResource.Reply reply = r.consentReply( "{\"consent\":\"" + consentId() + "\",\"allow\":true}" );
    assertEquals( 200, reply.status, reply.text() );
    JsonNode j = Json.parse( reply.text() );
    assertEquals( NONCE, j.path( "nonce" ).asText() );
    assertEquals( HOST, j.path( "origin" ).asText() );
    return j.path( "token" ).asText();
  }

  EmbedResource.Reply session( String token ) {
    return r.sessionReply( token, HOST, SERVER, "same-origin" );
  }

  String view() {
    EmbedResource.Reply s = session( launch() );
    assertEquals( 200, s.status, s.text() );
    return Json.parse( s.text() ).path( "token" ).asText();
  }

  EmbedResource.Reply dashboard( String token ) {
    return r.dashboardReply( token, HOST, SERVER, "same-origin" );
  }

  static void refused( EmbedResource.Reply reply ) {
    assertEquals( 401, reply.status, reply.text() );
    // every refusal looks the same: the reason is only in the audit log
    // (with a correlation id that points the administrator to the audit line)
    assertTrue( reply.text().matches( "\\{\"error\":\"" + java.util.regex.Pattern.quote( EmbedResource.REFUSED ) + "\",\"id\":\"[0-9a-f]{12}\"\\}" ),
      reply.text() );
  }

  // ---- the whole way

  @Test
  void aUserAllowsASiteAndTheSiteShowsTheDashboardAsThatUser() {
    String v = view();
    EmbedResource.Reply pdf = dashboard( v );
    assertEquals( 200, pdf.status );
    assertEquals( "application/pdf", pdf.type );
    assertEquals( "%PDF for alice", pdf.text() );
    assertEquals( List.of( "alice" ), p.renderedAs );
    assertEquals( "no-store", pdf.headers.get( "Cache-Control" ) );
    assertEquals( "no-referrer", pdf.headers.get( "Referrer-Policy" ) );
  }

  @Test
  void theConsentPageCantBeFramedAndEscapesWhatItShows() {
    EmbedResource.Reply page = r.authorizeReply( PATH, HOST, NONCE );
    String csp = page.headers.get( "Content-Security-Policy" );
    assertTrue( csp.contains( "frame-ancestors 'none'" ), csp );
    assertTrue( csp.contains( "script-src 'nonce-" ), csp );
    assertFalse( csp.contains( "unsafe-inline" ), csp );
    assertEquals( "DENY", page.headers.get( "X-Frame-Options" ) );
    assertEquals( "no-store", page.headers.get( "Cache-Control" ) );
    assertEquals( "no-referrer", page.headers.get( "Referrer-Policy" ) );
    assertTrue( page.text().contains( "Sales &lt;b&gt;2026&lt;/b&gt;" ) );
    assertFalse( page.text().contains( "<b>2026" ) );
    // the page issues nothing by itself: a click (a POST with the platform's CSRF token) does
    assertTrue( page.text().contains( "id=\"allow\" type=\"button\"" ) );
    assertFalse( page.text().contains( "\"token\"" ) );
  }

  @Test
  void aConsentIsAnsweredOnceAndOnlyByWhoeverSawIt() {
    String id = consentId();
    p.user = "bob";
    assertEquals( 400, r.consentReply( "{\"consent\":\"" + id + "\",\"allow\":true}" ).status );
    p.user = "alice";
    assertEquals( 200, r.consentReply( "{\"consent\":\"" + id + "\",\"allow\":true}" ).status );
    assertEquals( 400, r.consentReply( "{\"consent\":\"" + id + "\",\"allow\":true}" ).status );
    String late = consentId();
    now.addAndGet( EmbedState.CONSENT_MS + 1 );
    assertEquals( 400, r.consentReply( "{\"consent\":\"" + late + "\",\"allow\":true}" ).status );
  }

  @Test
  void declinedGivesNoTokenButTheNonce() {
    JsonNode j = Json.parse( r.consentReply( "{\"consent\":\"" + consentId() + "\",\"allow\":false}" ).text() );
    assertTrue( j.path( "denied" ).asBoolean() );
    assertEquals( NONCE, j.path( "nonce" ).asText() );
    assertTrue( j.path( "token" ).isMissingNode() );
  }

  @Test
  void theAuthorizePageRefusesUnlistedSitesBadNoncesOtherFilesAndWhenOff() {
    assertEquals( 403, r.authorizeReply( PATH, OTHER, NONCE ).status );
    assertEquals( 403, r.authorizeReply( PATH, HOST + ".evil.net", NONCE ).status );
    assertEquals( 403, r.authorizeReply( PATH, "https://*.example.com", NONCE ).status );
    assertEquals( 400, r.authorizeReply( PATH, HOST, "short" ).status );
    assertEquals( 400, r.authorizeReply( PATH, HOST, null ).status );
    assertEquals( 404, r.authorizeReply( "/public/Other.xboard", HOST, NONCE ).status );
    assertEquals( 404, r.authorizeReply( "/public/Sales.xview", HOST, NONCE ).status );
    p.user = "carol"; // can't read it
    assertEquals( 404, r.authorizeReply( PATH, HOST, NONCE ).status );
    p.user = null;
    assertEquals( 401, r.authorizeReply( PATH, HOST, NONCE ).status );
    p.user = "alice";
    p.minutes = 0;
    assertEquals( 404, r.authorizeReply( PATH, HOST, NONCE ).status );
  }

  // ---- refusals the story names

  @Test
  void anExpiredTokenIsRefused() {
    String l = launch();
    now.addAndGet( EmbedTokens.LAUNCH_MS + 1 );
    refused( session( l ) );
    String v = view();
    now.addAndGet( 10 * 60_000L + 1 );
    refused( dashboard( v ) );
    refused( r.refreshReply( v, HOST, SERVER, "same-origin" ) );
  }

  @Test
  void aTokenForAnotherDashboardIsRefused() throws Exception {
    String v = view();
    // the claims name the dashboard; changing them breaks the signature
    String[] parts = v.split( "\\." );
    String claims = new String( Base64.getUrlDecoder().decode( parts[ 0 ] ), StandardCharsets.UTF_8 ).replace( PATH, "/public/Other.xboard" );
    String forged = Base64.getUrlEncoder().withoutPadding().encodeToString( claims.getBytes( StandardCharsets.UTF_8 ) ) + "." + parts[ 1 ];
    refused( dashboard( forged ) );
    // the same path, but the file was replaced by another one
    p.fileId = "id-2";
    refused( dashboard( v ) );
    assertEquals( 0, p.renders );
  }

  @Test
  void aTokenUsedFromAnUnlistedOriginIsRefused() {
    String v = view();
    // the frame's parent isn't the site the token was issued for
    refused( r.dashboardReply( v, OTHER, SERVER, "same-origin" ) );
    refused( r.dashboardReply( v, null, SERVER, "same-origin" ) );
    // not from this server's own embed page
    refused( r.dashboardReply( v, HOST, OTHER, "same-origin" ) );
    refused( r.dashboardReply( v, HOST, null, "same-origin" ) );
    refused( r.dashboardReply( v, HOST, SERVER, "cross-site" ) );
    // the site was taken off the list after the token was issued
    p.origins.clear();
    p.origins.add( "https://intranet.example.com" );
    refused( dashboard( v ) );
    assertEquals( 0, p.renders );
  }

  @Test
  void aLaunchTokenWorksOnceAndIsNoViewToken() {
    String l = launch();
    assertEquals( 200, session( l ).status );
    refused( session( l ) );
    refused( dashboard( l ) );
    String v = view();
    refused( session( v ) );
  }

  @Test
  void refreshAfterRevokeIsRefused() throws Exception {
    String v = view();
    p.user = "alice";
    assertEquals( 200, r.revokeReply( "{}" ).status );
    refused( r.refreshReply( v, HOST, SERVER, "same-origin" ) );
    refused( dashboard( v ) );
    // a new consent afterwards works again
    now.addAndGet( 1 );
    assertEquals( 200, dashboard( view() ).status );
    // and the revocation survives a restart
    EmbedState again = new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) );
    refused( new EmbedResource( p, again, keys, now::get ).dashboardReply( v, HOST, SERVER, "same-origin" ) );
  }

  @Test
  void theStatusSaysWhichSitesMayShowDashboards() {
    JsonNode j = Json.parse( r.statusReply().text() );
    assertTrue( j.path( "enabled" ).asBoolean() );
    assertEquals( HOST, j.path( "origins" ).path( 0 ).asText() );
    assertEquals( 8, j.path( "hours" ).asInt() );
    p.minutes = 0;
    j = Json.parse( r.statusReply().text() );
    assertFalse( j.path( "enabled" ).asBoolean() );
    assertEquals( 0, j.path( "origins" ).size() );
    p.user = null;
    assertEquals( 401, r.statusReply().status );
  }

  @Test
  void onlyAdministratorsRevokeOtherUsers() {
    assertEquals( 403, r.revokeReply( "{\"user\":\"bob\"}" ).status );
    p.admin = true;
    assertEquals( 200, r.revokeReply( "{\"user\":\"bob\"}" ).status );
  }

  @Test
  void aDisabledUsersTokensAreRefused() {
    String v = view();
    p.enabled.remove( "alice" );
    refused( dashboard( v ) );
    refused( r.refreshReply( v, HOST, SERVER, "same-origin" ) );
  }

  @Test
  void removingTheUsersPermissionStopsTheToken() {
    String v = view();
    p.readers.remove( "alice" );
    refused( dashboard( v ) );
    assertEquals( 0, p.renders );
  }

  @Test
  void turningTheFeatureOffStopsEveryToken() {
    String v = view();
    p.minutes = 0;
    refused( dashboard( v ) );
    assertEquals( 404, r.viewReply().status );
    assertEquals( 404, r.assetReply( "app.js", "text/javascript" ).status );
  }

  @Test
  void refreshesStopAtTheAbsoluteLimit() {
    p.maxHours = 1;
    String v = view();
    for ( int i = 0; i < 5; i++ ) {
      now.addAndGet( 9 * 60_000L );
      EmbedResource.Reply next = r.refreshReply( v, HOST, SERVER, "same-origin" );
      assertEquals( 200, next.status, next.text() );
      v = Json.parse( next.text() ).path( "token" ).asText();
    }
    now.addAndGet( 9 * 60_000L ); // 54 min: the last token ends at the hour
    EmbedResource.Reply last = r.refreshReply( v, HOST, SERVER, "same-origin" );
    assertEquals( 200, last.status );
    assertTrue( Json.parse( last.text() ).path( "expiresIn" ).asLong() <= 6 * 60 );
    now.addAndGet( 6 * 60_000L + 1 );
    refused( r.refreshReply( Json.parse( last.text() ).path( "token" ).asText(), HOST, SERVER, "same-origin" ) );
  }

  @Test
  void aTokenIsNeverAcceptedFromALongerOrEmptyGuess() {
    refused( dashboard( null ) );
    refused( dashboard( "" ) );
    refused( dashboard( "a.b" ) );
    refused( dashboard( "x".repeat( 5000 ) ) );
    refused( dashboard( view() + "x" ) );
  }

  // ---- renders cost CPU

  @Test
  void eachEmbeddingsRenderIsKeptAMinute() {
    String v = view();
    assertEquals( 200, dashboard( v ).status );
    assertEquals( 200, dashboard( v ).status );
    assertEquals( 1, p.renders );
    now.addAndGet( 60_001 );
    assertEquals( 200, dashboard( v ).status );
    assertEquals( 2, p.renders );
  }

  @Test
  void rendersAreCappedPerMinuteAndAtOnce() {
    state = new EmbedState( now::get, new EmbedState.Limits( 30, 20, 6, 2, 0, 1 << 20 ), () -> dir.resolve( EmbedState.REVOCATIONS ) );
    r = new EmbedResource( p, state, keys, now::get );
    String v = view();
    for ( int i = 0; i < 6; i++ ) {
      assertEquals( 200, dashboard( v ).status );
    }
    EmbedResource.Reply busy = dashboard( v );
    assertEquals( 429, busy.status );
    assertEquals( "60", busy.headers.get( "Retry-After" ) );
    assertEquals( 6, p.renders );
    assertNull( state.startRender( "bob", "s1" ) );
    assertNull( state.startRender( "bob", "s2" ) );
    assertEquals( "at once", state.startRender( "bob", "s3" ) );
    state.done( "bob" );
    assertNull( state.startRender( "bob", "s3" ) );
  }

  @Test
  void tokensPerUserAreLimited() {
    // at most 20 embeddings alive at once
    for ( int i = 0; i < 20; i++ ) {
      launch();
    }
    assertEquals( 429, r.consentReply( "{\"consent\":\"" + consentId() + "\",\"allow\":true}" ).status );
    // and 30 tokens an hour, also when the earlier ones have ended
    for ( int i = 0; i < 9; i++ ) {
      now.addAndGet( EmbedTokens.LAUNCH_MS + 1 );
      launch();
    }
    now.addAndGet( EmbedTokens.LAUNCH_MS + 1 );
    assertEquals( 429, r.consentReply( "{\"consent\":\"" + consentId() + "\",\"allow\":true}" ).status );
    now.addAndGet( 3_600_000L );
    launch();
  }

  // ---- the view page

  @Test
  void theViewMayBeFramedOnlyByTheListedSites() {
    p.origins.add( "https://intranet.example.com" );
    EmbedResource.Reply v = r.viewReply();
    String csp = v.headers.get( "Content-Security-Policy" );
    assertTrue( csp.endsWith( "frame-ancestors " + HOST + " https://intranet.example.com" ), csp );
    assertTrue( csp.contains( "script-src 'self'" ) && !csp.contains( "unsafe" ), csp );
    assertTrue( v.text().contains( "<script src=\"app.js\">" ) );
    assertFalse( v.text().contains( "<script>" ) );
    p.origins.clear();
    assertTrue( r.viewReply().headers.get( "Content-Security-Policy" ).endsWith( "frame-ancestors 'none'" ) );
    assertEquals( 404, r.assetReply( "../settings.xml", "text/plain" ).status );
  }

  // ---- keys

  @Test
  void theKeyFileIsMadeOnFirstUseForTheServerOnly() throws Exception {
    assertNotNull( keys.ring() );
    Path f = dir.resolve( EmbedKeys.FILE );
    assertTrue( Files.exists( f ) );
    try {
      assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( f ) ) );
    } catch ( UnsupportedOperationException e ) {
      // not POSIX
    }
    try ( var files = Files.list( dir ) ) {
      assertEquals( 1, files.count(), "no temporary file is left behind" );
    }
  }

  @Test
  void anUnreadableKeyFileStopsEverythingAndIsLeftAsItIs() throws Exception {
    String v = view();
    Path f = dir.resolve( EmbedKeys.FILE );
    Files.writeString( f, "{not json" );
    Files.setLastModifiedTime( f, java.nio.file.attribute.FileTime.fromMillis( now.get() + 5000 ) );
    assertNull( keys.ring() );
    refused( dashboard( v ) );
    assertEquals( 503, r.consentReply( "{\"consent\":\"" + consentId() + "\",\"allow\":true}" ).status );
    assertEquals( "{not json", Files.readString( f ) );
  }

  @Test
  void aRotationKeepsTheLastKeyAndRetiresTheOneBefore() {
    String v = view();
    keys.rotate();
    assertEquals( 200, dashboard( v ).status, "the previous key still verifies" );
    keys.rotate();
    refused( dashboard( v ) );
    assertEquals( 200, dashboard( view() ).status );
  }

  @Test
  void theKeyRotatesItselfAfterThirtyDays() {
    String kid = keys.ring().current.kid;
    now.addAndGet( 29L * 24 * 3600 * 1000 );
    assertEquals( kid, keys.ring().current.kid );
    now.addAndGet( 2L * 24 * 3600 * 1000 );
    assertNotEquals( kid, keys.ring().current.kid );
    assertEquals( kid, keys.ring().previous.kid );
  }

  @Test
  void onlyAdministratorsRotate() {
    assertEquals( 403, r.rotateReply().status );
    p.admin = true;
    assertEquals( 200, r.rotateReply().status );
  }

  @Test
  void anUnreadableRevocationsFileRefusesEveryToken() throws Exception {
    String v = view();
    Files.writeString( dir.resolve( EmbedState.REVOCATIONS ), "[]" );
    EmbedState broken = new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) );
    refused( new EmbedResource( p, broken, keys, now::get ).dashboardReply( v, HOST, SERVER, "same-origin" ) );
  }
}
