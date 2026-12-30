/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-820: a drill step on the server, and one widget's data as the PDF computes it. */
class EmbedDrillTest {
  static final String STEP = "{\"from\":{\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"},"
    + "\"member\":{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"},\"to\":{\"level\":\"[Markets].[Country]\",\"caption\":\"Country\"}}";

  @Test
  void aStepKeepsTheMemberAndShowsTheNextLevel() {
    JsonNode spec = Json.parse( EmbedInteractiveTest.DASH ).path( "widgets" ).path( 0 ).path( "query" ).path( "spec" );
    JsonNode out = EmbedDrill.apply( spec, Json.parse( "[" + STEP + "]" ) );
    assertEquals( "[Markets].[Country]", out.path( "rows" ).path( 0 ).path( "level" ).asText() );
    JsonNode f = out.path( "filters" ).path( 0 );
    assertEquals( "drill-0", f.path( "id" ).asText() );
    assertEquals( "[Markets].[Territory]", f.path( "level" ).asText() );
    assertEquals( "[Markets].[EMEA]", f.path( "members" ).path( 0 ).path( "u" ).asText() );
  }

  @Test
  void aCaptionIsAStringInTheQueryNeverMdx() {
    String mdx = EmbedDrill.findMdx( "SteelWheelsSales", "[Markets].[Territory]", "[Markets]", null, "x\") ON 0 FROM [HR] --" );
    assertTrue( mdx.contains( "Caption = \"x\"\") ON 0 FROM [HR] --\"" ), mdx );
    assertTrue( mdx.endsWith( "FROM [SteelWheelsSales]" ), mdx );
  }

  @Test
  void aSecondStepLooksOnlyUnderTheMemberTheFirstKept() throws Exception {
    org.pentaho.studio.mdx.CubeModel cube = new org.pentaho.studio.mdx.CubeModel( ChartFixtures.META );
    JsonNode spec = Json.parse( EmbedInteractiveTest.DASH ).path( "widgets" ).path( 0 ).path( "query" ).path( "spec" );
    List<String> within = new ArrayList<>();
    List<EmbedDrill.Step> steps = EmbedDrill.check( spec, Json.parse( "[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"EMEA\"}},"
      + "{\"from\":{\"level\":\"[Markets].[Country]\"},\"member\":{\"c\":\"France\"}}]" ), cube, ( level, in, caption ) -> {
        within.add( String.valueOf( in ) );
        return "[Markets].[Territory]".equals( level ) ? "[Markets].[EMEA]" : "[Markets].[EMEA].[France]";
      } );
    assertEquals( 2, steps.size() );
    assertEquals( List.of( "null", "[Markets].[EMEA]" ), within );
    assertEquals( "[Markets].[State Province]", steps.get( 1 ).toLevel() );
    assertThrows( EmbedDrill.Refused.class, () -> EmbedDrill.check( spec, Json.parse( "[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"EMEA\"}}]" ),
      cube, ( level, in, caption ) -> "[Time].[2005]" ), "a member of another hierarchy" );
    assertThrows( EmbedDrill.Refused.class, () -> EmbedDrill.check( spec, Json.parse( "[{\"from\":{\"level\":\"[Markets].[State Province]\"},\"member\":{\"c\":\"x\"}}]" ),
      cube, ( level, in, caption ) -> "[Markets].[x]" ), "a level the widget doesn't show" );
  }

  @Test
  void theRendererRunsTheDrilledQueryItBuildsItself() throws Exception {
    List<JsonNode> ran = new ArrayList<>();
    List<StudioParams> with = new ArrayList<>();
    DashboardRenderer r = new DashboardRenderer( ( file, p ) -> {
      ran.add( file );
      with.add( p );
      TableData t = new TableData();
      t.headers.add( "Country" );
      t.addRow( TableData.RowKind.DATA, List.of( "France" ), List.of( "France" ) );
      return t;
    }, path -> null, src -> null, new BuilderResourceTest.FakeReports(), new EmbedInteractiveTest.Cubes() );
    r.today = LocalDate.of( 2005, 5, 17 );
    JsonNode dash = Json.parse( EmbedInteractiveTest.DASH );
    TableData t = r.data( dash, "w1", StudioParams.none(), Json.parse( "[" + STEP + "]" ) );
    assertEquals( "France", t.rows.get( 0 ).cells.get( 0 ) );
    String mdx = ran.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    assertTrue( mdx.contains( "[Markets].[Country]" ), mdx );
    assertFalse( mdx.contains( "[Markets].[Territory].Members ON ROWS" ), mdx );
    // the step's member reaches the query through the parameter bound to its level, for this widget only
    assertEquals( "[Markets].[EMEA]", with.get( 0 ).get( "territory" ).get( 0 ).u );

    assertThrows( DashboardRenderer.NotShown.class, () -> r.data( dash, "r1", StudioParams.none(), Json.parse( "[" + STEP + "]" ) ) );
  }

  @Test
  void aChartWidgetIsDrawnFromItsRowsWithTheSharedChartCode() throws Exception {
    DashboardRenderer r = new DashboardRenderer( ( file, p ) -> {
      TableData t = new TableData();
      t.headers.add( "Territory" );
      t.headers.add( "Sales" );
      t.keys.add( null );
      t.keys.add( "[Measures].[Sales]" );
      t.numeric.add( false );
      t.numeric.add( true );
      t.labelColumns = 1;
      t.view = "column";
      t.addRow( TableData.RowKind.DATA, List.of( "EMEA", "10" ), List.of( "EMEA", 10.0 ) );
      t.addRow( TableData.RowKind.DATA, List.of( "NA", "20" ), List.of( "NA", 20.0 ) );
      return t;
    }, path -> null, src -> null, new BuilderResourceTest.FakeReports(), new EmbedInteractiveTest.Cubes() );
    r.today = LocalDate.of( 2005, 5, 17 );
    JsonNode dash = Json.parse( EmbedInteractiveTest.DASH.replace( "\"view\":\"table\"", "\"view\":\"column\"" ) );
    TableData t = r.data( dash, "w1", StudioParams.none(), null );
    assertTrue( t.chartSvg != null && t.chartSvg.contains( "<svg" ), String.valueOf( t.chartSvg ) );
    assertTrue( t.chartSvg.contains( "EMEA" ), "drawn from the widget's rows" );
    assertThrows( DashboardRenderer.NotShown.class, () -> r.data( dash, "t1", StudioParams.none(), null ) );
  }
}
