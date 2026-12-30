/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardRendererTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  private static final JsonNode DASH = Json.parse( "{\"kind\":\"dashboard\",\"title\":\"Ops\",\"rowHeight\":40,"
    + "\"parameters\":[{\"name\":\"Territory\",\"label\":\"Territory\",\"defaults\":[{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"}]}],"
    + "\"widgets\":["
    + "{\"id\":\"t\",\"type\":\"text\",\"title\":\"Intro\",\"showTitle\":false,\"x\":0,\"y\":0,\"w\":12,\"h\":2,\"text\":\"# Sales for {Territory}\"},"
    + "{\"id\":\"a\",\"type\":\"analysis\",\"title\":\"By territory\",\"showTitle\":true,\"x\":0,\"y\":2,\"w\":6,\"h\":6,\"path\":\"/a.xview\"},"
    + "{\"id\":\"k\",\"type\":\"kpi\",\"title\":\"KPIs\",\"showTitle\":true,\"x\":6,\"y\":2,\"w\":6,\"h\":3,\"path\":\"/a.xview\"},"
    + "{\"id\":\"p\",\"type\":\"prompt\",\"title\":\"Pick\",\"x\":6,\"y\":5,\"w\":6,\"h\":2},"
    + "{\"id\":\"r\",\"type\":\"report\",\"title\":\"Missing\",\"showTitle\":true,\"x\":0,\"y\":8,\"w\":12,\"h\":4,\"path\":\"/gone.xtable\"}],"
    + "\"exec\":{\"widgets\":{\"a\":{\"mdx\":\"snap\"}}}}" );

  @Test
  void footerShowsRunTimeDataAsOfAndPage() {
    java.util.Date run = new java.util.Date( 1796235780000L );
    java.util.Date asOf = new java.util.Date( 1796235790000L );
    String f = DashboardRenderer.footerText( run, asOf, null, 2 );
    assertTrue( f.matches( "Run \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}  ·  Data as of \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}  ·  Page 2" ), f );
    // a dashboard with no data widgets has no as-of time
    assertTrue( DashboardRenderer.footerText( run, null, null, 1 ).matches( "Run [^·]+  ·  Page 1" ) );
    // CWBA-189: the source's load time, when known
    assertTrue( DashboardRenderer.footerText( run, asOf, asOf, 3 ).matches( "Run [^·]+  ·  Data as of [^·]+  ·  Source loaded \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}  ·  Page 3" ) );
  }

  @Test
  void readsTheLoadTimeFromAQueryCell() throws Exception {
    java.text.SimpleDateFormat f = new java.text.SimpleDateFormat( "yyyy-MM-dd HH:mm:ss" );
    assertEquals( f.parse( "2026-12-02 06:00:00" ), DashboardRenderer.parseLoadTime( Json.parse( "[\"2026-12-02T06:00:00\"]" ).get( 0 ) ) );
    assertEquals( f.parse( "2026-12-02 00:00:00" ), DashboardRenderer.parseLoadTime( Json.parse( "[\"2026-12-02\"]" ).get( 0 ) ) );
    assertEquals( new java.util.Date( 1796235780000L ), DashboardRenderer.parseLoadTime( Json.parse( "[1796235780000]" ).get( 0 ) ) );
    for ( String bad : List.of( "[null]", "[\"n/a\"]", "[\"2026-13-45T99:00:00\"]", "[0]" ) ) {
      assertEquals( null, DashboardRenderer.parseLoadTime( Json.parse( bad ).get( 0 ) ), bad );
    }
  }

  @Test
  void thePdfFooterShowsTheSourceLoadTimeOnlyWhenConfiguredAndReadable() throws Exception {
    DashboardRenderer.TableSource stub = ( file, params ) -> table();
    DashboardRenderer.FileReader files = path -> Json.parse( "{\"kind\":\"analysis\",\"exec\":{\"mdx\":\"live\"}}" );
    JsonNode configured = ( (com.fasterxml.jackson.databind.node.ObjectNode) DASH.deepCopy() ).set( "freshness",
      Json.parse( "{\"sourceLoad\":{\"domain\":\"audit.xmi\",\"model\":\"BV\",\"column\":\"LOAD_TS\"}}" ) );
    List<JsonNode> asked = new ArrayList<>();
    java.util.Date loaded = new java.text.SimpleDateFormat( "yyyy-MM-dd HH:mm" ).parse( "2026-12-02 06:00" );
    assertTrue( page1( new DashboardRenderer( stub, files, src -> {
      asked.add( src );
      return loaded;
    } ), configured ).contains( "Source loaded 2026-12-02 06:00" ) );
    assertEquals( "LOAD_TS", asked.get( 0 ).path( "column" ).asText() );
    // not configured: never asked; failing: left out, and the PDF still renders
    assertTrue( !page1( new DashboardRenderer( stub, files, src -> {
      throw new AssertionError( "asked without a sourceLoad" );
    } ), DASH ).contains( "Source loaded" ) );
    assertTrue( !page1( new DashboardRenderer( stub, files, src -> {
      throw new IllegalStateException( "No installed plugin answers xtable.query" );
    } ), configured ).contains( "Source loaded" ) );
  }

  private static String page1( DashboardRenderer r, JsonNode dash ) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    return new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
  }

  @Test
  void kpiTileQueriesRunOverTheirTimeLevelNotTheAnalysisRows() {
    JsonNode rows = DashboardRenderer.kpiRows( Json.parse( "{\"measure\":\"m\",\"compareLevel\":\"[Time].[Months]\"}" ) );
    // CWBA-850: with the year in each caption ("May 2005"), so the PDF tile reads as the browser's
    assertEquals( "[{\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"caption\":\"Months\",\"withYear\":true}]", rows.toString() );
    assertEquals( "[Time.Weekly]", DashboardRenderer.kpiRows( Json.parse( "{\"compareLevel\":\"[Time.Weekly].[Week]\"}" ) ).get( 0 ).path( "hierarchy" ).asText() );
    assertEquals( 0, DashboardRenderer.kpiRows( Json.parse( "{\"measure\":\"m\"}" ) ).size() );
  }

  @Test
  void rendersAllWidgetKindsAndSurvivesBrokenOnes() throws Exception {
    List<String> seen = new ArrayList<>();
    DashboardRenderer.TableSource stub = ( file, params ) -> {
      seen.add( file.path( "exec" ).path( "mdx" ).asText() + "|" + params.get( "Territory" ).get( 0 ).c );
      TableData t = table();
      t.view = "column";
      return t;
    };
    DashboardRenderer r = new DashboardRenderer( stub, path -> {
      if ( path.equals( "/gone.xtable" ) ) {
        throw new Json.BadRequest( "/gone.xtable was not found" );
      }
      return Json.parse( "{\"kind\":\"analysis\",\"exec\":{\"mdx\":\"live\"}}" );
    } );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( DASH, StudioParams.parse( "{\"Territory\":[{\"u\":\"[Markets].[NA]\",\"c\":\"NA\"}]}" ), out );
    byte[] pdf = out.toByteArray();
    assertTrue( new String( pdf, 0, 5, StandardCharsets.US_ASCII ).startsWith( "%PDF" ) );
    // the chart is drawn as vectors (CWBA-165): a form XObject, and no "shown as a table"
    String raw = new String( pdf, StandardCharsets.ISO_8859_1 );
    assertTrue( raw.contains( "/Subtype/Form" ), "expected the chart as a form XObject" );
    // the bound widget used the dashboard snapshot, the KPI widget the live file; both got the schedule's value
    assertEquals( List.of( "snap|NA", "live|NA" ), seen );
    // CWBA-143: every page ends with the run time, the data's as-of time and the page number
    String page1 = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( pdf ) ).getTextFromPage( 1 );
    assertFalse( page1.contains( DashboardRenderer.TABLE_INSTEAD ), page1 );
    assertTrue( page1.matches( "(?s).*Run \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}.*Data as of \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}.*Page 1.*" ), page1 );
    Path dir = Path.of( "target" );
    Files.createDirectories( dir );
    Files.write( dir.resolve( "dashboard-test.pdf" ), pdf );
  }

  @Test
  void defaultsApplyWithoutOverrides() {
    StudioParams p = DashboardRenderer.effectiveParams( DASH, StudioParams.none() );
    assertEquals( "EMEA", p.get( "Territory" ).get( 0 ).c );
    assertEquals( "Sales for EMEA, All", DashboardRenderer.interpolate( "Sales for {Territory}, {Other}", p ) );
  }

  /** The rows become the pivot model the browser's chart code draws from (CWBA-165); totals stay out of the series. */
  @Test
  void chartInput() throws Exception {
    TableData t = table();
    for ( String v : org.pentaho.studio.render.PdfCharts.TYPES ) {
      t.view = v;
      com.fasterxml.jackson.databind.node.ObjectNode in = org.pentaho.studio.render.PdfCharts.input( t, null, null, null, null, 400, 240 );
      if ( List.of( "geomap", "usmap", "pointmap" ).contains( v ) && org.pentaho.studio.render.ChartKernel.mapTopology( "world", null ) == null ) {
        continue; // the maps come with the built kernel
      }
      assertNotNull( in, v );
      assertEquals( v, in.path( "view" ).asText() );
    }
    t.view = "column";
    JsonNode model = org.pentaho.studio.render.PdfCharts.input( t, null, null, null, null, 400, 240 ).path( "model" );
    assertEquals( "Territory", model.path( "rowLevels" ).get( 0 ).path( "caption" ).asText() );
    assertEquals( "Sales", model.path( "columns" ).get( 0 ).path( "measure" ).path( "caption" ).asText() );
    assertEquals( List.of( "data", "data", "total" ), model.path( "rows" ).findValuesAsText( "kind" ) );
    assertEquals( 12000d, model.path( "rows" ).get( 1 ).path( "values" ).get( 0 ).asDouble() );
    t.view = "treemap";
    assertNotNull( org.pentaho.studio.render.PdfCharts.input( t, null, null, null, null, 400, 240 ) );
    t.view = "table";
    assertNull( org.pentaho.studio.render.PdfCharts.image( null, t, null, null, null, null, 400, 240 ) );
  }

  static TableData table() {
    TableData t = new TableData();
    t.labelColumns = 1;
    t.headers.addAll( List.of( "Territory", "Sales" ) );
    t.numeric.addAll( List.of( false, true ) );
    t.keys.addAll( new ArrayList<>( java.util.Arrays.asList( null, "[Measures].[Sales]" ) ) );
    for ( Object[] r : new Object[][] { { "EMEA", 4000d }, { "APAC", 12000d } } ) {
      t.addRow( TableData.RowKind.DATA, new ArrayList<>( List.of( (String) r[ 0 ], String.valueOf( r[ 1 ] ) ) ),
        new ArrayList<>( java.util.Arrays.asList( r[ 0 ], r[ 1 ] ) ) );
    }
    t.addRow( TableData.RowKind.TOTAL, new ArrayList<>( List.of( "Grand total", "16000.0" ) ),
      new ArrayList<>( java.util.Arrays.asList( "Grand total", 16000d ) ) );
    return t;
  }

  /** CWBA-407: the plugin that runs a saved analysis is told the run's date, and the PDF names the periods it used. */
  @Test
  void savedAnalysesCountBackFromTheRunsDate() throws Exception {
    String file = "{\"kind\":\"analysis\",\"title\":\"A\",\"filters\":[{\"kind\":\"relativeDate\",\"hierarchy\":\"[Time]\",\"caption\":\"Month\",\"count\":3,\"includeCurrent\":true,"
      + "\"dateFormat\":\"[yyyy].[M]\"}],\"exec\":{\"mdx\":\"SELECT\"}}";
    java.util.List<JsonNode> ran = new java.util.ArrayList<>();
    DashboardRenderer r = new DashboardRenderer( ( f, p ) -> {
      ran.add( f );
      TableData t = new TableData();
      t.subtitle = "Month: last 3 (2026 10 to 2026 12)";
      t.headers.add( "Territory" );
      t.numeric.add( false );
      t.keys.add( null );
      t.labelColumns = 1;
      t.view = "table";
      t.addRow( TableData.RowKind.DATA, java.util.List.of( "EMEA" ), java.util.List.of( "EMEA" ) );
      return t;
    }, path -> Json.parse( path.endsWith( "plain.xview" ) ? "{\"kind\":\"analysis\",\"title\":\"B\",\"exec\":{\"mdx\":\"SELECT\"}}" : file ) );
    r.today = java.time.LocalDate.of( 2026, 12, 16 );
    String dash = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"D\",\"theme\":\"light\",\"rowHeight\":40,\"parameters\":[],\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":["
      + "{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":6,\"h\":8},{\"i\":\"w2\",\"x\":6,\"y\":0,\"w\":6,\"h\":8}]}}],\"widgets\":["
      + "{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"A\",\"path\":\"/a.xview\"},{\"id\":\"w2\",\"type\":\"analysis\",\"title\":\"B\",\"path\":\"/plain.xview\"}]}";
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( Json.parse( dash ), StudioParams.none(), out );
    assertEquals( "2026-12-16", ran.get( 0 ).path( "exec" ).path( "runDate" ).asText() );
    assertFalse( ran.get( 1 ).path( "exec" ).has( "runDate" ) );
    String page = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 ).replace( "\n", " " );
    assertEquals( 2, page.split( "Month: last 3", -1 ).length, "shown once, for the widget with a date filter: " + page );
  }
}
