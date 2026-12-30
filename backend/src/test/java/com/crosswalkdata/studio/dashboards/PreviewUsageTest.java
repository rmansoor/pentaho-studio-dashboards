/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.studio.util.Json;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreviewUsageTest {
  static Preview.Server server( boolean admin ) {
    return new Preview.Server() {
      @Override
      public boolean callerIsAdmin() {
        return admin;
      }

      @Override
      public boolean roleExists( String role ) {
        return ROLES.contains( role );
      }

      @Override
      public String caller() {
        return "admin";
      }

      @Override
      public String authenticatedRole() {
        return "Authenticated";
      }

      @Override
      public IPentahoSession newSession( String name ) {
        return session( name );
      }

      @Override
      public void recordPreview( String admin, String role, String dashboard, long now ) {
        RECORDED.add( admin + " " + role + " " + dashboard );
      }
    };
  }

  static final Set<String> ROLES = new java.util.concurrent.CopyOnWriteArraySet<>( List.of( "Sales EMEA", "Authenticated", "Administrator", "Temp" ) );

  static final List<String> RECORDED = new java.util.concurrent.CopyOnWriteArrayList<>();

  /** A session with a name and attributes (the platform's StandaloneSession needs the server's logging). */
  static IPentahoSession session( String name ) {
    Map<String, Object> attrs = new java.util.HashMap<>();
    return (IPentahoSession) java.lang.reflect.Proxy.newProxyInstance( PreviewUsageTest.class.getClassLoader(), new Class<?>[] { IPentahoSession.class },
      ( p, m, a ) -> {
        switch ( m.getName() ) {
          case "getName":
          case "getId":
            return name;
          case "getAttribute":
            return attrs.get( (String) a[ 0 ] );
          case "setAttribute":
            attrs.put( (String) a[ 0 ], a[ 1 ] );
            return null;
          case "isAuthenticated":
            return true;
          case "hashCode":
            return System.identityHashCode( p );
          case "equals":
            return p == a[ 0 ];
          default:
            return null;
        }
      } );
  }

  @Test
  void onlyAdministratorsMayPreviewAndOnlyAsARoleThatExists() throws Exception {
    assertNull( Preview.identity( null, "/d.xboard", server( false ) ), "no preview asked: nothing to refuse" );
    assertNull( Preview.identity( "", "/d.xboard", server( false ) ) );
    Preview.Refused r = assertThrows( Preview.Refused.class, () -> Preview.identity( "Sales EMEA", "/d.xboard", server( false ) ) );
    assertEquals( 403, r.status );
    assertEquals( 400, assertThrows( Preview.Refused.class, () -> Preview.identity( "Nobody", "/d.xboard", server( true ) ) ).status );
    assertEquals( 400, assertThrows( Preview.Refused.class, () -> Preview.identity( "Sales\nEMEA", "/d.xboard", server( true ) ) ).status );
  }

  @Test
  void aPreviewRunsAsAStandInWithOnlyThatRoleAndGivesTheAdministratorBackAfter() throws Exception {
    IPentahoSession adminSession = session( "admin" );
    PentahoSessionHolder.setSession( adminSession );
    Authentication adminAuth = new UsernamePasswordAuthenticationToken( "admin", null,
      List.of( new SimpleGrantedAuthority( "Administrator" ), new SimpleGrantedAuthority( "Authenticated" ) ) );
    SecurityContextHolder.setContext( new SecurityContextImpl( adminAuth ) );
    try {
      Preview.Identity id = Preview.identity( "Sales EMEA", "/public/d.xboard", server( true ) );
      List<String> seen = id.run( () -> {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        List<String> out = new ArrayList<>();
        out.add( PentahoSessionHolder.getSession().getName() );
        out.add( a.getName() );
        out.add( a.getAuthorities().stream().map( GrantedAuthority::getAuthority ).sorted().collect( Collectors.joining( "," ) ) );
        @SuppressWarnings( "unchecked" )
        List<GrantedAuthority> sessionRoles = (List<GrantedAuthority>) PentahoSessionHolder.getSession().getAttribute( IPentahoSession.SESSION_ROLES );
        out.add( sessionRoles.stream().map( GrantedAuthority::getAuthority ).sorted().collect( Collectors.joining( "," ) ) );
        out.add( String.valueOf( a.isAuthenticated() ) );
        return out;
      } );
      assertEquals( List.of( "<preview as role> Sales EMEA", "<preview as role> Sales EMEA", "Authenticated,Sales EMEA", "Authenticated,Sales EMEA", "true" ), seen );
      assertSame( adminSession, PentahoSessionHolder.getSession() );
      assertSame( adminAuth, SecurityContextHolder.getContext().getAuthentication() );
      // a failure inside still gives the administrator back
      assertThrows( IllegalStateException.class, () -> id.run( () -> {
        throw new IllegalStateException( "query failed" );
      } ) );
      assertSame( adminAuth, SecurityContextHolder.getContext().getAuthentication() );
      assertFalse( Preview.USER_PREFIX.isBlank() );
      assertSame( id.session, Preview.identity( "Sales EMEA", "/public/e.xboard", server( true ) ).session, "one stand-in session per role" );
    } finally {
      PentahoSessionHolder.removeSession();
      SecurityContextHolder.clearContext();
    }
  }

  @Test
  void previewsAreAuditedAtMostOnceInTenMinutesPerAdministratorRoleAndDashboard() {
    long t = 5_000_000_000L;
    Preview.Server s = server( true );
    RECORDED.clear();
    assertTrue( Preview.audit( s, "Sales", "/a.xboard", t ) );
    assertFalse( Preview.audit( s, "Sales", "/a.xboard", t + 60_000 ) );
    assertTrue( Preview.audit( s, "Sales", "/b.xboard", t + 60_000 ) );
    assertTrue( Preview.audit( s, "Sales", "/a.xboard", t + Preview.AUDIT_EVERY_MS ) );
    assertEquals( List.of( "admin Sales /a.xboard", "admin Sales /b.xboard", "admin Sales /a.xboard" ), RECORDED );
  }

  @Test
  void aDeletedRolesStandInSessionIsDropped() throws Exception {
    ROLES.add( "Temp" );
    PentahoSessionHolder.removeSession();
    Preview.identity( "Temp", "/d.xboard", server( true ) );
    int kept = Preview.sessions();
    ROLES.remove( "Temp" );
    assertEquals( 400, assertThrows( Preview.Refused.class, () -> Preview.identity( "Temp", "/d.xboard", server( true ) ) ).status );
    assertEquals( kept - 1, Preview.sessions() );
    // listing the roles drops any other role's that went
    ROLES.add( "Temp" );
    Preview.identity( "Temp", "/d.xboard", server( true ) );
    Preview.roles( server( true ), () -> List.of( "Sales EMEA" ) );
    assertTrue( Preview.sessions() <= 1 );
  }

  @Test
  void theRoleListIsForAdministratorsOnly() throws Exception {
    assertEquals( 403, assertThrows( Preview.Refused.class, () -> Preview.roles( server( false ), () -> List.of( "B" ) ) ).status );
    assertEquals( List.of( "a", "B", "c" ), Preview.roles( server( true ), () -> List.of( "c", "B", "a" ) ) );
  }

  // --- usage ---------------------------------------------------------------------------------------------------

  @TempDir
  Path dir;
  final AtomicLong now = new AtomicLong( LocalDate.parse( "2026-12-23" ).toEpochDay() * 86_400_000L + 3_600_000L );

  UsageResource usage( String user, boolean admin, JsonNode dashboard ) {
    UsageStore store = new UsageStore( () -> dir, () -> 90L );
    return new UsageResource( store, () -> admin, () -> user, p -> !p.startsWith( "/home/other" ), p -> dashboard, now::get );
  }

  static final JsonNode DASH = Json.parse( "{\"title\":\"Sales\",\"widgets\":["
    + "{\"id\":\"chart\",\"type\":\"analysis\",\"title\":\"By region\"},"
    + "{\"id\":\"table\",\"type\":\"report\",\"title\":\"Orders\"},"
    + "{\"id\":\"hidden\",\"type\":\"kpi\",\"title\":\"On page 2\"},"
    + "{\"id\":\"pick\",\"type\":\"prompt\",\"title\":\"Region\"},"
    + "{\"id\":\"note\",\"type\":\"text\",\"title\":\"\"}]}" );

  @Test
  void aWeekOfUsageShowsInTheReportWithUnusedWidgetsAndSlowDashboards() throws Exception {
    for ( int day = 0; day < 7; day++ ) {
      for ( String user : List.of( "alice", "bob" ) ) {
        String body = "{\"path\":\"/public/sales.xboard\",\"events\":["
          + "{\"type\":\"view\",\"ms\":" + ( 1000 + day * 100 ) + "},"
          + "{\"type\":\"load\",\"widget\":\"chart\",\"ms\":400},"
          + "{\"type\":\"load\",\"widget\":\"table\",\"ms\":900},"
          + "{\"type\":\"load\",\"widget\":\"pick\",\"ms\":50},"
          + "{\"type\":\"action\",\"widget\":\"chart\",\"action\":\"drill\"},"
          + "{\"type\":\"filter\",\"parameter\":\"Region\",\"widget\":\"pick\",\"count\":2}]}";
        assertEquals( 200, usage( user, false, DASH ).doRecord( body ).status );
      }
      assertEquals( 200, usage( "carol", false, DASH ).doRecord( "{\"path\":\"/public/fast.xboard\",\"events\":[{\"type\":\"view\",\"ms\":200}]}" ).status );
      now.addAndGet( 86_400_000L );
    }
    now.addAndGet( -86_400_000L );
    LoadTimeQueryResource.Reply r = usage( "admin", true, DASH ).doReport( 7 );
    assertEquals( 200, r.status );
    JsonNode rep = Json.MAPPER.valueToTree( r.body );
    JsonNode first = rep.path( "dashboards" ).get( 0 );
    assertEquals( "/public/sales.xboard", first.path( "path" ).asText(), "the slowest first" );
    assertEquals( 14, first.path( "views" ).asInt() );
    assertEquals( 2, first.path( "viewers" ).asInt() );
    assertEquals( 1300, first.path( "medianMs" ).asLong() );
    assertEquals( 1600, first.path( "p95Ms" ).asLong() );
    assertEquals( 14, first.path( "filters" ).path( "Region" ).asInt() );
    Map<String, JsonNode> widgets = new java.util.HashMap<>();
    first.path( "widgets" ).forEach( w -> widgets.put( w.path( "id" ).asText(), w ) );
    assertEquals( Set.of( "chart", "table", "hidden", "pick" ), widgets.keySet(), "text widgets aren't counted" );
    assertTrue( widgets.get( "hidden" ).path( "neverShown" ).asBoolean() );
    assertTrue( widgets.get( "table" ).path( "neverUsed" ).asBoolean() );
    assertFalse( widgets.get( "chart" ).path( "neverUsed" ).asBoolean() );
    assertFalse( widgets.get( "pick" ).path( "neverUsed" ).asBoolean(), "a filter control used counts" );
    assertEquals( 900, widgets.get( "table" ).path( "medianMs" ).asLong() );
    assertEquals( 2, first.path( "unused" ).asInt() );
    assertEquals( "/public/fast.xboard", rep.path( "dashboards" ).get( 1 ).path( "path" ).asText() );
    // one day only
    JsonNode today = Json.MAPPER.valueToTree( usage( "admin", true, DASH ).doReport( 1 ).body );
    assertEquals( 2, today.path( "dashboards" ).get( 0 ).path( "views" ).asInt() );
  }

  @Test
  void onlyCheckedRecordsAreKeptAndOnlyAdministratorsSeeTheReport() throws Exception {
    UsageResource u = usage( "alice", false, DASH );
    assertEquals( 401, usage( null, false, DASH ).doRecord( "{}" ).status );
    assertEquals( 400, u.doRecord( "{\"path\":\"/public/x.xview\",\"events\":[]}" ).status );
    assertEquals( 400, u.doRecord( "{\"path\":\"/public/../etc/x.xboard\",\"events\":[]}" ).status );
    assertEquals( 403, u.doRecord( "{\"path\":\"/home/other/x.xboard\",\"events\":[]}" ).status );
    LoadTimeQueryResource.Reply r = u.doRecord( "{\"path\":\"/public/s.xboard\",\"events\":["
      + "{\"type\":\"view\",\"ms\":10,\"values\":[\"Lyon\"],\"user\":\"mallory\"},"
      + "{\"type\":\"hack\"},"
      + "{\"type\":\"load\"},"
      + "{\"type\":\"load\",\"widget\":\"w\\n1\"},"
      + "{\"type\":\"view\",\"ms\":-5},"
      + "{\"type\":\"filter\",\"parameter\":\"Region\",\"count\":3}]}" );
    assertEquals( Map.of( "recorded", 2 ), r.body );
    String file = Files.readString( UsageStore.dayFile( dir, LocalDate.parse( "2026-12-23" ) ) );
    assertFalse( file.contains( "Lyon" ), "filter values are never kept" );
    assertFalse( file.contains( "mallory" ), "the user is the caller" );
    assertTrue( file.contains( "\"user\":\"alice\"" ) );
    assertEquals( 403, u.doReport( 7 ).status );
  }

  @Test
  void aUserCanAddOnlySoManyRecordsADay() throws Exception {
    UsageStore store = new UsageStore( () -> dir, () -> 90L, () -> new UsageStore.Limits( 3, 1L << 20 ) );
    UsageResource alice = new UsageResource( store, () -> false, () -> "alice", p -> true, p -> DASH, now::get );
    UsageResource bob = new UsageResource( store, () -> false, () -> "bob", p -> true, p -> DASH, now::get );
    String five = "{\"path\":\"/public/s.xboard\",\"events\":[" + String.join( ",", java.util.Collections.nCopies( 5, "{\"type\":\"view\"}" ) ) + "]}";
    assertEquals( Map.of( "recorded", 3 ), alice.doRecord( five ).body );
    assertEquals( Map.of( "recorded", 0 ), alice.doRecord( five ).body, "dropped, without an error the page would retry" );
    assertEquals( Map.of( "recorded", 3 ), bob.doRecord( five ).body );
    assertEquals( 6, Files.readAllLines( UsageStore.dayFile( dir, LocalDate.parse( "2026-12-23" ) ) ).size() );
    now.addAndGet( 86_400_000L );
    assertEquals( Map.of( "recorded", 3 ), alice.doRecord( five ).body, "a new day, a new allowance" );
  }

  @Test
  void aDaysFileStopsGrowingAtItsLimit() throws Exception {
    UsageStore store = new UsageStore( () -> dir, () -> 90L, () -> new UsageStore.Limits( 1_000_000, 1000 ) );
    for ( int i = 0; i < 50; i++ ) {
      store.append( List.of( Json.MAPPER.createObjectNode().put( "type", "view" ).put( "user", "u" + i ).put( "path", "/public/a-long-dashboard-name.xboard" ) ), now.get() );
    }
    long size = Files.size( UsageStore.dayFile( dir, LocalDate.parse( "2026-12-23" ) ) );
    assertTrue( size <= 1000 && size > 800, "size " + size );
    now.addAndGet( 86_400_000L );
    store.append( List.of( Json.MAPPER.createObjectNode().put( "type", "view" ) ), now.get() );
    assertTrue( Files.exists( UsageStore.dayFile( dir, LocalDate.parse( "2026-12-24" ) ) ), "the next day starts a new file" );
  }

  @Test
  void oldDayFilesAreDeleted() throws Exception {
    Files.writeString( dir.resolve( "usage-2026-01-01.ndjson" ), "{}\n" );
    Files.writeString( dir.resolve( "notes.txt" ), "keep" );
    UsageStore store = new UsageStore( () -> dir, () -> 90L );
    store.append( List.of( Json.MAPPER.createObjectNode().put( "type", "view" ) ), now.get() );
    assertFalse( Files.exists( dir.resolve( "usage-2026-01-01.ndjson" ) ) );
    assertTrue( Files.exists( dir.resolve( "notes.txt" ) ) );
  }
}
