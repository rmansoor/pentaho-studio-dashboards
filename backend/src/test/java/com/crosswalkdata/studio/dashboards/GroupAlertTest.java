/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Group alerts (CWBA-809): every member gets only values computed as themselves; the creator learns counts only. */
class GroupAlertTest {
  @TempDir
  Path dir;

  SmartAlertsTest.MovableClock clock;
  AlertState state;
  Fake p;

  /** A cube source that keeps the first answer it gave, for whoever asks next, as a session's cache might. */
  static final class CachingRows implements DashboardRenderer.TableSource {
    final SmartAlertsTest.Rows rows;
    TableData kept;

    CachingRows( SmartAlertsTest.Rows rows ) {
      this.rows = rows;
    }

    @Override
    public TableData run( JsonNode file, StudioParams params ) throws Exception {
      if ( kept == null ) {
        kept = rows.run( file, params );
      }
      return kept;
    }
  }

  /** The platform: who is "signed in" changes only inside runAs; each runAs is a new session. */
  final class Fake implements GroupAlert.Platform {
    String current = "pat";
    final Map<String, Set<String>> rolesOf = new HashMap<>();
    final Set<String> admins = new HashSet<>();
    final Set<String> allowed = new HashSet<>( Set.of( "Sales" ) );
    final Map<String, String> emails = new HashMap<>();
    final Set<String> cantOpen = new HashSet<>();
    final List<String[]> sent = new ArrayList<>();
    final List<String> sessions = new ArrayList<>();
    int sourcesMade;
    List<String> groupJobs = new ArrayList<>( List.of( "L1" ) );
    GroupAlert.Limits limits = GroupAlert.Limits.DEFAULTS;
    AlertState.Limits own = AlertState.Limits.DEFAULTS;
    final SmartAlertsTest.Rows rows = new SmartAlertsTest.Rows( () -> current );

    @Override
    public List<String> members( String role ) {
      List<String> out = new ArrayList<>();
      rolesOf.forEach( ( u, rs ) -> {
        if ( rs.contains( role ) ) {
          out.add( u );
        }
      } );
      return out;
    }

    @Override
    public Set<String> roles( String user ) {
      return rolesOf.getOrDefault( user, Set.of() );
    }

    @Override
    public boolean admin( String user ) {
      return admins.contains( user );
    }

    @Override
    public Set<String> allowed() {
      return allowed;
    }

    @Override
    public List<String> groupJobs( String user ) {
      return groupJobs;
    }

    @Override
    public <T> T runAs( String user, Callable<T> work ) throws Exception {
      String was = current;
      current = user;
      sessions.add( user );
      try {
        return work.call();
      } finally {
        current = was;
      }
    }

    @Override
    public JsonNode dashboard( String path ) throws Exception {
      if ( cantOpen.contains( current ) ) {
        throw new IllegalStateException( "no access" );
      }
      return SmartAlertsTest.dashboard();
    }

    @Override
    public SmartAlert.Sources sources() {
      sourcesMade++;
      return new SmartAlert.Sources( new CachingRows( rows ), x -> null, new SmartAlertsTest.Cubes() );
    }

    @Override
    public String email( String user ) {
      return emails.get( user );
    }

    @Override
    public void send( String to, String subject, String body ) {
      sent.add( new String[] { to, subject, body } );
    }

    @Override
    public String base() {
      return "http://localhost/pentaho/";
    }

    @Override
    public AnomalyDetector.Settings detector() {
      return SmartAlertsTest.S;
    }

    @Override
    public AlertState.Limits limits() {
      return own;
    }

    @Override
    public GroupAlert.Limits groupLimits() {
      return limits;
    }
  }

  @BeforeEach
  void setUp() {
    clock = new SmartAlertsTest.MovableClock();
    state = new AlertState( () -> dir.resolve( "state.json" ), clock );
    p = new Fake();
    // pat sees every territory; suzy's row security hides EMEA (SmartAlertsTest.Rows)
    p.rolesOf.put( "pat", Set.of( "Sales" ) );
    p.rolesOf.put( "suzy", Set.of( "Sales" ) );
    p.rolesOf.put( "tiffany", Set.of( "Sales" ) );
    p.rolesOf.put( "joe", Set.of( "Finance" ) );
    p.emails.put( "pat", "pat@example.com" );
    p.emails.put( "suzy", "suzy@example.com" );
    p.emails.put( "joe", "joe@example.com" );
    // unusual weeks: EMEA (only pat can see it) and NA (everyone)
    p.rows.data.get( "EMEA" ).set( 156, p.rows.data.get( "EMEA" ).get( 156 ) * 3 );
    p.rows.data.get( "NA" ).set( 156, 5.0 );
  }

  static Map<String, Object> job( String role ) {
    Map<String, Object> m = new HashMap<>( SmartAlertsTest.jobParams() );
    m.put( GroupAlert.PARAM, role );
    return m;
  }

  GroupAlert.Report run( String creator, Map<String, Object> job ) throws Exception {
    return GroupAlert.run( SmartAlert.parse( job ), GroupAlert.group( job ), creator, "/public/Weekly.xboard", "Weekly sales", job, p, state, SmartAlertsTest.TODAY );
  }

  String mailTo( String to ) {
    return p.sent.stream().filter( m -> m[0].equals( to ) ).map( m -> m[2] ).findFirst().orElse( null );
  }

  @Test
  void eachMemberGetsOnlyTheValuesTheyCanSeeAtTheirOwnAddress() throws Exception {
    Map<String, Object> job = job( "Sales" );
    GroupAlert.Report r = run( "pat", job );
    assertNull( r.failure );
    assertEquals( 3, r.members );
    assertEquals( 2, r.sent );
    assertEquals( 1, r.noAddress, "tiffany has no address" );
    String pat = mailTo( "pat@example.com" );
    String suzy = mailTo( "suzy@example.com" );
    assertTrue( pat.contains( "EMEA" ) && pat.contains( "NA, W156" ), pat );
    assertTrue( suzy.contains( "NA, W156" ), suzy );
    assertFalse( suzy.contains( "EMEA" ), "suzy's row security hides EMEA: " + suzy );
    // why they got it, and how to stop it
    assertTrue( suzy.contains( "You get this alert because pat set it up for the group Sales." ), suzy );
    assertTrue( suzy.contains( "Stop these alerts: http://localhost/pentaho/api/repos/:public:Weekly.xboard/xboard.view?alertStop=L1" ), suzy );
    // the schedule itself sends nothing and keeps no file; no one outside the group gets anything
    assertFalse( job.containsKey( "_SCH_EMAIL_TO" ) );
    assertNull( mailTo( "joe@example.com" ) );
    assertEquals( "Alert: Weekly sales", p.sent.get( 0 )[1] );
  }

  @Test
  void eachMemberRunsInANewSessionWithFreshSourcesSoNothingCachedCarriesOver() throws Exception {
    // members run in name order: pat (sees EMEA) first, then suzy; a source shared across them would hand suzy pat's rows
    run( "pat", job( "Sales" ) );
    assertEquals( List.of( "pat", "suzy", "tiffany" ), p.sessions );
    assertEquals( 3, p.sourcesMade );
    assertFalse( mailTo( "suzy@example.com" ).contains( "EMEA" ) );
    assertEquals( "pat", p.current, "the creator's own session is back after the run" );
  }

  @Test
  void membersWhoCantOpenTheDashboardOrCubeAreSkippedAndOnlyCounted() throws Exception {
    p.cantOpen.add( "suzy" );
    GroupAlert.Report r = run( "pat", job( "Sales" ) );
    assertEquals( 1, r.noAccess );
    assertNull( mailTo( "suzy@example.com" ) );
    assertFalse( r.line().contains( "suzy" ) );
  }

  @Test
  void eachMemberGetsAFindingOnceAndCanStopTheAlerts() throws Exception {
    run( "pat", job( "Sales" ) );
    assertEquals( 2, p.sent.size() );
    clock.add( Duration.ofMinutes( 16 ) );
    GroupAlert.Report again = run( "pat", job( "Sales" ) );
    assertEquals( 2, p.sent.size(), "nothing new: nothing sent" );
    assertEquals( 3, again.nothingNew );
    state.optOut( "L1", "pat", "suzy", true );
    // a new finding for everyone
    p.rows.data.get( "APAC" ).set( 156, 1.0 );
    clock.add( Duration.ofMinutes( 16 ) );
    GroupAlert.Report third = run( "pat", job( "Sales" ) );
    assertEquals( 1, third.optedOut );
    assertEquals( 3, p.sent.size() );
    assertNull( p.sent.stream().skip( 2 ).filter( m -> m[0].equals( "suzy@example.com" ) ).findFirst().orElse( null ) );
  }

  @Test
  void onlyAllowedRolesAndOnlyTheirMembersOrAdministrators() throws Exception {
    // joe isn't in Sales
    GroupAlert.Report r = run( "joe", job( "Sales" ) );
    assertNotNull( r.failure );
    assertTrue( p.sent.isEmpty() );
    // Finance isn't allowed, even for a member
    assertNotNull( run( "joe", job( "Finance" ) ).failure );
    p.admins.add( "admin" );
    assertNull( run( "admin", job( "Sales" ) ).failure );
    // the picker: allowed roles the user is in; an administrator sees every allowed role; nothing for joe
    assertEquals( Set.of( "Sales" ), GroupAlert.usable( p, "suzy" ) );
    assertEquals( Set.of(), GroupAlert.usable( p, "joe" ) );
    assertEquals( Set.of( "Sales" ), GroupAlert.usable( p, "admin" ) );
  }

  @Test
  void aGroupTooLargeSendsNothingAndTheCapsHold() throws Exception {
    p.limits = new GroupAlert.Limits( 2, 3, 300 );
    GroupAlert.Report r = run( "pat", job( "Sales" ) );
    assertTrue( r.failure.contains( "more than the 2" ), r.failure );
    assertTrue( p.sent.isEmpty() );
    assertTrue( p.sessions.isEmpty(), "nobody's evaluation ran" );

    // past the creator's group alerts
    p.limits = new GroupAlert.Limits( 50, 1, 300 );
    p.groupJobs = List.of( "L0", "L1" );
    assertTrue( run( "pat", job( "Sales" ) ).failure.contains( "more than 1 group alerts" ) );

    // the server's hourly evaluations: two members run, the third is over the limit
    p.limits = new GroupAlert.Limits( 50, 3, 2 );
    p.groupJobs = List.of( "L1" );
    clock.add( Duration.ofMinutes( 16 ) );
    GroupAlert.Report capped = run( "pat", job( "Sales" ) );
    assertEquals( 1, capped.overLimit );
    assertEquals( 2, p.sessions.size() );
  }

  @Test
  void eachMembersEvaluationCountsTowardTheCreatorsHour() throws Exception {
    p.own = new AlertState.Limits( 20, 2, 20 );
    GroupAlert.Report r = run( "pat", job( "Sales" ) );
    assertEquals( 1, r.overLimit );
  }

  // ---- the endpoints ----

  AlertsResource endpoints( String user ) {
    SmartAlertsTest.FakeEndpoints ep = new SmartAlertsTest.FakeEndpoints();
    ep.user = user;
    return new AlertsResource( ep, state, null, () -> SmartAlertsTest.S, () -> AlertState.Limits.DEFAULTS, p,
      job -> "L1".equals( job ) ? new String[] { "pat", "Sales" } : null );
  }

  @SuppressWarnings( "unchecked" )
  static Map<String, Object> body( LoadTimeQueryResource.Reply r ) {
    return (Map<String, Object>) r.body;
  }

  @Test
  void aMemberStopsOnlyTheirOwnAlertsAndOthersLearnNothing() throws Exception {
    LoadTimeQueryResource.Reply read = endpoints( "suzy" ).groupStopReply( "L1", null );
    assertEquals( 200, read.status );
    assertEquals( "pat", body( read ).get( "creator" ) );
    assertEquals( false, body( read ).get( "stopped" ) );
    assertEquals( true, body( endpoints( "suzy" ).groupStopReply( "L1", true ) ).get( "stopped" ) );
    assertEquals( Set.of( "suzy" ), state.optedOut( "L1" ) );
    // the identity is the session's: the request has no say in who is stopped
    assertEquals( false, body( endpoints( "tiffany" ).groupStopReply( "L1", null ) ).get( "stopped" ) );
    // not a member, or no such alert: 404, nothing stored
    assertEquals( 404, endpoints( "joe" ).groupStopReply( "L1", true ).status );
    assertEquals( 404, endpoints( "suzy" ).groupStopReply( "L9", true ).status );
    assertEquals( Set.of( "suzy" ), state.optedOut( "L1" ) );
    // and back on
    endpoints( "suzy" ).groupStopReply( "L1", false );
    assertEquals( Set.of(), state.optedOut( "L1" ) );
    assertEquals( 401, endpoints( null ).groupStopReply( "L1", true ).status );
  }

  @Test
  @SuppressWarnings( "unchecked" )
  void thePickerOffersOnlyRolesTheCallerIsIn() {
    Map<String, Object> m = body( endpoints( "suzy" ).groupsReply() );
    assertEquals( Set.of( "Sales" ), new HashSet<>( (java.util.Collection<String>) m.get( "roles" ) ) );
    assertEquals( Set.of(), new HashSet<>( (java.util.Collection<String>) body( endpoints( "joe" ).groupsReply() ).get( "roles" ) ) );
  }

  @Test
  void theSweepKeepsMembersFindingsWhileTheirScheduleLives() throws Exception {
    run( "pat", job( "Sales" ) );
    assertTrue( state.jobs().contains( AlertState.memberKey( "L1", "suzy" ) ) );
    state.sweep( "pat", "L1"::equals );
    assertTrue( state.jobs().contains( AlertState.memberKey( "L1", "suzy" ) ) );
    state.sweep( "pat", j -> false );
    assertTrue( state.jobs().isEmpty() );
  }
}
