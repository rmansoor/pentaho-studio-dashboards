package org.pentaho.studio.dashboards;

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
}
