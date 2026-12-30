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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Charts and pivots built in the dashboard (CWBA-303): checked on the server and capped there. */
class BuilderChartTest {

  /** An analytics plugin with one cube the user can open, answering any MDX with rows × columns cells. */
  static final class FakeCubes implements BuilderResource.Cubes {
    final List<String> ran = new ArrayList<>();
    boolean readable = true;
    int rows = 12;
    int columns = 1;

    @Override
    public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
      if ( !readable || !"SteelWheelsSales".equals( cube ) ) {
        throw new PluginQueries.Failure( 403, "No cube " + cube + " that you can open" );
      }
      return Json.parse( "{\"measures\":[{\"uniqueName\":\"[Measures].[Sales]\"},{\"uniqueName\":\"[Measures].[Quantity]\"}],"
        + "\"dimensions\":[{\"hierarchies\":[{\"uniqueName\":\"[Time]\",\"levels\":[{\"uniqueName\":\"[Time].[Years]\"},{\"uniqueName\":\"[Time].[Months]\"}]}]},"
        + "{\"hierarchies\":[{\"uniqueName\":\"[Markets]\",\"levels\":[{\"uniqueName\":\"[Markets].[Territory]\"}]}]}]}" );
    }

    @Override
    public JsonNode run( String catalog, String mdx ) {
      ran.add( mdx );
      ObjectNode cs = Json.MAPPER.createObjectNode();
      ArrayNode cols = cs.putArray( "columns" );
      for ( int j = 0; j < columns; j++ ) {
        cols.addArray().addObject().put( "u", "[Measures].[M" + j + "]" );
      }
      ArrayNode r = cs.putArray( "rows" );
      ArrayNode cells = cs.putArray( "cells" );
      for ( int i = 0; i < rows; i++ ) {
        r.addArray().addObject().put( "u", "[Time].[" + i + "]" );
        ArrayNode row = cells.addArray();
        for ( int j = 0; j < columns; j++ ) {
          row.addArray().add( i * j ).add( String.valueOf( i * j ) );
        }
      }
      return cs;
    }
  }

  static final String SPEC = "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"rows\":[{\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\"}],\"columns\":[],"
    + "\"measures\":[{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\"}],"
    + "\"filters\":[{\"id\":\"p-t\",\"kind\":\"members\",\"mode\":\"include\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"members\":[]}],\"view\":\"line\"}";
  static final String MDX = "SELECT {[Measures].[Sales]} ON COLUMNS, [Time].[Months].Members ON ROWS FROM [SteelWheelsSales]";

  static String body( String spec, String mdx ) {
    return "{\"query\":{\"kind\":\"analysis\",\"spec\":" + spec + "},\"mdx\":" + Json.MAPPER.valueToTree( mdx ) + "}";
  }

  static BuilderResource resource( FakeCubes cubes ) {
    return new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> false, () -> "suzy", null, cubes );
  }

  static JsonNode ok( LoadTimeQueryResource.Reply r ) {
    assertEquals( 200, r.status, String.valueOf( r.body ) );
    return Json.MAPPER.valueToTree( r.body );
  }

  @Test
  void aChartOnTheCubesOwnFieldsRunsAsTheUser() {
    FakeCubes cubes = new FakeCubes();
    JsonNode cs = ok( resource( cubes ).runChart( body( SPEC, MDX ) ) );
    assertEquals( 12, cs.path( "rows" ).size() );
    assertFalse( cs.path( "truncated" ).asBoolean() );
    assertEquals( InlineCharts.CHART_POINTS, cs.path( "cap" ).asInt() );
    assertEquals( List.of( MDX ), cubes.ran );
  }

  @Test
  void theServerCapsPointsAndSaysWhenItCut() {
    FakeCubes cubes = new FakeCubes();
    cubes.rows = 1500;
    JsonNode cs = ok( resource( cubes ).runChart( body( SPEC, MDX ) ) );
    assertEquals( 1000, cs.path( "rows" ).size(), "1,500 points are cut to 1,000" );
    assertEquals( 1000, cs.path( "cells" ).size() );
    assertTrue( cs.path( "truncated" ).asBoolean() );
    // three series: 333 rows × 3 columns stay within 1,000 points
    cubes.columns = 3;
    cs = ok( resource( cubes ).runChart( body( SPEC, MDX ) ) );
    assertEquals( 333, cs.path( "rows" ).size() );
    assertEquals( 3, cs.path( "cells" ).path( 0 ).size() );
    // more columns than the cap: columns are cut too
    cubes.columns = 2000;
    cubes.rows = 2;
    cs = ok( resource( cubes ).runChart( body( SPEC, MDX ) ) );
    assertEquals( 1000, cs.path( "columns" ).size() );
    assertEquals( 1, cs.path( "rows" ).size() );
    assertEquals( 1000, cs.path( "cells" ).path( 0 ).size() );
    // a pivot table may show more, but the server decides from the view, not from anything the client sends
    cubes.columns = 1;
    cubes.rows = 6000;
    String pivot = body( SPEC.replace( "\"view\":\"line\"", "\"view\":\"table\"" ), MDX );
    cs = ok( resource( cubes ).runChart( pivot.substring( 0, pivot.length() - 1 ) + ",\"cap\":999999}" ) );
    assertEquals( InlineCharts.PIVOT_CELLS, cs.path( "rows" ).size() );
  }

  @Test
  void whatTheDashboardFileSaysIsCheckedAgainstTheCubeAsTheUserReadsIt() {
    FakeCubes cubes = new FakeCubes();
    BuilderResource r = resource( cubes );
    assertEquals( 400, r.runChart( body( SPEC.replace( "[Time].[Months]", "[Time].[Weeks]" ), MDX ) ).status, "a level the cube lacks" );
    assertEquals( 400, r.runChart( body( SPEC.replace( "\"hierarchy\":\"[Time]\"", "\"hierarchy\":\"[Markets]\"" ), MDX ) ).status, "a level in the wrong hierarchy" );
    assertEquals( 400, r.runChart( body( SPEC.replace( "[Measures].[Sales]\"}]", "[Measures].[Salary]\"}]" ), MDX ) ).status, "a measure the cube lacks" );
    assertEquals( 400, r.runChart( body( SPEC.replace( "\"kind\":\"base\"", "\"kind\":\"drillthrough\"" ), MDX ) ).status );
    assertEquals( 400, r.runChart( body( SPEC.replace( "[Markets].[Territory]", "[HR].[Employee]" ), MDX ) ).status, "a filter on a level the cube lacks" );
    assertEquals( 400, r.runChart( body( SPEC, MDX.replace( "[SteelWheelsSales]", "[HR]" ) ) ).status, "MDX reading another cube" );
    assertEquals( 400, r.runChart( body( SPEC, "" ) ).status );
    assertEquals( 400, r.runChart( body( SPEC.replace( "\"kind\":\"analysis\"", "\"kind\":\"report\"" ), MDX ) ).status );
    assertEquals( 413, r.runChart( "x".repeat( BuilderResource.MAX_BODY + 1 ) ).status );
    assertTrue( cubes.ran.isEmpty(), "nothing invalid reaches the analytics plugin" );
  }

  @Test
  void aCubeTheUserCantOpenRunsNothing() {
    FakeCubes cubes = new FakeCubes();
    cubes.readable = false;
    LoadTimeQueryResource.Reply r = resource( cubes ).runChart( body( SPEC, MDX ) );
    assertEquals( 403, r.status );
    assertTrue( cubes.ran.isEmpty() );
  }
}
