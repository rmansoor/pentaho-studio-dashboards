/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The dashboard builder's settings (CWBA-299). */
class BuilderResourceTest {

  @Test
  void onlyAdministratorsChangeTheSwitchAndAnUntrustedFileCountsAsOff() {
    WidgetAssistantTest.MemoryStore store = new WidgetAssistantTest.MemoryStore();
    BuilderResource r = new BuilderResource( store, () -> false, () -> "admin", null );
    assertEquals( Map.of( "onlyCertified", false, "admin", false ), r.settings( false ).body, "off by default" );
    assertEquals( 403, r.save( "{\"onlyCertified\":true}", false ).status );
    assertEquals( null, store.json, "nothing written for a non-administrator" );
    assertEquals( 400, r.save( "{\"onlyCertified\":\"yes\"}", true ).status );
    assertEquals( 400, r.save( "not json", true ).status );
    assertEquals( 200, r.save( "{\"onlyCertified\":true}", true ).status );
    assertEquals( Map.of( "onlyCertified", true, "admin", false ), r.settings( false ).body );
    // a file someone else could have written isn't followed
    store.trusted = false;
    assertEquals( Map.of( "onlyCertified", false, "admin", true ), r.settings( true ).body );
  }

  /** A reporting plugin with one model the user can read, returning {@code rows} rows to any query. */
  static final class FakeReports implements BuilderResource.Reports {
    final List<JsonNode> ran = new ArrayList<>();
    boolean readable = true;
    int rows = 3;

    @Override
    public JsonNode describe( String domain, String model ) throws PluginQueries.Failure {
      if ( !readable || !"sales.xmi".equals( domain ) ) {
        throw new PluginQueries.Failure( 400, "Unknown model " + model );
      }
      return Json.parse( "{\"categories\":[{\"id\":\"c1\",\"columns\":[{\"id\":\"REGION\",\"dataType\":\"STRING\"},"
        + "{\"id\":\"AMOUNT\",\"dataType\":\"NUMERIC\"}]}]}" );
    }

    @Override
    public JsonNode run( JsonNode body ) {
      ran.add( body );
      ObjectNode out = Json.MAPPER.createObjectNode();
      out.putArray( "columns" ).add( "REGION" ).add( "AMOUNT" );
      ArrayNode r = out.putArray( "rows" );
      for ( int i = 0; i < Math.min( rows, body.path( "limit" ).asInt() ); i++ ) {
        r.addArray().add( "R" + i ).add( i );
      }
      return out;
    }
  }

  static String table( String columns, String extra, String filters, boolean preview ) {
    return "{\"preview\":" + preview + ",\"filters\":" + filters + ",\"query\":{\"kind\":\"report\",\"spec\":{\"kind\":\"report\",\"domain\":\"sales.xmi\","
      + "\"model\":\"M\",\"columns\":" + columns + ",\"groups\":[],\"filters\":[],\"options\":{\"distinct\":false,\"rowLimit\":999999}" + extra + "}}}";
  }

  static final String COLS = "[{\"column\":\"REGION\",\"aggregation\":\"NONE\"},{\"column\":\"AMOUNT\",\"aggregation\":\"SUM\",\"sort\":\"DESC\"}]";
  static final String DASH_FILTER = "[{\"column\":\"REGION\",\"op\":\"IN\",\"values\":[\"EMEA\"]}]";

  BuilderResource resource( FakeReports reports ) {
    return new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> false, () -> "suzy", reports );
  }

  @Test
  void aTableIsBuiltOnTheServerFromTheModelsOwnColumnsWithTheDashboardsFilters() {
    FakeReports reports = new FakeReports();
    LoadTimeQueryResource.Reply r = resource( reports ).runTable( table( COLS, "", DASH_FILTER, false ) );
    assertEquals( 200, r.status );
    JsonNode q = reports.ran.get( 0 );
    assertEquals( "sales.xmi", q.path( "domain" ).asText() );
    assertEquals( 2, q.path( "columns" ).size() );
    assertEquals( "SUM", q.path( "columns" ).path( 1 ).path( "aggregation" ).asText() );
    assertEquals( "DESC", q.path( "sorts" ).path( 0 ).path( "dir" ).asText() );
    assertEquals( "EMEA", q.path( "filters" ).path( 0 ).path( "values" ).path( 0 ).asText(), "the dashboard's filter is in the query" );
    // the client asked for 999,999 rows; the server's cap decides
    assertEquals( InlineTables.TABLE_ROWS + 1, q.path( "limit" ).asInt() );
  }

  /** CWBA-529: a filter says what it compares; each row's value (NONE) and a total both reach the query as written. */
  @Test
  void aFilterKeepsWhatItCompares() {
    FakeReports reports = new FakeReports();
    String filters = "[{\"column\":\"AMOUNT\",\"op\":\"GT\",\"values\":[\"5\"],\"aggregation\":\"NONE\"},"
      + "{\"column\":\"AMOUNT\",\"op\":\"GT\",\"values\":[\"100\"],\"aggregation\":\"AVERAGE\"},"
      + "{\"column\":\"REGION\",\"op\":\"IN\",\"values\":[\"EMEA\"]}]";
    assertEquals( 200, resource( reports ).runTable( table( COLS, "", filters, false ) ).status );
    JsonNode f = reports.ran.get( 0 ).path( "filters" );
    assertEquals( "NONE", f.path( 0 ).path( "aggregation" ).asText() );
    assertEquals( "AVERAGE", f.path( 1 ).path( "aggregation" ).asText() );
    assertFalse( f.path( 2 ).has( "aggregation" ), "a filter without a choice is passed on without one" );
  }

  @Test
  void theServerCapsRowsAndSaysWhenItCut() {
    FakeReports reports = new FakeReports();
    reports.rows = 6000;
    JsonNode body = Json.MAPPER.valueToTree( resource( reports ).runTable( table( COLS, "", "[]", false ) ).body );
    assertEquals( InlineTables.TABLE_ROWS, body.path( "rows" ).size(), "a 6,000-row result is cut to 5,000" );
    assertTrue( body.path( "truncated" ).asBoolean() );
    JsonNode preview = Json.MAPPER.valueToTree( resource( reports ).runTable( table( COLS, "", "[]", true ) ).body );
    assertEquals( InlineTables.PREVIEW_ROWS, preview.path( "rows" ).size(), "a preview shows 500" );
    assertTrue( preview.path( "truncated" ).asBoolean() );
    reports.rows = 3;
    JsonNode small = Json.MAPPER.valueToTree( resource( reports ).runTable( table( COLS, "", "[]", false ) ).body );
    assertFalse( small.path( "truncated" ).asBoolean() );
    // a table's own lower limit is kept
    String limited = table( COLS, "", "[]", false ).replace( "\"rowLimit\":999999", "\"rowLimit\":2" );
    JsonNode two = Json.MAPPER.valueToTree( resource( reports ).runTable( limited ).body );
    assertEquals( 2, two.path( "rows" ).size() );
    assertTrue( two.path( "truncated" ).asBoolean() );
  }

  @Test
  void whatTheDashboardFileSaysIsCheckedAgainOnTheServer() {
    FakeReports reports = new FakeReports();
    BuilderResource r = resource( reports );
    // a field the model doesn't have, in a column, a group or a filter
    assertEquals( 400, r.runTable( table( COLS.replace( "AMOUNT", "SALARY" ), "", "[]", false ) ).status );
    assertEquals( 400, r.runTable( table( COLS, "", "[{\"column\":\"SSN\",\"op\":\"IN\",\"values\":[\"1\"]}]", false ) ).status );
    // a hidden or removed column isn't named (CWBA-530)
    LoadTimeQueryResource.Reply hidden = r.runTable( table( COLS, "", "[{\"column\":\"SSN\",\"op\":\"IN\",\"values\":[\"1\"]}]", false ) );
    assertEquals( Map.of( "error", InlineTables.NO_FIELD ), hidden.body );
    assertEquals( 400, r.runTable( table( COLS, "", "[]", false ).replace( "\"groups\":[]", "\"groups\":[{\"column\":\"X\",\"sort\":\"ASC\"}]" ) ).status );
    // its own SQL, a calculated column, a crosstab, another kind
    assertEquals( 400, r.runTable( table( COLS, ",\"source\":{\"kind\":\"sql\",\"sql\":\"select * from users\"}", "[]", false ) ).status );
    assertEquals( 400, r.runTable( table( COLS.replace( "\"sort\":\"DESC\"}", "\"calc\":{\"kind\":\"formula\"}}" ), "", "[]", false ) ).status );
    assertEquals( 400, r.runTable( table( COLS, "", "[]", false ).replace( "\"distinct\":false", "\"layout\":\"crosstab\",\"distinct\":false" ) ).status );
    assertEquals( 400, r.runTable( table( COLS, "", "[]", false ).replace( "\"kind\":\"report\",\"spec\"", "\"kind\":\"analysis\",\"spec\"" ) ).status );
    // operators and aggregations from the fixed lists only
    assertEquals( 400, r.runTable( table( COLS, "", "[{\"column\":\"REGION\",\"op\":\"LIKE '%'; --\",\"values\":[\"x\"]}]", false ) ).status );
    assertEquals( 400, r.runTable( table( COLS.replace( "SUM", "STDDEV" ), "", "[]", false ) ).status );
    assertEquals( 413, r.runTable( "x".repeat( BuilderResource.MAX_BODY + 1 ) ).status );
    assertTrue( reports.ran.isEmpty(), "nothing invalid reaches the reporting plugin" );
  }

  @Test
  void aModelTheUserCantReadRunsNothing() {
    FakeReports reports = new FakeReports();
    reports.readable = false;
    LoadTimeQueryResource.Reply r = resource( reports ).runTable( table( COLS, "", "[]", false ) );
    assertEquals( 403, r.status );
    assertEquals( Map.of( "error", "You don't have access to this data." ), r.body );
    assertTrue( reports.ran.isEmpty() );
  }

  @Test
  void aFailedRunShowsThePluginsMessageOnlyToAdministrators() {
    BuilderResource.Reports broken = new BuilderResource.Reports() {
      @Override
      public JsonNode describe( String domain, String model ) throws PluginQueries.Failure {
        return new FakeReports().describe( domain, model );
      }

      @Override
      public JsonNode run( JsonNode body ) throws PluginQueries.Failure {
        throw new PluginQueries.Failure( 500, "ORA-00942: table SECRET_SALARIES does not exist" );
      }
    };
    BuilderResource user = new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> false, () -> "suzy", broken );
    BuilderResource admin = new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> true, () -> "admin", broken );
    LoadTimeQueryResource.Reply u = user.runTable( table( COLS, "", "[]", false ) );
    assertEquals( 502, u.status );
    assertFalse( String.valueOf( u.body ).contains( "SECRET_SALARIES" ), "a user doesn't see what the plugin said" );
    assertTrue( String.valueOf( admin.runTable( table( COLS, "", "[]", false ) ).body ).contains( "SECRET_SALARIES" ) );
  }
}
