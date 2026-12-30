/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-836 step 1: a grant for a named person, kept with the CWBA-819 grants. It does nothing until the person
 * approves it; an approval holds only while it verifies and the grant stays within what was approved.
 */
class EmbedPersonGrantsTest {

  static final long DAY = EmbedGrants.DAY;
  static final String ANA = "ana";
  static final String SITE = "https://portal.example.net";
  static final String OTHER_SITE = "https://other.example.net";
  static final String IP = "203.0.113.7";

  long now = 1_800_000_000_000L;
  Path dir;
  EmbedGrants grants;

  @BeforeEach
  void setUp() throws Exception {
    dir = Files.createTempDirectory( "person-grants" );
    grants = new EmbedGrants( () -> dir.resolve( EmbedGrants.FILE ), () -> dir.resolve( EmbedGrants.PEPPER ) );
  }

  static EmbedGrants.Grant grant( String id, String person, List<String> fileIds, List<String> origins, int hours, long expires,
                                  List<String> ips ) {
    return new EmbedGrants.Grant( id, person, fileIds.stream().map( f -> new EmbedGrants.Dashboard( f, "/public/" + f ) ).toList(),
      origins, hours, expires, ips, "admin", 1_800_000_000_000L, Map.of() );
  }

  EmbedGrants.Grant sales() {
    return grant( "aaaaaaaaaaaa", ANA, List.of( "f-sales", "f-ops" ), List.of( SITE ), 8, now + 90 * DAY, List.of( IP ) );
  }

  EmbedGrants.Settings requested() throws Exception {
    return grants.request( EmbedGrants.Settings.NONE, sales(), now );
  }

  EmbedGrants.Settings approved() throws Exception {
    return grants.approve( requested(), "aaaaaaaaaaaa", ANA, Map.of( "f-sales", 111L, "f-ops", 222L ), now );
  }

  EmbedGrants.Settings saveAndRead( EmbedGrants.Settings s ) throws Exception {
    grants.write( s );
    return grants.read();
  }

  EmbedGrants.Standing standing( EmbedGrants.Settings s ) {
    return grants.standing( s.grants().get( "aaaaaaaaaaaa" ), now );
  }

  // ---- the file

  @Test
  void aServiceGrantFromBeforeIsReadAsItWas() throws Exception {
    Files.writeString( dir.resolve( EmbedGrants.FILE ), "{\"version\":1,\"grants\":{\"bbbbbbbbbbbb\":{\"identity\":\"kiosk\","
      + "\"dashboards\":[{\"fileId\":\"f1\",\"path\":\"/public/a.xboard\"}],\"origins\":[\"" + SITE + "\"],\"maxHours\":8,"
      + "\"expires\":1900000000000,\"ips\":[],\"createdBy\":\"admin\",\"created\":1,\"keys\":{}}}}", StandardCharsets.UTF_8 );
    EmbedGrants.Settings s = grants.read();
    assertFalse( s.broken() );
    EmbedGrants.Grant g = s.grants().get( "bbbbbbbbbbbb" );
    assertFalse( g.forPerson() );
    assertEquals( EmbedGrants.Standing.SERVICE, grants.standing( g, now ) );
    assertFalse( EmbedGrants.json( s ).path( "grants" ).path( "bbbbbbbbbbbb" ).has( "kind" ), "a service grant is saved as before" );
  }

  @Test
  void aPersonGrantKeepsEverythingThroughASave() throws Exception {
    EmbedGrants.Settings back = saveAndRead( approved() );
    EmbedGrants.Grant g = back.grants().get( "aaaaaaaaaaaa" );
    assertTrue( g.forPerson() );
    assertEquals( EmbedGrants.State.APPROVED, g.person().state() );
    assertEquals( Map.of( "f-sales", 111L, "f-ops", 222L ), g.person().approval().modified() );
    assertEquals( List.of( "f-ops", "f-sales" ), g.person().approval().scope().fileIds() );
    assertEquals( EmbedGrants.Standing.APPROVED, grants.standing( g, now ) );
  }

  @Test
  void aFileThatDoesntMakeSenseMeansNoGrantWorks() throws Exception {
    ObjectNode good = EmbedGrants.json( approved() );
    for ( String bad : List.of(
      good.toString().replace( "\"kind\":\"person\"", "\"kind\":\"robot\"" ),
      good.toString().replace( "\"state\":\"approved\"", "\"state\":\"maybe\"" ),
      // an approval on a grant that isn't approved
      good.toString().replace( "\"state\":\"approved\"", "\"state\":\"requested\"" ),
      // approved without an approval
      EmbedGrants.json( requested() ).toString().replace( "\"state\":\"requested\"", "\"state\":\"approved\"" ),
      // a person part on a grant that says it is a service grant
      good.toString().replace( "\"kind\":\"person\",", "" ) ) ) {
      Files.writeString( dir.resolve( EmbedGrants.FILE ), bad, StandardCharsets.UTF_8 );
      assertTrue( grants.read().broken(), bad );
    }
  }

  // ---- asking

  @Test
  void aRequestWaitsWithNoKeys() throws Exception {
    EmbedGrants.Settings s = requested();
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( s ) );
    assertTrue( s.grants().get( "aaaaaaaaaaaa" ).keys().isEmpty() );
  }

  @Test
  void aRequestNeedsTheCallerAddresses() {
    EmbedGrants.Grant noIps = grant( "aaaaaaaaaaaa", ANA, List.of( "f-sales" ), List.of( SITE ), 8, now + DAY, List.of() );
    EmbedGrants.Invalid e = assertThrows( EmbedGrants.Invalid.class, () -> grants.request( EmbedGrants.Settings.NONE, noIps, now ) );
    assertTrue( e.getMessage().contains( "addresses" ) );
  }

  @Test
  void aPersonCanHaveAtMostTwentyRequestsWaiting() throws Exception {
    EmbedGrants.Settings s = EmbedGrants.Settings.NONE;
    for ( int i = 0; i < EmbedGrants.MAX_PENDING_PER_PERSON; i++ ) {
      s = grants.request( s, grant( String.format( "%012x", i ), ANA, List.of( "f" ), List.of( SITE ), 8, now + DAY, List.of( IP ) ), now );
    }
    EmbedGrants.Settings full = s;
    EmbedGrants.Invalid e = assertThrows( EmbedGrants.Invalid.class, () -> grants.request( full,
      grant( "ffffffffffff", ANA, List.of( "f" ), List.of( SITE ), 8, now + DAY, List.of( IP ) ), now ) );
    assertTrue( e.getMessage().contains( "20 requests waiting" ) );

    // another person isn't affected; changing one that already waits is fine
    grants.request( full, grant( "ffffffffffff", "bo", List.of( "f" ), List.of( SITE ), 8, now + DAY, List.of( IP ) ), now );
    grants.request( full, grant( String.format( "%012x", 3 ), ANA, List.of( "g" ), List.of( SITE ), 8, now + DAY, List.of( IP ) ), now );

    // a declined one no longer counts
    EmbedGrants.Settings one = grants.decline( full, String.format( "%012x", 0 ), ANA, now );
    grants.request( one, grant( "ffffffffffff", ANA, List.of( "f" ), List.of( SITE ), 8, now + DAY, List.of( IP ) ), now );
  }

  @Test
  void aRequestNobodyAnswersLapsesAndGoesWithTheNextSave() throws Exception {
    EmbedGrants.Settings s = requested();
    now += EmbedGrants.REQUEST_DAYS * DAY + 1;
    assertEquals( EmbedGrants.Standing.LAPSED, standing( s ) );
    assertEquals( 0, grants.pending( s, ANA, now ) );
    EmbedGrants.Settings lapsed = s;
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( lapsed, "aaaaaaaaaaaa", ANA, Map.of(), now ) );
    assertTrue( s.withoutLapsed( now ).grants().isEmpty() );
  }

  // ---- approving

  @Test
  void onlyThePersonNamedMayApprove() throws Exception {
    EmbedGrants.Settings s = requested();
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( s, "aaaaaaaaaaaa", "admin", Map.of(), now ) );
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( s, "bbbbbbbbbbbb", ANA, Map.of(), now ) );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( grants.approve( s, "aaaaaaaaaaaa", ANA, Map.of(), now ) ) );
  }

  @Test
  void anApprovalCantBeApprovedAgainOrDeclinedAfterwards() throws Exception {
    EmbedGrants.Settings s = approved();
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( s, "aaaaaaaaaaaa", ANA, Map.of(), now ) );
    assertThrows( EmbedGrants.Invalid.class, () -> grants.decline( s, "aaaaaaaaaaaa", ANA, now ) );
  }

  @Test
  void anApprovalWrittenOrChangedByHandIsARequestAgain() throws Exception {
    grants.write( approved() );
    Path f = dir.resolve( EmbedGrants.FILE );
    String good = Files.readString( f );

    // another site added to what was approved, in both the grant and the approval: the mac no longer matches
    Files.writeString( f, good.replace( "\"origins\":[\"" + SITE + "\"]", "\"origins\":[\"" + SITE + "\",\"" + OTHER_SITE + "\"]" ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( grants.read() ) );

    // a made-up mac
    Files.writeString( f, good.replaceAll( "\"mac\":\"[^\"]+\"", "\"mac\":\"AAAA\"" ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( grants.read() ) );

    // the same approval moved to another grant id
    Files.writeString( f, good.replace( "aaaaaaaaaaaa", "cccccccccccc" ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, grants.standing( grants.read().grants().get( "cccccccccccc" ), now ) );

    Files.writeString( f, good );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( grants.read() ) );
  }

  /** A same-size rewrite with the same file time (a quick hand edit) is read again, not served from the cache. */
  @Test
  void aSameSizeEditInTheSameInstantIsNotMissed() throws Exception {
    grants.write( approved() );
    Path f = dir.resolve( EmbedGrants.FILE );
    java.nio.file.attribute.FileTime t = Files.getLastModifiedTime( f );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( grants.read() ) );
    Files.writeString( f, Files.readString( f ).replace( "aaaaaaaaaaaa", "cccccccccccc" ) );
    Files.setLastModifiedTime( f, t ); // same size, same time
    assertTrue( grants.read().grants().containsKey( "cccccccccccc" ) );
  }

  @Test
  void widerThanApprovedIsARequestAgainNarrowerIsNot() throws Exception {
    EmbedGrants.Settings s = approved();
    EmbedGrants.Grant g = s.grants().get( "aaaaaaaaaaaa" );
    EmbedGrants.Person p = g.person();
    java.util.function.Function<EmbedGrants.Grant, EmbedGrants.Standing> as = x -> grants.standing( x.with( p ), now );

    // narrower: fewer dashboards, fewer sites, shorter sessions, an earlier end
    assertEquals( EmbedGrants.Standing.APPROVED,
      as.apply( grant( g.id(), ANA, List.of( "f-sales" ), List.of( SITE ), 4, now + 30 * DAY, List.of( IP ) ) ) );

    // wider, one thing at a time
    for ( EmbedGrants.Grant wider : List.of(
      grant( g.id(), ANA, List.of( "f-sales", "f-ops", "f-hr" ), List.of( SITE ), 8, now + 90 * DAY, List.of( IP ) ),
      grant( g.id(), ANA, List.of( "f-sales", "f-ops" ), List.of( SITE, OTHER_SITE ), 8, now + 90 * DAY, List.of( IP ) ),
      grant( g.id(), ANA, List.of( "f-sales", "f-ops" ), List.of( SITE ), 9, now + 90 * DAY, List.of( IP ) ),
      grant( g.id(), ANA, List.of( "f-sales", "f-ops" ), List.of( SITE ), 8, now + 91 * DAY, List.of( IP ) ),
      grant( g.id(), ANA, List.of( "f-sales", "f-ops" ), List.of( SITE ), 8, now + 90 * DAY, List.of( IP, "198.51.100.0/24" ) ),
      grant( g.id(), ANA, List.of( "f-sales", "f-ops" ), List.of( SITE ), 8, now + 90 * DAY, List.of() ),
      grant( g.id(), "bo", List.of( "f-sales", "f-ops" ), List.of( SITE ), 8, now + 90 * DAY, List.of( IP ) ) ) ) {
      assertEquals( EmbedGrants.Standing.REQUESTED, as.apply( wider ), wider.toString() );
    }
  }

  @Test
  void withoutThePepperNoApprovalHoldsAndNoneIsMadeAgainByItself() throws Exception {
    EmbedGrants.Settings s = approved();
    Files.delete( dir.resolve( EmbedGrants.PEPPER ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( s ) );

    // approving another one would make a new pepper and hide why the first stopped working: refused
    EmbedGrants.Settings more = grants.request( s, grant( "dddddddddddd", ANA, List.of( "f" ), List.of( SITE ), 8, now + DAY,
      List.of( IP ) ), now );
    EmbedGrants.Invalid e = assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( more, "dddddddddddd", ANA, Map.of(), now ) );
    assertTrue( e.getMessage().contains( EmbedGrants.PEPPER ) );
    assertFalse( Files.exists( dir.resolve( EmbedGrants.PEPPER ) ) );
  }

  @Test
  void aPersonNameOutsideAsciiStillVerifies() throws Exception {
    EmbedGrants.Grant g = grant( "aaaaaaaaaaaa", "Zoë", List.of( "f" ), List.of( SITE ), 8, now + DAY, List.of( IP ) );
    EmbedGrants.Settings s = grants.approve( grants.request( EmbedGrants.Settings.NONE, g, now ), "aaaaaaaaaaaa", "Zoë", Map.of(), now );
    EmbedGrants.Settings back = saveAndRead( s );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( back ) );
    // and a look-alike name doesn't
    Files.writeString( dir.resolve( EmbedGrants.FILE ), Files.readString( dir.resolve( EmbedGrants.FILE ) ).replace( "Zoë", "Zoe" ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( grants.read() ) );
  }

  // ---- ending

  @Test
  void endingTakesTheKeysAtOnceAndIsForGood() throws Exception {
    EmbedGrants.Settings s = approved();
    EmbedGrants.NewKey k = grants.newKey( s, "aaaaaaaaaaaa", 30, null, 0, now );
    assertEquals( 1, k.settings().grants().get( "aaaaaaaaaaaa" ).keys().size() );

    EmbedGrants.Settings ended = grants.end( k.settings(), "aaaaaaaaaaaa", "ended by the person", now );
    EmbedGrants.Grant g = ended.grants().get( "aaaaaaaaaaaa" );
    assertTrue( g.keys().isEmpty() );
    assertNull( g.person().approval() );
    assertEquals( "ended by the person", g.person().endedReason() );
    assertEquals( EmbedGrants.Standing.ENDED, standing( saveAndRead( ended ) ) );
    assertSame( ended, grants.end( ended, "aaaaaaaaaaaa", "again", now ), "ending again changes nothing" );
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( ended, "aaaaaaaaaaaa", ANA, Map.of(), now ) );
  }

  @Test
  void declinedStaysDeclined() throws Exception {
    EmbedGrants.Settings s = grants.decline( requested(), "aaaaaaaaaaaa", ANA, now );
    assertEquals( EmbedGrants.Standing.DECLINED, standing( saveAndRead( s ) ) );
    assertThrows( EmbedGrants.Invalid.class, () -> grants.approve( s, "aaaaaaaaaaaa", ANA, Map.of(), now ) );
  }

  @Test
  void theApprovalMacIsMadeOverWhatWasApprovedNotTheKeys() throws Exception {
    EmbedGrants.Settings s = approved();
    EmbedGrants.Approval a = s.grants().get( "aaaaaaaaaaaa" ).person().approval();
    assertEquals( a.mac(), java.util.Base64.getEncoder().encodeToString( EmbedGrants.approvalMac( grants.pepper(), "aaaaaaaaaaaa", a ) ) );
    // under its own label: the same pepper's API key hash of the same text differs
    assertFalse( java.util.Arrays.equals( EmbedGrants.approvalMac( grants.pepper(), "aaaaaaaaaaaa", a ),
      EmbedGrants.hash( grants.pepper(), a.mac() ) ) );
  }
}
