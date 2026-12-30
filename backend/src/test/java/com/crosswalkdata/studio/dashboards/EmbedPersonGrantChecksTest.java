/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crosswalkdata.studio.dashboards.EmbedGrantsTest.IP;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.SERVER;

/**
 * CWBA-836 step 2: a grant for a named person is used only while the person's approval holds, only by a person
 * (never a service identity, an administrator or a publisher, and enabled), and a role it can't have ends it for good.
 */
class EmbedPersonGrantChecksTest {

  static final String ANA = "ana";
  static final String GID = "aaaaaaaaaaaa";

  EmbedGrantsTest t;

  @BeforeEach
  void setUp() throws Exception {
    t = new EmbedGrantsTest();
    t.setUp();
    t.p.readers.add( ANA );
    t.p.enabled.add( ANA );
  }

  long now() {
    return t.now.get();
  }

  /** A person grant for ana, saved as requested (the administrator's dialog that makes one is step 3). */
  void requested() throws Exception {
    EmbedGrants.Grant g = new EmbedGrants.Grant( GID, ANA, List.of( new EmbedGrants.Dashboard( t.p.fileId, PATH ) ), List.of( HOST ), 4,
      now() + 30 * EmbedGrants.DAY, List.of( IP ), "admin", now(), Map.of() );
    t.grants.write( t.grants.request( t.grants.read(), g, now() ) );
  }

  void approved() throws Exception {
    requested();
    t.grants.write( t.grants.approve( t.grants.read(), GID, ANA, Map.of( t.p.fileId, 1L ), now() ) );
  }

  EmbedGrants.Standing standing() {
    return t.grants.standing( t.grants.read().grants().get( GID ), now() );
  }

  // ---- nothing before the approval

  @Test
  void aRequestedGrantCantHaveKeys() throws Exception {
    requested();
    EmbedResource.Reply reply = t.replies().newKeyReply( GID, "{\"days\":90}" );
    assertEquals( 400, reply.status );
    assertTrue( reply.text().contains( "hasn't approved" ), reply.text() );
    assertTrue( t.grants.read().grants().get( GID ).keys().isEmpty() );
  }

  @Test
  void anApprovedGrantWorksTheWholeWayAsThePerson() throws Exception {
    approved();
    String key = t.key( GID );
    EmbedResource.Reply pdf = t.dashboard( t.view( key ) );
    assertEquals( 200, pdf.status, pdf.text() );
    assertEquals( List.of( ANA ), t.p.renderedAs );
  }

  @Test
  void aKeyWrittenIntoARequestedGrantByHandIsRefused() throws Exception {
    // keys made while approved, then the approval taken away in the file: the key no longer issues, its tokens stop
    approved();
    String key = t.key( GID );
    String view = t.view( key );
    String file = Files.readString( t.dir.resolve( EmbedGrants.FILE ) );
    Files.writeString( t.dir.resolve( EmbedGrants.FILE ), file.replaceAll( "\"mac\":\"[^\"]+\"", "\"mac\":\"AAAA\"" ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
    assertEquals( 403, t.issue( key ).status );
    EmbedResourceTest.refused( t.dashboard( view ) );
    EmbedTokens.Refused why = assertThrows( EmbedTokens.Refused.class,
      () -> t.r.access.check( view, EmbedTokens.VIEW, HOST, SERVER, "same-origin" ) );
    assertEquals( "grant not approved by the person", why.getMessage() );
  }

  @Test
  void aGrantWidenedAfterTheApprovalStopsUntilApprovedAgain() throws Exception {
    approved();
    String key = t.key( GID );
    EmbedGrants.Settings s = t.grants.read();
    EmbedGrants.Grant g = s.grants().get( GID );
    // another site added by hand, approval kept
    t.grants.write( s.with( new EmbedGrants.Grant( g.id(), g.identity(), g.dashboards(), List.of( HOST, "https://other.example.net" ),
      g.maxHours(), g.expires(), g.ips(), g.createdBy(), g.created(), g.keys(), g.person() ) ) );
    assertEquals( 403, t.issue( key ).status );
  }

  @Test
  void anAdministratorWideningAnApprovedGrantStopsItsKeysAndLiveTokensAtOnce() throws Exception {
    // CWBA-836 step 3 review: the save drops the keys, and every use needs the key on the grant and the approval
    approved();
    String key = t.key( GID );
    String view = t.view( key );
    assertEquals( 200, t.dashboard( view ).status );
    EmbedResource.Reply saved = t.replies().saveReply( GID, "{\"kind\":\"person\",\"identity\":\"" + ANA + "\",\"dashboards\":[\""
      + PATH + "\"],\"origins\":[\"" + HOST + "\"],\"maxHours\":4,\"days\":30,\"ips\":[\"" + IP + "\",\"203.0.113.99\"]}" );
    assertEquals( 200, saved.status, saved.text() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing() );
    assertTrue( t.grants.read().grants().get( GID ).keys().isEmpty() );
    assertEquals( 401, t.issue( key ).status, "the old key is gone: unknown key" );
    EmbedResourceTest.refused( t.dashboard( view ) );
    EmbedTokens.Refused why = assertThrows( EmbedTokens.Refused.class,
      () -> t.r.access.check( view, EmbedTokens.VIEW, HOST, SERVER, "same-origin" ) );
    assertEquals( "API key revoked, replaced or expired", why.getMessage() );
  }

  // ---- a person, and only a person

  @Test
  void gainingAPrivilegedRoleEndsTheGrantForGood() throws Exception {
    approved();
    String key = t.key( GID );
    String view = t.view( key );
    t.p.privileged.add( ANA );
    EmbedResourceTest.refused( t.dashboard( view ) );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
    EmbedGrants.Grant g = t.grants.read().grants().get( GID );
    assertEquals( "the person is an administrator or may publish", g.person().endedReason() );
    assertTrue( g.keys().isEmpty(), "its keys went at once" );

    // losing the role again doesn't bring it back
    t.p.privileged.remove( ANA );
    assertEquals( 401, t.issue( key ).status );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
  }

  @Test
  void aPrivilegedRoleSeenAtIssueEndsItToo() throws Exception {
    approved();
    String key = t.key( GID );
    t.p.privileged.add( ANA );
    EmbedResource.Reply reply = t.issue( key );
    assertEquals( 403, reply.status );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
  }

  @Test
  void theServiceIdentityRoleEndsAPersonGrant() throws Exception {
    approved();
    String key = t.key( GID );
    t.p.services.add( ANA );
    assertEquals( 403, t.issue( key ).status );
    assertEquals( "the person holds the Service Identity role", t.grants.read().grants().get( GID ).person().endedReason() );
  }

  @Test
  void aDisabledPersonsGrantEnds() throws Exception {
    approved();
    String key = t.key( GID );
    String view = t.view( key );
    t.p.enabled.remove( ANA );
    EmbedResourceTest.refused( t.dashboard( view ) );
    assertEquals( EmbedGrants.Standing.ENDED, standing() );
    t.p.enabled.add( ANA );
    assertEquals( 401, t.issue( key ).status, "enabled again, it stays ended" );
  }

  @Test
  void losingReadAccessRefusesThatDashboardButDoesntEndTheGrant() throws Exception {
    approved();
    String key = t.key( GID );
    t.p.readers.remove( ANA );
    assertEquals( 403, t.issue( key ).status );
    assertEquals( EmbedGrants.Standing.APPROVED, standing() );
    t.p.readers.add( ANA );
    assertEquals( 200, t.issue( key ).status );
  }

  @Test
  void aServiceGrantIsntEndedByTheseChecks() throws Exception {
    String gid = t.grant();
    String key = t.key( gid );
    t.p.privileged.add( EmbedGrantsTest.KIOSK );
    assertEquals( 403, t.issue( key ).status );
    t.p.privileged.remove( EmbedGrantsTest.KIOSK );
    assertEquals( 200, t.issue( key ).status, "a service grant comes back when the role goes, as before" );
  }

  // ---- the administrator's list

  @Test
  void theListSaysWhyAPersonGrantCantBeUsed() throws Exception {
    approved();
    t.p.privileged.add( ANA );
    JsonNode row = Json.parse( t.replies().listReply().text() ).path( "grants" ).get( 0 );
    assertEquals( "the person is an administrator or may publish", row.path( "identityProblem" ).asText() );
    assertNotNull( row );
  }
}
