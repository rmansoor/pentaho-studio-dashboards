/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;

/** CWBA-836 step 3: an administrator asks a named person for a grant, and sees where it stands. */
class EmbedPersonRequestsTest {

  static final String ALICE = "alice";
  static final String TWO_IPS = "[\"203.0.113.7\",\"203.0.113.8\"]";

  final AtomicLong now = new AtomicLong( 1_800_000_000_000L );
  EmbedGrantsTest.Fake p;
  Path dir;
  EmbedGrants grants;
  EmbedResource r;

  @BeforeEach
  void setUp() throws Exception {
    dir = Files.createTempDirectory( "person-requests" );
    p = new EmbedGrantsTest.Fake();
    p.user = "admin";
    p.admin = true;
    p.enabled.add( "carol" ); // enabled, can't read the dashboard
    p.readers.add( "dave" );  // can read it, disabled
    grants = new EmbedGrants( () -> dir.resolve( EmbedGrants.FILE ), () -> dir.resolve( EmbedGrants.PEPPER ) );
    EmbedState state = new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) );
    r = new EmbedResource( p, state, new EmbedKeys( () -> dir.resolve( EmbedKeys.FILE ), now::get ), now::get, null, grants );
  }

  EmbedGrantReplies replies() throws Exception {
    java.lang.reflect.Field f = EmbedResource.class.getDeclaredField( "grantReplies" );
    f.setAccessible( true );
    return (EmbedGrantReplies) f.get( r );
  }

  static String body( String kind, String who, String ips, int days ) {
    return "{" + ( kind == null ? "" : "\"kind\":\"" + kind + "\"," ) + "\"identity\":\"" + who + "\",\"dashboards\":[\""
      + PATH + "\"],\"origins\":[\"" + HOST + "\"],\"maxHours\":4,\"days\":" + days + ",\"ips\":" + ips + "}";
  }

  static String request( String who ) {
    return body( "person", who, TWO_IPS, 30 );
  }

  EmbedResource.Reply save( String gid, String body ) throws Exception {
    return replies().saveReply( gid, body );
  }

  /** Saves and answers the new or changed grant's row. */
  JsonNode saved( String gid, String body ) throws Exception {
    EmbedResource.Reply reply = save( gid, body );
    assertEquals( 200, reply.status, reply.text() );
    JsonNode rows = Json.parse( reply.text() ).path( "grants" );
    if ( gid == null ) {
      return rows.get( rows.size() - 1 );
    }
    for ( JsonNode row : rows ) {
      if ( gid.equals( row.path( "id" ).asText() ) ) {
        return row;
      }
    }
    throw new AssertionError( "no grant " + gid );
  }

  JsonNode row( String gid ) throws Exception {
    for ( JsonNode row : Json.parse( replies().listReply().text() ).path( "grants" ) ) {
      if ( gid.equals( row.path( "id" ).asText() ) ) {
        return row;
      }
    }
    return null;
  }

  void approve( String gid ) throws Exception {
    grants.write( grants.approve( grants.read(), gid, ALICE, Map.of( p.fileId, 1L ), now.get() ) );
  }

  @Test
  void aRequestWaitsForThePersonWithNoKeys() throws Exception {
    JsonNode g = saved( null, request( ALICE ) );
    assertEquals( "person", g.path( "kind" ).asText() );
    assertEquals( ALICE, g.path( "identity" ).asText() );
    JsonNode person = g.path( "person" );
    assertEquals( "requested", person.path( "standing" ).asText() );
    assertEquals( now.get(), person.path( "requested" ).asLong() );
    assertEquals( now.get() + EmbedGrants.REQUEST_DAYS * EmbedGrants.DAY, person.path( "lapses" ).asLong() );
    assertTrue( person.path( "approved" ).isNull() );
    assertEquals( 0, g.path( "keys" ).size() );
    EmbedResource.Reply key = replies().newKeyReply( g.path( "id" ).asText(), "{\"days\":90}" );
    assertEquals( 400, key.status );
    assertTrue( key.text().contains( "hasn't approved" ), key.text() );
  }

  @Test
  void aServiceGrantStaysAsItWas() throws Exception {
    JsonNode g = saved( null, body( null, EmbedGrantsTest.KIOSK, "[]", 30 ) );
    assertEquals( "service", g.path( "kind" ).asText() );
    assertTrue( g.path( "person" ).isMissingNode() );
  }

  @Test
  void theServerRefusesARequestItCantGrant() throws Exception {
    String[][] refused = {
      { EmbedGrantsTest.KIOSK, "Service Identity role" },
      { "admin", "administrator or may publish" },
      { "dave", "no enabled user" },
      { "carol", "can't read the dashboard" },
      { "", "Name the person" },
    };
    for ( String[] r : refused ) {
      EmbedResource.Reply reply = save( null, request( r[ 0 ] ) );
      assertEquals( 400, reply.status, r[ 0 ] );
      assertTrue( reply.text().contains( r[ 1 ] ), r[ 0 ] + ": " + reply.text() );
    }
    EmbedResource.Reply noIps = save( null, body( "person", ALICE, "[]", 30 ) );
    assertEquals( 400, noIps.status );
    assertTrue( noIps.text().contains( "addresses" ), noIps.text() );
    assertEquals( 400, save( null, body( "robot", ALICE, TWO_IPS, 30 ) ).status );
    assertEquals( 0, Json.parse( replies().listReply().text() ).path( "grants" ).size(), "nothing saved" );
  }

  @Test
  void aPersonHasAtMostTwentyRequestsWaiting() throws Exception {
    for ( int i = 0; i < EmbedGrants.MAX_PENDING_PER_PERSON; i++ ) {
      saved( null, request( ALICE ) );
    }
    EmbedResource.Reply more = save( null, request( ALICE ) );
    assertEquals( 400, more.status );
    assertTrue( more.text().contains( "already has 20 requests waiting" ), more.text() );
    saved( null, request( "bob" ) );
  }

  @Test
  void aGrantKeepsItsKind() throws Exception {
    String person = saved( null, request( ALICE ) ).path( "id" ).asText();
    String service = saved( null, body( null, EmbedGrantsTest.KIOSK, "[]", 30 ) ).path( "id" ).asText();
    assertEquals( 400, save( person, body( "service", ALICE, TWO_IPS, 30 ) ).status );
    assertEquals( 400, save( service, body( "person", EmbedGrantsTest.KIOSK, TWO_IPS, 30 ) ).status );
    // without a kind, a change keeps the grant's own
    assertEquals( "person", saved( person, body( null, ALICE, TWO_IPS, 30 ) ).path( "kind" ).asText() );
  }

  @Test
  void narrowingAnApprovedGrantKeepsItsApprovalAndKeys() throws Exception {
    String gid = saved( null, request( ALICE ) ).path( "id" ).asText();
    approve( gid );
    assertEquals( "approved", row( gid ).path( "person" ).path( "standing" ).asText() );
    assertEquals( now.get(), row( gid ).path( "person" ).path( "approved" ).asLong() );
    assertEquals( 200, replies().newKeyReply( gid, "{\"days\":90}" ).status );

    // a day later, one address fewer and an end no later than approved
    now.addAndGet( EmbedGrants.DAY );
    JsonNode g = saved( gid, body( "person", ALICE, "[\"203.0.113.7\"]", 29 ) );
    assertEquals( "approved", g.path( "person" ).path( "standing" ).asText() );
    assertEquals( 1, g.path( "keys" ).size() );
  }

  @Test
  void wideningAnApprovedGrantAsksThePersonAgainAndDropsItsKeys() throws Exception {
    String gid = saved( null, request( ALICE ) ).path( "id" ).asText();
    approve( gid );
    assertEquals( 200, replies().newKeyReply( gid, "{\"days\":90}" ).status );

    JsonNode g = saved( gid, body( "person", ALICE, "[\"203.0.113.7\",\"203.0.113.8\",\"203.0.113.9\"]", 30 ) );
    assertEquals( "requested", g.path( "person" ).path( "standing" ).asText() );
    assertEquals( 0, g.path( "keys" ).size() );

    // a later end is wider too
    approve( gid );
    now.addAndGet( EmbedGrants.DAY );
    assertEquals( "requested", saved( gid, body( "person", ALICE, TWO_IPS, 30 ) ).path( "person" ).path( "standing" ).asText() );
  }

  @Test
  void aDeclinedEndedOrLapsedGrantCantBeChanged() throws Exception {
    String declined = saved( null, request( ALICE ) ).path( "id" ).asText();
    grants.write( grants.decline( grants.read(), declined, ALICE, now.get() ) );
    String ended = saved( null, request( ALICE ) ).path( "id" ).asText();
    grants.write( grants.end( grants.read(), ended, "ended by the person", now.get() ) );
    for ( String gid : new String[] { declined, ended } ) {
      EmbedResource.Reply reply = save( gid, request( ALICE ) );
      assertEquals( 409, reply.status, reply.text() );
      assertTrue( reply.text().contains( "new grant" ), reply.text() );
    }
    assertEquals( "declined", row( declined ).path( "person" ).path( "standing" ).asText() );
    JsonNode end = row( ended ).path( "person" );
    assertEquals( "ended", end.path( "standing" ).asText() );
    assertEquals( now.get(), end.path( "ended" ).asLong() );
    assertEquals( "ended by the person", end.path( "endedReason" ).asText() );

    String lapsing = saved( null, request( ALICE ) ).path( "id" ).asText();
    now.addAndGet( ( EmbedGrants.REQUEST_DAYS + 1 ) * EmbedGrants.DAY );
    assertEquals( "lapsed", row( lapsing ).path( "person" ).path( "standing" ).asText() );
    assertEquals( 409, save( lapsing, request( ALICE ) ).status );
  }

  @Test
  void aSaveDropsTheRequestsThatLapsed() throws Exception {
    String lapsing = saved( null, request( ALICE ) ).path( "id" ).asText();
    now.addAndGet( ( EmbedGrants.REQUEST_DAYS + 1 ) * EmbedGrants.DAY );
    assertTrue( row( lapsing ) != null, "listed as lapsed until the next save" );
    saved( null, request( "bob" ) );
    assertFalse( row( lapsing ) != null, "gone with the next save" );
  }
}
