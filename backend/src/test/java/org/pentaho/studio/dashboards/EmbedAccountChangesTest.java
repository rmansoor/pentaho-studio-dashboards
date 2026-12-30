/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.studio.dashboards;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.platform.api.engine.security.userroledao.IUserAccountListener.AccountChange;
import org.pentaho.platform.api.engine.security.userroledao.IUserAccountListener.Change;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.pentaho.studio.dashboards.EmbedGrantsTest.IP;
import static org.pentaho.studio.dashboards.EmbedResourceTest.HOST;
import static org.pentaho.studio.dashboards.EmbedResourceTest.PATH;

/**
 * CWBA-836 step 2b: person grants follow changes to the person's account, and a plugin that wasn't running catches up
 * on start.
 */
class EmbedAccountChangesTest {

  static final String ANA = "ana";
  static final String BO = "bo";
  static final String GA = "aaaaaaaaaaaa";
  static final String GB = "bbbbbbbbbbbb";

  EmbedGrantsTest t;
  Path seen;
  /** The platform's count: a number, empty (never counted), or null for "can't be read". */
  final AtomicReference<OptionalLong> platform = new AtomicReference<>( OptionalLong.empty() );
  EmbedAccountChanges accounts;

  @BeforeEach
  void setUp() throws Exception {
    t = new EmbedGrantsTest();
    t.setUp();
    for ( String u : List.of( ANA, BO ) ) {
      t.p.readers.add( u );
      t.p.enabled.add( u );
    }
    seen = t.dir.resolve( EmbedAccountChanges.SEEN_FILE );
    accounts = new EmbedAccountChanges( t.grants, () -> seen, () -> {
      OptionalLong c = platform.get();
      if ( c == null ) {
        throw new IOException( "unreadable" );
      }
      return c;
    }, t.now::get );
  }

  long now() {
    return t.now.get();
  }

  void approved( String gid, String person ) throws Exception {
    EmbedGrants.Grant g = new EmbedGrants.Grant( gid, person, List.of( new EmbedGrants.Dashboard( t.p.fileId, PATH ) ),
      List.of( HOST ), 4, now() + 30 * EmbedGrants.DAY, List.of( IP ), "admin", now(), Map.of() );
    t.grants.write( t.grants.request( t.grants.read(), g, now() ) );
    t.grants.write( t.grants.approve( t.grants.read(), gid, person, Map.of( t.p.fileId, 1L ), now() ) );
  }

  EmbedGrants.Standing standing( String gid ) {
    return t.grants.standing( t.grants.read().grants().get( gid ), now() );
  }

  EmbedGrants.Person person( String gid ) {
    return t.grants.read().grants().get( gid ).person();
  }

  // ---- while running

  @Test
  void anAdministratorsChangeSendsThePersonsGrantsBackToRequested() throws Exception {
    approved( GA, ANA );
    approved( GB, BO );
    String key = t.key( GA );
    for ( Change c : List.of( Change.PASSWORD_SET, Change.ROLES_CHANGED, Change.SSO_LINK ) ) {
      accounts.accountChanged( new AccountChange( ANA, c, "admin", 7 ) );
      assertEquals( EmbedGrants.Standing.REQUESTED, standing( GA ), c.name() );
      assertTrue( t.grants.read().grants().get( GA ).keys().isEmpty(), "its keys stop at once" );
      t.grants.write( t.grants.approve( t.grants.read(), GA, ANA, Map.of( t.p.fileId, 1L ), now() ) ); // approved again
    }
    assertEquals( 401, t.issue( key ).status, "the old key is gone: it is an unknown key now" );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( GB ), "someone else's grant is left alone" );
  }

  @Test
  void theNoUserActorCountsAsAnAdministrator() throws Exception {
    approved( GA, ANA );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, null, 3 ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( GA ) );
  }

  @Test
  void thePersonsOwnChangeLeavesTheGrantsAlone() throws Exception {
    approved( GA, ANA );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, ANA, 3 ) );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( GA ) );
  }

  @Test
  void aRemovedOrRemadeAccountEndsTheGrantsForGood() throws Exception {
    approved( GA, ANA );
    accounts.accountChanged( new AccountChange( ANA, Change.REMOVED, "admin", 3 ) );
    assertEquals( EmbedGrants.State.ENDED, person( GA ).state() );
    assertEquals( EmbedAccountChanges.REMOVED_REASON, person( GA ).endedReason() );

    approved( GB, BO );
    accounts.accountChanged( new AccountChange( BO, Change.CREATED, "admin", 4 ) );
    assertEquals( EmbedGrants.State.ENDED, person( GB ).state() );
    assertEquals( EmbedAccountChanges.CREATED_REASON, person( GB ).endedReason() );
  }

  @Test
  void aWaitingRequestEndsToo() throws Exception {
    approved( GA, ANA );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, "admin", 3 ) ); // now requested
    accounts.accountChanged( new AccountChange( ANA, Change.REMOVED, "admin", 4 ) );
    assertEquals( EmbedGrants.State.ENDED, person( GA ).state() );
  }

  @Test
  void eachChangeHeardIsRemembered() throws Exception {
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, "admin", 5 ) );
    assertEquals( OptionalLong.of( 5 ), accounts.readSeen() );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, "admin", 3 ) ); // late, lower
    assertEquals( OptionalLong.of( 5 ), accounts.readSeen(), "never lowered" );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, "admin", 0 ) ); // not counted
    assertEquals( OptionalLong.of( 5 ), accounts.readSeen() );
  }

  @Test
  void anUnreadableGrantsFileNeverGetsInTheAdministratorsWay() throws Exception {
    Files.writeString( t.dir.resolve( EmbedGrants.FILE ), "{broken" );
    accounts.accountChanged( new AccountChange( ANA, Change.PASSWORD_SET, "admin", 3 ) ); // no exception
  }

  // ---- on start

  @Test
  void aFirstStartHasNothingToCheck() throws Exception {
    approved( GA, ANA );
    platform.set( OptionalLong.empty() );
    assertEquals( 0, accounts.checkOnStart() );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( GA ) );
  }

  @Test
  void nothingMissedNothingChecked() throws Exception {
    approved( GA, ANA );
    accounts.seen( 12 );
    platform.set( OptionalLong.of( 12 ) );
    assertEquals( 0, accounts.checkOnStart() );
    assertEquals( EmbedGrants.Standing.APPROVED, standing( GA ) );
  }

  @Test
  void changesMissedWhileOffSendEveryApprovedGrantBack() throws Exception {
    approved( GA, ANA );
    approved( GB, BO );
    accounts.seen( 12 );
    platform.set( OptionalLong.of( 15 ) );
    assertEquals( 2, accounts.checkOnStart() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( GA ) );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( GB ) );
    assertEquals( OptionalLong.of( 15 ), accounts.readSeen(), "caught up" );
    assertEquals( 0, accounts.checkOnStart(), "and only once" );
  }

  @Test
  void aLowerOrUnreadableCountFailsClosed() throws Exception {
    approved( GA, ANA );
    accounts.seen( 12 );
    platform.set( OptionalLong.of( 9 ) ); // the server was restored or rolled back
    assertEquals( 1, accounts.checkOnStart() );

    t.grants.write( t.grants.approve( t.grants.read(), GA, ANA, Map.of( t.p.fileId, 1L ), now() ) );
    platform.set( null ); // can't be read
    assertEquals( 1, accounts.checkOnStart() );

    t.grants.write( t.grants.approve( t.grants.read(), GA, ANA, Map.of( t.p.fileId, 1L ), now() ) );
    platform.set( OptionalLong.of( 12 ) );
    Files.writeString( seen, "garbage" ); // ours can't be read
    assertEquals( 1, accounts.checkOnStart() );
  }

  @Test
  void withNoPlatformProviderTheCountCantBeReadAndEveryApprovedGrantIsChecked() throws Exception {
    // what PentahoSystem.required( IUserAccountChanges.class ) does with no provider (CWBA-1285)
    accounts = new EmbedAccountChanges( t.grants, () -> seen, () -> {
      throw new IllegalStateException( "Nothing on this server provides "
        + org.pentaho.platform.api.engine.security.userroledao.IUserAccountChanges.class.getName() );
    }, t.now::get );
    approved( GA, ANA );
    accounts.seen( 12 );
    assertEquals( 1, accounts.checkOnStart() );
    assertEquals( EmbedGrants.Standing.REQUESTED, standing( GA ) );
  }

  @Test
  void approvedGrantsWithoutOurNumberAreChecked() throws Exception {
    // grants from before this version, or copied in from a backup: the platform has counted, we have no number
    approved( GA, ANA );
    platform.set( OptionalLong.of( 4 ) );
    assertFalse( Files.exists( seen ) );
    assertEquals( 1, accounts.checkOnStart() );
    assertEquals( OptionalLong.of( 4 ), accounts.readSeen() );
  }

  @Test
  void withNoApprovedGrantsThereIsNothingToSendBack() throws Exception {
    platform.set( OptionalLong.of( 4 ) );
    assertEquals( 0, accounts.checkOnStart() );
    assertEquals( OptionalLong.of( 4 ), accounts.readSeen() );
  }

  @Test
  void savingLeavesNoTemporaryFiles() throws Exception {
    accounts.seen( 1 );
    accounts.seen( 2 );
    try ( var all = Files.list( t.dir ) ) {
      assertFalse( all.anyMatch( p -> p.getFileName().toString().endsWith( ".tmp" ) ) );
    }
    assertEquals( "2\n", Files.readString( seen ) );
  }
}
