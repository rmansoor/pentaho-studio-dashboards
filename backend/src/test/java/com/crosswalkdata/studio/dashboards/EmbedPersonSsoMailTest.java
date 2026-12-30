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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crosswalkdata.studio.dashboards.EmbedGrantsTest.IP;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;

/** CWBA-836 step 4b: approving with a fresh single sign-on sign-in, the mails, and the administrator's reminder. */
class EmbedPersonSsoMailTest {

  static final String ANA = "ana";
  static final String GID = "aaaaaaaaaaaa";
  static final String PAGE = "/pentaho/api/repos/:public:Sales.xboard/xboard.view";
  static final String FRESH = "/pentaho/oauth2/authorization/kc?reauth=1";

  EmbedGrantsTest t;

  @BeforeEach
  void setUp() throws Exception {
    t = new EmbedGrantsTest();
    t.setUp();
    t.p.readers.add( ANA );
    t.p.enabled.add( ANA );
    t.p.emails.put( ANA, "ana@example.com" );
    EmbedPersonReplies.Tries.SHARED.clear();
  }

  long now() {
    return t.now.get();
  }

  void requested() throws Exception {
    EmbedGrants.Grant g = new EmbedGrants.Grant( GID, ANA, List.of( new EmbedGrants.Dashboard( t.p.fileId, PATH ) ), List.of( HOST ), 4,
      now() + 30 * EmbedGrants.DAY, List.of( IP ), "admin", now(), Map.of() );
    t.grants.write( t.grants.request( t.grants.read(), g, now() ) );
  }

  void asAna() {
    t.p.user = ANA;
    t.p.admin = false;
  }

  void asAdmin() {
    t.p.user = "admin";
    t.p.admin = true;
  }

  EmbedPersonReplies replies() {
    return t.r.personReplies();
  }

  JsonNode mineReply() {
    EmbedResource.Reply reply = replies().mineReply();
    assertEquals( 200, reply.status, reply.text() );
    return Json.parse( reply.text() );
  }

  EmbedResource.Reply approveSso() {
    String seen = mineReply().path( "grants" ).get( 0 ).path( "seen" ).asText();
    return replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"page\":\"" + PAGE + "\"}" );
  }

  EmbedGrants.Standing standing() {
    return t.grants.standing( t.grants.read().grants().get( GID ), now() );
  }

  void sso( long signedInAt ) {
    t.p.singleSignOn = true;
    t.p.signedInAt = signedInAt;
    t.p.freshSignIn = FRESH;
  }

  // ---- single sign-on

  @Test
  void theListSaysHowApprovingSignsInAgain() throws Exception {
    requested();
    asAna();
    assertEquals( "password", mineReply().path( "signIn" ).asText() );
    t.p.singleSignOn = true;
    assertEquals( "sso", mineReply().path( "signIn" ).asText() );
  }

  @Test
  void aSignInInTheLastFiveMinutesApprovesWithoutAPassword() throws Exception {
    requested();
    asAna();
    sso( now() - 4 * 60_000L );
    EmbedResource.Reply reply = approveSso();
    assertEquals( 200, reply.status, reply.text() );
    assertEquals( EmbedGrants.Standing.APPROVED, standing() );
  }

  @Test
  void anOlderSignInAsksForAFreshOneThatComesBack() throws Exception {
    requested();
    asAna();
    sso( now() - 6 * 60_000L );
    EmbedResource.Reply reply = approveSso();
    assertEquals( 403, reply.status );
    JsonNode body = Json.parse( reply.text() );
    assertEquals( EmbedPersonReplies.SSO_SIGN_IN_AGAIN, body.path( "error" ).asText() );
    assertEquals( FRESH + "&return=" + PAGE, body.path( "signInAgain" ).asText() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  @Test
  void anUnknownOrOddSignInTimeIsNeverFresh() throws Exception {
    requested();
    asAna();
    for ( long at : new long[] { 0, now() + 2 * 60_000L } ) {
      sso( at );
      EmbedResource.Reply reply = approveSso();
      assertEquals( 403, reply.status, "signed in at " + at );
      assertTrue( Json.parse( reply.text() ).has( "signInAgain" ) );
    }
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
    assertEquals( 0, EmbedResource.ServerPlatform.parseTime( null ) );
    assertEquals( 0, EmbedResource.ServerPlatform.parseTime( "soon" ) );
    assertEquals( 0, EmbedResource.ServerPlatform.parseTime( "-5" ) );
    assertEquals( 0, EmbedResource.ServerPlatform.parseTime( 1_800_000_000_000L ) );
    assertEquals( 1_800_000_000_000L, EmbedResource.ServerPlatform.parseTime( "1800000000000" ) );
  }

  @Test
  void withoutAFreshSignInAddressTheOldMessageStays() throws Exception {
    requested();
    asAna();
    sso( 0 );
    t.p.freshSignIn = null;
    EmbedResource.Reply reply = approveSso();
    assertEquals( 403, reply.status );
    assertEquals( EmbedPersonReplies.SSO_MESSAGE, Json.parse( reply.text() ).path( "error" ).asText() );
  }

  @Test
  void aPasswordDoesntStandInForAFreshSignIn() throws Exception {
    requested();
    asAna();
    sso( now() - 60 * 60_000L );
    t.p.passwords.put( ANA, "pw" );
    String seen = mineReply().path( "grants" ).get( 0 ).path( "seen" ).asText();
    EmbedResource.Reply reply = replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"pw\"}" );
    assertEquals( 403, reply.status );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
  }

  // ---- mail

  EmbedResource.Reply adminSaves( String gid, String ips ) throws Exception {
    asAdmin();
    return t.replies().saveReply( gid, "{\"kind\":\"person\",\"identity\":\"" + ANA + "\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\""
      + HOST + "\"],\"maxHours\":4,\"days\":30,\"ips\":" + ips + "}" );
  }

  @Test
  void aRequestMailsThePersonWithoutAnythingThatApproves() throws Exception {
    EmbedResource.Reply saved = adminSaves( null, "[\"" + IP + "\"]" );
    assertEquals( 200, saved.status, saved.text() );
    assertEquals( 1, t.p.sent.size() );
    String[] m = t.p.sent.get( 0 );
    assertEquals( "ana@example.com", m[ 0 ] );
    assertEquals( "Approve showing your dashboards on other sites?", m[ 1 ] );
    assertTrue( m[ 2 ].contains( "admin asked you" ), m[ 2 ] );
    assertTrue( m[ 2 ].contains( HOST ), m[ 2 ] );
    assertTrue( m[ 2 ].contains( PATH ), m[ 2 ] );
    assertTrue( m[ 2 ].contains( "https://bi.example/pentaho/api/repos/:public:Sales.xboard/xboard.view" ), m[ 2 ] );
    assertTrue( m[ 2 ].contains( "This mail can't approve anything." ), m[ 2 ] );
    for ( String never : List.of( "hxe_", "/approve", "embed/mine", "token" ) ) {
      assertFalse( m[ 2 ].contains( never ), never );
    }
  }

  @Test
  void aChangeMailsOnlyWhenItNeedsApprovingAgain() throws Exception {
    adminSaves( null, "[\"" + IP + "\",\"203.0.113.8\"]" );
    String gid = t.grants.read().grants().keySet().iterator().next();
    t.grants.write( t.grants.approve( t.grants.read(), gid, ANA, Map.of( t.p.fileId, 1L ), now() ) );
    t.p.sent.clear();
    assertEquals( 200, adminSaves( gid, "[\"" + IP + "\"]" ).status );
    assertTrue( t.p.sent.isEmpty(), "narrowed: the approval stays, no mail" );
    assertEquals( 200, adminSaves( gid, "[\"" + IP + "\",\"203.0.113.9\"]" ).status );
    assertEquals( 1, t.p.sent.size() );
    assertEquals( "A grant to show your dashboards changed: please look at it again", t.p.sent.get( 0 )[ 1 ] );
  }

  @Test
  void noAddressOrNoMailSettingsMeansNoMail() throws Exception {
    t.p.emails.clear();
    assertEquals( 200, adminSaves( null, "[\"" + IP + "\"]" ).status );
    t.p.emails.put( ANA, "ana@example.com" );
    t.p.mailWorks = false;
    assertEquals( 200, adminSaves( null, "[\"" + IP + "\"]" ).status );
    assertTrue( t.p.sent.isEmpty() );
  }

  @Test
  void approvingMailsThePerson() throws Exception {
    requested();
    asAna();
    t.p.passwords.put( ANA, "pw" );
    String seen = mineReply().path( "grants" ).get( 0 ).path( "seen" ).asText();
    assertEquals( 200, replies().approveReply( GID, "{\"seen\":\"" + seen + "\",\"password\":\"pw\"}" ).status );
    assertEquals( 1, t.p.sent.size() );
    assertEquals( "You approved showing your dashboards on other sites", t.p.sent.get( 0 )[ 1 ] );
    assertTrue( t.p.sent.get( 0 )[ 2 ].contains( "If you didn't approve this, end it now" ) );
  }

  @Test
  void aServiceGrantMailsNoOne() throws Exception {
    asAdmin();
    assertEquals( 200, t.replies().saveReply( null, "{\"identity\":\"kiosk\",\"dashboards\":[\"" + PATH + "\"],\"origins\":[\"" + HOST
      + "\"],\"maxHours\":4,\"days\":30}" ).status );
    assertTrue( t.p.sent.isEmpty() );
  }

  // ---- the administrator's reminder

  @Test
  void theAdministratorSeesAGrantEndingWithinTenDays() throws Exception {
    requested();
    t.grants.write( t.grants.approve( t.grants.read(), GID, ANA, Map.of( t.p.fileId, 1L ), now() ) );
    asAdmin();
    JsonNode row = Json.parse( t.replies().listReply().text() ).path( "grants" ).get( 0 ).path( "person" );
    assertFalse( row.path( "endsSoon" ).asBoolean() );
    t.now.addAndGet( 21 * EmbedGrants.DAY );
    row = Json.parse( t.replies().listReply().text() ).path( "grants" ).get( 0 ).path( "person" );
    assertTrue( row.path( "endsSoon" ).asBoolean() );
  }
}
