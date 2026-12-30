/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crosswalkdata.studio.dashboards.EmbedGrantsTest.IP;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.SERVER;

/** CWBA-836 step 4: the person approves, declines or ends a grant asked for them. */
class EmbedPersonPageTest {

  static final String ANA = "ana";
  static final String BEN = "ben";
  static final String GID = "aaaaaaaaaaaa";
  static final String SECRET = "correct horse battery";

  EmbedGrantsTest t;

  @BeforeEach
  void setUp() throws Exception {
    t = new EmbedGrantsTest();
    t.setUp();
    for ( String u : List.of( ANA, BEN ) ) {
      t.p.readers.add( u );
      t.p.enabled.add( u );
    }
    t.p.passwords.put( ANA, SECRET );
    EmbedPersonReplies.Tries.SHARED.clear();
  }

  long now() {
    return t.now.get();
  }

  /** A request for {@code who}, as the administrator's dialog saves it. */
  void requested( String gid, String who, List<String> origins ) throws Exception {
    EmbedGrants.Grant g = new EmbedGrants.Grant( gid, who, List.of( new EmbedGrants.Dashboard( t.p.fileId, PATH ) ), origins, 4,
      now() + 30 * EmbedGrants.DAY, List.of( IP ), "admin", now(), Map.of() );
    t.grants.write( t.grants.request( t.grants.read(), g, now() ) );
  }

  void requested() throws Exception {
    requested( GID, ANA, List.of( HOST ) );
  }

  /** Signs in as {@code who}. */
  void as( String who ) {
    t.p.user = who;
    t.p.admin = false;
  }

  EmbedPersonReplies replies() {
    return t.r.personReplies();
  }

  JsonNode mine() {
    EmbedResource.Reply reply = replies().mineReply();
    assertEquals( 200, reply.status, reply.text() );
    return Json.parse( reply.text() ).path( "grants" );
  }

  String seen() {
    return mine().get( 0 ).path( "seen" ).asText();
  }

  EmbedResource.Reply approve( String password ) {
    return replies().approveReply( GID, "{\"seen\":\"" + seen() + "\",\"password\":\"" + password + "\"}" );
  }

  EmbedGrants.Standing standing() {
    return t.grants.standing( t.grants.read().grants().get( GID ), now() );
  }

  // ---- the list

  @Test
  void thePersonSeesOnlyTheirOwnRequestsWithWhatTheyWouldAllow() throws Exception {
    requested();
    requested( "bbbbbbbbbbbb", BEN, List.of( HOST ) );
    as( ANA );
    JsonNode rows = mine();
    assertEquals( 1, rows.size() );
    JsonNode g = rows.get( 0 );
    assertEquals( GID, g.path( "id" ).asText() );
    assertEquals( "requested", g.path( "standing" ).asText() );
    assertEquals( "admin", g.path( "requestedBy" ).asText() );
    assertEquals( now() + 14 * EmbedGrants.DAY, g.path( "lapses" ).asLong() );
    assertEquals( PATH, g.path( "dashboards" ).get( 0 ).path( "path" ).asText() );
    assertEquals( HOST, g.path( "sites" ).get( 0 ).path( "origin" ).asText() );
    assertEquals( List.of( IP ), List.of( g.path( "ips" ).get( 0 ).asText() ) );
    assertFalse( g.path( "seen" ).asText().isEmpty() );
    assertEquals( 401, signedOut().mineReply().status );
  }

  EmbedPersonReplies signedOut() {
    t.p.user = null;
    return replies();
  }

  @Test
  void aLookAlikeHostIsAlsoShownInItsAsciiForm() {
    Map<String, Object> site = EmbedPersonReplies.site( "https://xn--bcher-kva.example:8443" );
    assertEquals( "bücher.example", site.get( "host" ) );
    assertEquals( "xn--bcher-kva.example", site.get( "ascii" ) );
    assertNull( EmbedPersonReplies.site( "https://portal.example.com" ).get( "ascii" ) );
  }

  // ---- approving

  @Test
  void approvingNeedsThePasswordAndSignsWhatWasShown() throws Exception {
    requested();
    as( ANA );
    EmbedResource.Reply reply = approve( SECRET );
    assertEquals( 200, reply.status, reply.text() );
    assertFalse( reply.text().contains( SECRET ), "the password is never answered back" );
    assertEquals( EmbedGrants.Standing.APPROVED, standing() );
    EmbedGrants.Approval a = t.grants.read().grants().get( GID ).person().approval();
    assertEquals( Map.of( t.p.fileId, t.p.modified ), a.modified() );
    assertEquals( "approved", mine().get( 0 ).path( "standing" ).asText() );
    // and now the administrator can make keys, which work as ana
    as( "admin" );
    t.p.admin = true;
    String key = t.key( GID );
    assertEquals( 200, t.dashboard( t.view( key ) ).status );
  }

  @Test
  void aWrongPasswordIsRefusedAndFiveBlockApprovingForFifteenMinutes() throws Exception {
    requested();
    as( ANA );
    for ( int i = 1; i < EmbedPersonReplies.MAX_TRIES; i++ ) {
      EmbedResource.Reply wrong = approve( "nope" );
      assertEquals( 403, wrong.status );
      assertEquals( "The password isn't right.", Json.parse( wrong.text() ).path( "error" ).asText() );
    }
    EmbedResource.Reply fifth = approve( "nope" );
    assertTrue( fifth.text().contains( "blocked for 15 minutes" ), fifth.text() );
    assertEquals( 429, approve( SECRET ).status, "blocked even with the right password" );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
    // only ana is blocked
    requested( "bbbbbbbbbbbb", BEN, List.of( HOST ) );
    as( BEN );
    assertEquals( 403, replies().approveReply( "bbbbbbbbbbbb", "{\"seen\":\"" + mine().get( 0 ).path( "seen" ).asText()
      + "\",\"password\":\"x\"}" ).status );
    as( ANA );
    t.now.addAndGet( 15 * 60_000L );
    assertEquals( 200, approve( SECRET ).status );
  }

  @Test
  void noPasswordIsAskedFor() throws Exception {
    requested();
    as( ANA );
    EmbedResource.Reply reply = replies().approveReply( GID, "{\"seen\":\"" + seen() + "\"}" );
    assertEquals( 400, reply.status );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  @Test
  void onlyThePersonNamedCanApprove() throws Exception {
    requested();
    as( ANA );
    String seen = seen();
    t.p.passwords.put( BEN, "bens" );
    as( BEN );
    assertEquals( 409, replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"bens\"}" ).status );
    as( "admin" );
    t.p.admin = true;
    t.p.passwords.put( "admin", "admins" );
    assertEquals( 409, replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"admins\"}" ).status,
      "an administrator can't approve for the person" );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  @Test
  void aRequestChangedAfterItWasShownIsRefused() throws Exception {
    requested();
    as( ANA );
    String seen = seen();
    // the administrator adds a site meanwhile
    EmbedGrants.Settings s = t.grants.read();
    EmbedGrants.Grant g = s.grants().get( GID );
    t.grants.write( t.grants.request( s, new EmbedGrants.Grant( g.id(), g.identity(), g.dashboards(),
      List.of( HOST, "https://other.example.net" ), g.maxHours(), g.expires(), g.ips(), g.createdBy(), g.created(), g.keys() ), now() ) );
    EmbedResource.Reply reply = replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"" + SECRET + "\"}" );
    assertEquals( 409, reply.status );
    assertTrue( reply.text().contains( "changed after you opened it" ), reply.text() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  @Test
  void aSingleSignOnAccountCantApproveYetButCanDecline() throws Exception {
    requested();
    as( ANA );
    t.p.singleSignOn = true;
    EmbedResource.Reply reply = approve( "anything" );
    assertEquals( 403, reply.status );
    assertEquals( EmbedPersonReplies.SSO_MESSAGE, Json.parse( reply.text() ).path( "error" ).asText() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
    assertEquals( 200, replies().declineReply( GID ).status );
    assertEquals( EmbedGrants.Standing.DECLINED, standing() );
  }

  @Test
  void helixSsoSessionsAreRecognisedByTheirDetails() {
    // helix-sso signs in with a plain user name and password token, naming the provider in the details
    org.springframework.security.authentication.UsernamePasswordAuthenticationToken sso =
      org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated( ANA, null, List.of() );
    sso.setDetails( Map.of( EmbedResource.ServerPlatform.SSO_REGISTRATION_DETAIL, "keycloak" ) );
    assertTrue( EmbedResource.ServerPlatform.singleSignOn( sso ) );
    org.springframework.security.authentication.UsernamePasswordAuthenticationToken form =
      org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated( ANA, null, List.of() );
    assertFalse( EmbedResource.ServerPlatform.singleSignOn( form ) );
    form.setDetails( Map.of( "remoteAddress", "203.0.113.7" ) );
    assertFalse( EmbedResource.ServerPlatform.singleSignOn( form ) );
  }

  @Test
  void aPersonWhoMayPublishCantApproveAndTheRequestEnds() throws Exception {
    requested();
    as( ANA );
    t.p.privileged.add( ANA );
    EmbedResource.Reply reply = approve( SECRET );
    assertEquals( 403, reply.status );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
  }

  @Test
  void aDashboardThePersonCantOpenAnyMoreStopsTheApproval() throws Exception {
    requested();
    as( ANA );
    String seen = seen();
    t.p.readers.remove( ANA );
    EmbedResource.Reply reply = replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"" + SECRET + "\"}" );
    assertEquals( 409, reply.status );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  // ---- declining and ending

  @Test
  void endingAnApprovedGrantStopsItsKeysAndLiveTokensAtOnce() throws Exception {
    requested();
    as( ANA );
    assertEquals( 200, approve( SECRET ).status );
    as( "admin" );
    t.p.admin = true;
    String key = t.key( GID );
    String view = t.view( key );
    as( ANA );
    assertEquals( 200, replies().endReply( GID ).status );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
    assertEquals( EmbedPersonReplies.ENDED_BY_PERSON, t.grants.read().grants().get( GID ).person().endedReason() );
    assertTrue( t.grants.read().grants().get( GID ).keys().isEmpty() );
    assertEquals( 401, t.issue( key ).status );
    assertThrows( EmbedTokens.Refused.class, () -> t.r.access.check( view, EmbedTokens.VIEW, HOST, SERVER, "same-origin" ) );
    assertEquals( 409, replies().endReply( GID ).status, "ending twice says it already ended" );
    assertEquals( "ended", mine().get( 0 ).path( "standing" ).asText(), "an ended grant stays on the page for a while" );
    t.now.addAndGet( 31 * EmbedGrants.DAY );
    assertEquals( 0, mine().size() );
  }

  @Test
  void someoneElsesGrantCantBeDeclinedOrEnded() throws Exception {
    requested();
    as( BEN );
    assertEquals( 409, replies().declineReply( GID ).status );
    assertEquals( 404, replies().endReply( GID ).status );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  @Test
  void stopAllEndsThePersonsGrantsButNoOneElses() throws Exception {
    requested();
    requested( "bbbbbbbbbbbb", BEN, List.of( HOST ) );
    requested( "cccccccccccc", ANA, List.of( HOST ) );
    as( ANA );
    assertEquals( 200, replies().approveReply( "cccccccccccc", "{\"seen\":\"" + mine().get( 1 ).path( "seen" ).asText()
      + "\",\"password\":\"" + SECRET + "\"}" ).status );
    EmbedResource.Reply reply = t.r.revokeReply( "{}" );
    assertEquals( 200, reply.status, reply.text() );
    assertEquals( 2, Json.parse( reply.text() ).path( "grantsEnded" ).asInt() );
    Map<String, EmbedGrants.Grant> all = t.grants.read().grants();
    assertEquals( EmbedGrants.State.ENDED, all.get( GID ).person().state() );
    assertEquals( EmbedGrants.State.ENDED, all.get( "cccccccccccc" ).person().state() );
    assertEquals( EmbedPersonReplies.STOPPED_BY_PERSON, all.get( GID ).person().endedReason() );
    assertEquals( EmbedGrants.State.REQUESTED, all.get( "bbbbbbbbbbbb" ).person().state() );
    // an administrator stopping ben's says so
    as( "admin" );
    t.p.admin = true;
    assertEquals( 200, t.r.revokeReply( "{\"user\":\"" + BEN + "\"}" ).status );
    assertEquals( EmbedPersonReplies.STOPPED_BY_ADMIN, t.grants.read().grants().get( "bbbbbbbbbbbb" ).person().endedReason() );
  }

  @Test
  void aGrantEndingWithinTenDaysSaysSo() throws Exception {
    requested();
    as( ANA );
    assertEquals( 200, approve( SECRET ).status );
    assertFalse( mine().get( 0 ).path( "endsSoon" ).asBoolean() );
    t.now.addAndGet( 21 * EmbedGrants.DAY );
    assertTrue( mine().get( 0 ).path( "endsSoon" ).asBoolean() );
  }
}
