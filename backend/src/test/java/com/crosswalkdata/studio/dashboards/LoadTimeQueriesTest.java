/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadTimeQueriesTest {
  static final String SAVED = "{\"queries\":[{\"id\":\"etl\",\"name\":\"Nightly ETL\",\"connection\":\"SampleData\",\"sql\":\"SELECT MAX(ORDERDATE) FROM ORDERFACT\"}]}";

  /** A fake JDBC connection: records what was called, and answers one row with {@code value}. */
  static final class FakeDb {
    final List<String> calls = new ArrayList<>();
    final Object value;
    boolean readOnly;
    boolean autoCommit = true;

    FakeDb( Object value ) {
      this.value = value;
    }

    Connection connection() {
      ResultSet rs = proxy( ResultSet.class, ( m, a ) -> switch ( m ) {
        case "next" -> !calls.contains( "next" ) && calls.add( "next" );
        case "getObject" -> value;
        default -> null;
      } );
      Statement st = proxy( Statement.class, ( m, a ) -> {
        if ( !m.equals( "close" ) ) {
          calls.add( m + ( a == null ? "" : "(" + a[ 0 ] + ")" ) );
        }
        return m.equals( "executeQuery" ) ? rs : null;
      } );
      return proxy( Connection.class, ( m, a ) -> switch ( m ) {
        case "isReadOnly" -> readOnly;
        case "getAutoCommit" -> autoCommit;
        case "setReadOnly" -> {
          readOnly = (Boolean) a[ 0 ];
          calls.add( "readOnly=" + readOnly );
          yield null;
        }
        case "setAutoCommit" -> {
          autoCommit = (Boolean) a[ 0 ];
          yield null;
        }
        case "createStatement" -> st;
        case "rollback", "close" -> {
          calls.add( m );
          yield null;
        }
        default -> null;
      } );
    }

    @SuppressWarnings( "unchecked" )
    private static <T> T proxy( Class<T> type, java.util.function.BiFunction<String, Object[], Object> h ) {
      return (T) Proxy.newProxyInstance( LoadTimeQueriesTest.class.getClassLoader(), new Class<?>[] { type }, ( p, m, a ) -> h.apply( m.getName(), a ) );
    }
  }

  static final class MemoryStore implements LoadTimeQueries.Store {
    String json;
    boolean trusted = true;

    @Override
    public boolean trusted() {
      return trusted;
    }

    MemoryStore( String json ) {
      this.json = json;
    }

    @Override
    public String read() {
      return json;
    }

    @Override
    public void write( String j ) {
      json = j;
    }
  }

  private static JsonNode body( LoadTimeQueryResource.Reply r ) {
    return Json.MAPPER.valueToTree( r.body );
  }

  @Test
  void runsReadOnlyWithATimeoutAndOneRowThenPutsThePooledConnectionBack() throws Exception {
    FakeDb db = new FakeDb( Timestamp.valueOf( "2026-12-02 06:00:00" ) );
    LoadTimeQueries.Query q = LoadTimeQueries.parse( Json.parse( SAVED ) ).get( 0 );
    assertEquals( Timestamp.valueOf( "2026-12-02 06:00:00" ).getTime(), LoadTimeQueries.run( q, name -> db.connection() ).getTime() );
    assertEquals( List.of( "readOnly=true", "setQueryTimeout(10)", "setMaxRows(1)", "executeQuery(SELECT MAX(ORDERDATE) FROM ORDERFACT)", "next", "rollback",
      "readOnly=false", "close" ), db.calls );
    assertTrue( db.autoCommit, "auto-commit restored for the pool" );
  }

  @Test
  void acceptsOnlyASingleSelect() {
    assertEquals( "SELECT 1", LoadTimeQueries.sql( "  SELECT 1 ;; " ) );
    assertEquals( "with x as (select 1 a) select a from x", LoadTimeQueries.sql( "with x as (select 1 a) select a from x" ) );
    for ( String bad : List.of( "", "DELETE FROM ETL_AUDIT", "UPDATE t SET a=1", "SELECT 1; DROP TABLE t", "selectx 1", "CALL purge()" ) ) {
      assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.sql( bad ), bad );
    }
  }

  @Test
  void checksTheListIdsNamesAndConnections() {
    assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.parse( Json.parse( "{}" ) ) );
    assertTrue( assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.parse( Json.parse(
      "{\"queries\":[{\"id\":\"a\",\"name\":\"A\",\"connection\":\"c\",\"sql\":\"select 1\"},{\"id\":\"A\",\"name\":\"B\",\"connection\":\"c\",\"sql\":\"select 1\"}]}" ) ) )
      .getMessage().contains( "Two queries" ) );
    assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.parse( Json.parse( "{\"queries\":[{\"id\":\"../x\",\"name\":\"A\",\"connection\":\"c\",\"sql\":\"select 1\"}]}" ) ) );
    assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.parse( Json.parse( "{\"queries\":[{\"id\":\"a\",\"name\":\"\",\"connection\":\"c\",\"sql\":\"select 1\"}]}" ) ) );
    assertThrows( Json.BadRequest.class, () -> LoadTimeQueries.parse( Json.parse( "{\"queries\":[{\"id\":\"a\",\"name\":\"A\",\"connection\":\"\",\"sql\":\"select 1\"}]}" ) ) );
  }

  @Test
  void readsTimesFromTheUsualColumnTypes() throws Exception {
    SimpleDateFormat f = new SimpleDateFormat( "yyyy-MM-dd HH:mm:ss" );
    assertEquals( f.parse( "2026-12-02 06:00:00" ), LoadTimeQueries.toDate( java.time.LocalDateTime.of( 2026, 12, 2, 6, 0 ) ) );
    assertEquals( f.parse( "2026-12-02 00:00:00" ), LoadTimeQueries.toDate( java.sql.Date.valueOf( "2026-12-02" ) ) );
    assertEquals( f.parse( "2026-12-02 06:00:00" ), LoadTimeQueries.toDate( "2026-12-02 06:00:00" ) );
    assertNull( LoadTimeQueries.toDate( null ) );
    assertNull( LoadTimeQueries.toDate( "yesterday" ) );
  }

  @Test
  void everyoneCanListAndRunButOnlyAdministratorsSeeTheSqlChangeOrTestIt() throws Exception {
    MemoryStore store = new MemoryStore( SAVED );
    LoadTimeQueries.Connections db = name -> new FakeDb( Timestamp.valueOf( "2026-12-02 06:00:00" ) ).connection();
    LoadTimeQueryResource user = new LoadTimeQueryResource( store, db, () -> false );
    LoadTimeQueryResource admin = new LoadTimeQueryResource( store, db, () -> true );

    JsonNode listed = body( user.doList() );
    assertFalse( listed.path( "admin" ).asBoolean() );
    assertEquals( "Nightly ETL", listed.path( "queries" ).path( 0 ).path( "name" ).asText() );
    assertTrue( listed.path( "queries" ).path( 0 ).path( "sql" ).isMissingNode(), "users don't see the SQL" );
    assertEquals( "SELECT MAX(ORDERDATE) FROM ORDERFACT", body( admin.doList() ).path( "queries" ).path( 0 ).path( "sql" ).asText() );

    assertEquals( "2026-12-02T06:00:00", body( user.doRun( "etl" ) ).path( "loadedAt" ).asText() );
    assertEquals( 404, user.doRun( "nope" ).status );

    String other = "{\"queries\":[{\"id\":\"x\",\"name\":\"X\",\"connection\":\"c\",\"sql\":\"select 1\"}]}";
    assertEquals( 403, user.doSave( other ).status );
    assertEquals( SAVED, store.json, "a user can't change the list" );
    assertEquals( 403, user.doTest( "{\"connection\":\"c\",\"sql\":\"select 1\"}" ).status );
    assertEquals( 400, admin.doSave( "{\"queries\":[{\"id\":\"x\",\"name\":\"X\",\"connection\":\"c\",\"sql\":\"delete from t\"}]}" ).status );
    assertEquals( 200, admin.doSave( other ).status );
    assertTrue( store.json.contains( "\"id\" : \"x\"" ), store.json );
    assertEquals( "2026-12-02T06:00:00", body( admin.doTest( "{\"connection\":\"c\",\"sql\":\"select max(ts) from audit\"}" ) ).path( "loadedAt" ).asText() );
  }

  @Test
  void aFailingQueryTellsUsersOnlyThatItFailed() {
    LoadTimeQueryResource user = new LoadTimeQueryResource( new MemoryStore( SAVED ), name -> {
      throw new java.sql.SQLException( "Table ORDERFACT not found in schema SECRET" );
    }, () -> false );
    LoadTimeQueryResource.Reply r = user.doRun( "etl" );
    assertEquals( 422, r.status );
    assertFalse( String.valueOf( r.body ).contains( "SECRET" ), String.valueOf( r.body ) );
  }

  @Test
  void administratorsSeeWhyAQueryFailedUsersDoNot() {
    LoadTimeQueries.Connections broken = name -> {
      throw new java.sql.SQLException( "Table ORDERFACT not found in schema SECRET" );
    };
    assertTrue( String.valueOf( new LoadTimeQueryResource( new MemoryStore( SAVED ), broken, () -> true ).doRun( "etl" ).body ).contains( "SECRET" ) );
    // a missing connection is a failure like any other: no names for users
    LoadTimeQueryResource.Reply none = new LoadTimeQueryResource( new MemoryStore( SAVED ), name -> null, () -> false ).doRun( "etl" );
    assertEquals( 422, none.status );
    assertFalse( String.valueOf( none.body ).contains( "SampleData" ), String.valueOf( none.body ) );
  }

  @Test
  void aListWhosePermissionsChangedIsNotRun() {
    MemoryStore store = new MemoryStore( SAVED );
    store.trusted = false;
    int[] opened = { 0 };
    LoadTimeQueries.Connections db = name -> {
      opened[ 0 ]++;
      return new FakeDb( Timestamp.valueOf( "2026-12-02 06:00:00" ) ).connection();
    };
    LoadTimeQueryResource.Reply r = new LoadTimeQueryResource( store, db, () -> false ).doRun( "etl" );
    assertEquals( 409, r.status );
    assertTrue( String.valueOf( r.body ).contains( "administrator saves the queries again" ), String.valueOf( r.body ) );
    assertEquals( 0, opened[ 0 ], "no SQL runs" );
    assertThrows( LoadTimeQueryResource.Untrusted.class, () -> LoadTimeQueryResource.runById( "etl", store, db, new LoadTimeQueryResource.RunCache( 1, () -> 0 ) ) );
  }

  @Test
  void answersComeFromTheCacheForAMinuteAndOneRunAtATime() throws Exception {
    long[] now = { 0 };
    LoadTimeQueryResource.RunCache cache = new LoadTimeQueryResource.RunCache( 60_000, () -> now[ 0 ] );
    int[] runs = { 0 };
    java.util.concurrent.Callable<java.util.Date> run = () -> {
      runs[ 0 ]++;
      return new java.util.Date( runs[ 0 ] );
    };
    assertEquals( 1, cache.get( "a", run ).getTime() );
    now[ 0 ] = 59_999;
    assertEquals( 1, cache.get( "a", run ).getTime(), "still fresh" );
    assertEquals( 2, cache.get( "b", run ).getTime(), "another query runs on its own" );
    now[ 0 ] = 60_000;
    assertEquals( 3, cache.get( "a", run ).getTime(), "stale after a minute" );
    // a failure isn't kept
    assertThrows( IllegalStateException.class, () -> cache.get( "c", () -> {
      throw new IllegalStateException( "down" );
    } ) );
    assertEquals( 4, cache.get( "c", run ).getTime() );

    // many viewers at once: one run
    LoadTimeQueryResource.RunCache shared = new LoadTimeQueryResource.RunCache( 60_000, System::currentTimeMillis );
    java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool( 8 );
    try {
      List<java.util.concurrent.Future<java.util.Date>> fs = new ArrayList<>();
      for ( int i = 0; i < 8; i++ ) {
        fs.add( pool.submit( () -> shared.get( "etl", () -> {
          calls.incrementAndGet();
          Thread.sleep( 50 );
          return new java.util.Date( 7 );
        } ) ) );
      }
      for ( java.util.concurrent.Future<java.util.Date> f : fs ) {
        assertEquals( 7, f.get().getTime() );
      }
    } finally {
      pool.shutdownNow();
    }
    assertEquals( 1, calls.get() );
  }

  @Test
  void theListGetsItsOwnAdministratorOnlyPermissions() {
    org.pentaho.platform.api.repository2.unified.RepositoryFileSid admins = new org.pentaho.platform.api.repository2.unified.RepositoryFileSid( "Administrator", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.ROLE );
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl inherited = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "admin", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.USER )
      .entriesInheriting( true )
      .ace( "Authenticated", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.ROLE, org.pentaho.platform.api.repository2.unified.RepositoryFilePermission.WRITE ).build();
    assertFalse( LoadTimeQueries.isAdminOnly( inherited, "Administrator" ) );
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl locked = LoadTimeQueries.adminOnly( inherited, "Administrator" );
    assertFalse( locked.isEntriesInheriting() );
    assertEquals( 1, locked.getAces().size() );
    assertEquals( admins, locked.getAces().get( 0 ).getSid() );
    assertEquals( "f1", locked.getId() );
    assertTrue( LoadTimeQueries.isAdminOnly( locked, "Administrator" ) );
    assertFalse( LoadTimeQueries.isAdminOnly( locked, "Admins" ), "another admin role name" );
    assertFalse( LoadTimeQueries.isAdminOnly( null, "Administrator" ) );
  }

  @Test
  void pentahosStoredAdministratorOnlyAclCounts() {
    // CWBA-205: Pentaho stores an administrators-only ACL with no entries (administrators get in implicitly)
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl stored = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "admin", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.USER )
      .entriesInheriting( false ).build();
    assertTrue( stored.getAces().isEmpty() );
    assertTrue( LoadTimeQueries.isAdminOnly( stored, "Administrator" ) );
    assertEquals( "own, owner admin", LoadTimeQueries.describe( stored ) );
    // inheriting, or anyone else listed, still doesn't count
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl inheriting = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( stored ).entriesInheriting( true ).build();
    assertFalse( LoadTimeQueries.isAdminOnly( inheriting, "Administrator" ) );
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl shared = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( stored )
      .ace( "suzy", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.USER, org.pentaho.platform.api.repository2.unified.RepositoryFilePermission.WRITE ).build();
    assertFalse( LoadTimeQueries.isAdminOnly( shared, "Administrator" ) );
    assertEquals( "own, owner admin, USER suzy", LoadTimeQueries.describe( shared ) );
    assertEquals( "none", LoadTimeQueries.describe( null ) );
  }

  @Test
  void theOwnerMustBeAnAdministratorToo() {
    // CWBA-205 review: with no entries the owner keeps full rights, so a file suzy owns isn't administrators-only
    java.util.function.Predicate<String> admins = n -> n.equals( "admin" );
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl byAdmin = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "admin", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.USER ).entriesInheriting( false ).build();
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl bySuzy = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "suzy", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.USER ).entriesInheriting( false ).build();
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl byRole = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "Administrator", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.ROLE ).entriesInheriting( false ).build();
    org.pentaho.platform.api.repository2.unified.RepositoryFileAcl byOtherRole = new org.pentaho.platform.api.repository2.unified.RepositoryFileAcl.Builder( "f1", "Power User", org.pentaho.platform.api.repository2.unified.RepositoryFileSid.Type.ROLE ).entriesInheriting( false ).build();
    assertTrue( LoadTimeQueries.ownerIsAdmin( byAdmin, "Administrator", admins ) );
    assertFalse( LoadTimeQueries.ownerIsAdmin( bySuzy, "Administrator", admins ) );
    assertTrue( LoadTimeQueries.ownerIsAdmin( byRole, "Administrator", admins ) );
    assertFalse( LoadTimeQueries.ownerIsAdmin( byOtherRole, "Administrator", admins ) );
    assertFalse( LoadTimeQueries.ownerIsAdmin( null, "Administrator", admins ) );
    // the platform's own users count without a role lookup
    assertTrue( LoadTimeQueries.isAdminUser( "pentahoRepoAdmin", "Administrator" ) );
    assertTrue( LoadTimeQueries.isAdminUser( "system", "Administrator" ) );
  }
}
