/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-350 through the PDF renderer: a cube chart or KPI tile built in the dashboard runs the query the server builds,
 * whatever the dashboard saved in {@code exec.widgets}, and says in the PDF why it can't run.
 */
class InlineCubeRenderTest {

  static final String TAMPERED = "{\"mdx\":\"SELECT {[Measures].[Salary]} ON COLUMNS FROM [HR]\",\"totalsMdx\":\"SELECT {[Measures].[Salary]} ON 0 FROM [HR]\","
    + "\"measureCaptions\":{},\"params\":[{\"name\":\"evil\",\"label\":\"x\",\"level\":\"[HR].[Employee]\",\"hierarchy\":\"[HR]\",\"values\":[]}],"
    + "\"period\":{\"param\":\"p\",\"kind\":\"olap\",\"level\":\"[HR].[Employee]\",\"hierarchy\":\"[HR]\",\"dateFormat\":\"[yyyy]\",\"onRows\":true}}";

  static String dash( String widgetExtra, String spec, String savedExec, String time ) {
    return "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"Built\",\"theme\":\"light\",\"rowHeight\":40,"
      + "\"parameters\":[{\"name\":\"territory\",\"label\":\"Territory\",\"type\":\"members\",\"defaults\":[]},{\"name\":\"period\",\"label\":\"Period\",\"type\":\"dateRange\",\"defaults\":[]}],"
      + ( time == null ? "" : "\"time\":" + time + "," )
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":12,\"h\":8}]}}],"
      + "\"exec\":{\"widgets\":" + ( savedExec == null ? "{}" : "{\"w1\":" + savedExec + "}" ) + "},"
      + "\"widgets\":[{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"Sales\",\"showTitle\":true," + widgetExtra + "\"query\":{\"kind\":\"analysis\",\"spec\":" + spec + "}}]}";
  }

  /** The files the analytics plugin was asked to run, and the PDF's first page. */
  static final class Run {
    final List<JsonNode> files = new ArrayList<>();
    String page;
  }

  static Run render( String dash, StudioParams params ) throws Exception {
    Run run = new Run();
    // the golden file's cube: dated time levels, depths, captions
    JsonNode meta = ChartFixtures.META;
    BuilderResource.Cubes cubes = new BuilderResource.Cubes() {
      @Override
      public JsonNode describe( String catalog, String cube ) throws org.pentaho.studio.common.PluginQueries.Failure {
        if ( !"SteelWheelsSales".equals( cube ) ) {
          throw new org.pentaho.studio.common.PluginQueries.Failure( 403, "No cube " + cube + " that you can open" );
        }
        return meta;
      }

      @Override
      public JsonNode run( String catalog, String mdx ) {
        throw new AssertionError( "the renderer runs queries through the table source" );
      }
    };
    DashboardRenderer r = new DashboardRenderer( ( file, p ) -> {
      run.files.add( file );
      TableData t = new TableData();
      t.headers.add( "Month" );
      t.headers.add( "Sales" );
      t.keys.add( null );
      t.keys.add( "[Measures].[Sales]" );
      t.numeric.add( false );
      t.numeric.add( true );
      t.labelColumns = 1;
      t.view = "table";
      t.addRow( TableData.RowKind.DATA, List.of( "Jan", "1" ), List.of( "Jan", 1.0 ) );
      return t;
    }, path -> null, src -> null, new BuilderResourceTest.FakeReports(), cubes );
    r.today = LocalDate.of( 2005, 5, 17 );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( Json.parse( dash ), params, out );
    run.page = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    return run;
  }

  @Test
  void aTamperedSavedSnapshotHasNoEffect() throws Exception {
    Run clean = render( dash( "", BuilderChartTest.SPEC, null, null ), StudioParams.none() );
    assertEquals( 1, clean.files.size(), clean.page );
    String built = clean.files.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    assertEquals( InlineWidgetsTest.BUILT, built, "with nothing saved the server still builds the query" );

    Run tampered = render( dash( "", BuilderChartTest.SPEC, TAMPERED, null ), StudioParams.none() );
    assertEquals( 1, tampered.files.size(), tampered.page );
    JsonNode exec = tampered.files.get( 0 ).path( "exec" );
    assertEquals( built, exec.path( "mdx" ).asText() );
    assertEquals( clean.files.get( 0 ).path( "exec" ), exec, "everything the plugin gets is the server's own: MDX, totals, parameters and period" );
    assertFalse( exec.toString().contains( "Salary" ) || exec.toString().contains( "HR" ) || exec.toString().contains( "evil" ), exec.toString() );
    assertFalse( exec.has( "period" ) );
  }

  @Test
  void aTamperedSnapshotCantTurnOnTheServersOwnParameterMarkers() throws Exception {
    Run run = render( dash( "", BuilderChartTest.SPEC, "{\"mdx\":\"x\",\"params\":[{\"name\":\"p-t\",\"label\":\"x\",\"level\":\"[HR].[Employee]\",\"hierarchy\":\"[HR]\",\"values\":[]}]}", null ), StudioParams.none() );
    JsonNode param = run.files.get( 0 ).path( "exec" ).path( "params" ).path( 0 );
    assertEquals( "[Markets].[Territory]", param.path( "level" ).asText(), "the parameter's level is the checked spec's" );
    assertEquals( 1, run.files.get( 0 ).path( "exec" ).path( "params" ).size() );
  }

  @Test
  void theDashboardPeriodIsFilledInTheServersOwnMarker() throws Exception {
    String months = BuilderChartTest.SPEC.replace( "\"view\":\"line\"", "\"view\":\"table\"" );
    Run run = render( dash( "", months, TAMPERED, "{\"parameter\":\"period\"}" ), StudioParams.none() );
    assertEquals( 1, run.files.size(), run.page );
    String mdx = run.files.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    // the default period is the quarter to date: April and May 2005, written as the cube names them
    assertTrue( mdx.contains( "[Time].[Months].Members" ), mdx );
    assertTrue( mdx.contains( "\"[Time].[2005].[QTR2].[Apr]\"" ) && mdx.contains( "\"[Time].[2005].[QTR2].[May]\"" ), mdx );
    assertFalse( mdx.contains( "[Mar]" ), mdx );
    assertFalse( mdx.contains( "/*@p:period" ), mdx );
    assertFalse( mdx.contains( "HR" ) || mdx.contains( "Salary" ), mdx );
  }

  @Test
  void whyAChartCantRunIsPrintedInThePdf() throws Exception {
    String bad = BuilderChartTest.SPEC.replace( "[Time].[Months]", "[HR].[Employee]" );
    Run run = render( dash( "", bad, null, null ), StudioParams.none() );
    assertTrue( run.page.contains( "isn't one of this cube's" ), run.page );
    assertTrue( run.files.isEmpty(), "nothing is run" );

    for ( String[] c : new String[][] {
      { "[Measures].[Sales] -- x", "can't hold comments" },
      { "[Measures].[Sales] /* x */", "can't hold comments" },
      { "1; 2", "one expression" },
      { "1, 2", "comma" },
      { "LookupCube(\\\"HR\\\", \\\"[Measures].[Salary]\\\")", "LookupCube" } } ) {
      String calc = BuilderChartTest.SPEC.replace( "{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\"}",
        "{\"id\":\"m1\",\"kind\":\"calc\",\"caption\":\"C\",\"expression\":\"" + c[0] + "\"}" );
      Run r = render( dash( "", calc, null, null ), StudioParams.none() );
      assertTrue( r.page.replace( "\n", " " ).contains( c[1] ), c[0] + ": " + r.page );
      assertTrue( r.files.isEmpty(), c[0] + ": nothing is run" );
    }
    Run kpi = render( dash( "\"kpi\":{\"measure\":\"[Measures].[Salary]\"},", BuilderChartTest.SPEC, null, null ).replace( "\"type\":\"analysis\"", "\"type\":\"kpi\"" ), StudioParams.none() );
    assertTrue( kpi.page.contains( "can't run: The measure is not in this cube" ), kpi.page );
    assertTrue( kpi.files.isEmpty() );
    Run noAccess = render( dash( "", BuilderChartTest.SPEC.replace( "SteelWheelsSales", "HR" ), null, null ), StudioParams.none() );
    assertTrue( noAccess.page.contains( "No cube HR that you can open" ), noAccess.page );
  }

  @Test
  void aKpiTileRunsTheKpiQueryTheServerBuilds() throws Exception {
    String kpi = "\"kpi\":{\"measure\":\"[Measures].[Quantity]\",\"label\":\"Units\"},";
    Run run = render( dash( kpi, BuilderChartTest.SPEC, TAMPERED, null ).replace( "\"type\":\"analysis\"", "\"type\":\"kpi\"" ), StudioParams.none() );
    assertEquals( 1, run.files.size(), run.page );
    ObjectNode exec = (ObjectNode) run.files.get( 0 ).path( "exec" );
    assertTrue( exec.path( "mdx" ).asText().startsWith( "SELECT\n  NON EMPTY {[Measures].[Quantity]} ON COLUMNS\nFROM [SteelWheelsSales]" ), exec.path( "mdx" ).asText() );
    assertEquals( "Units", exec.path( "measureCaptions" ).path( "[Measures].[Quantity]" ).asText() );
    assertFalse( exec.toString().contains( "Salary" ) );
  }
}
