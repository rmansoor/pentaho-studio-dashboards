/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-196: the dashboard period in scheduled PDFs. */
class PeriodRunTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  private static final LocalDate MAY_31 = LocalDate.of( 2005, 5, 31 );

  private static Periods.Window win( String from, String to ) {
    return new Periods.Window( LocalDate.parse( from ), LocalDate.parse( to ) );
  }

  private static List<StudioParams.Value> val( String... us ) {
    List<StudioParams.Value> out = new ArrayList<>();
    for ( String u : us ) {
      out.add( new StudioParams.Value( u, u ) );
    }
    return out;
  }

  // ------------------------------------------------------------------ windows (mirror time.test.ts)

  @Test
  void windowsCountBackFromTheAnchor() {
    assertEquals( win( "2005-04-01", "2005-05-31" ), Periods.window( val( "td:quarter" ), MAY_31 ) );
    assertEquals( win( "2005-01-01", "2005-05-31" ), Periods.window( val( "td:year" ), MAY_31 ) );
    assertEquals( win( "2005-03-01", "2005-05-31" ), Periods.window( val( "rel:3:month:1" ), MAY_31 ) );
    // last 3 whole months: the current one left out
    assertEquals( win( "2005-02-01", "2005-04-30" ), Periods.window( val( "rel:3:month:0" ), MAY_31 ) );
    assertEquals( win( "2004-02-01", "2004-03-15" ), Periods.window( val( "d:2004-03-15", "d:2004-02-01" ), MAY_31 ) );
    assertNull( Periods.window( val( "[Time].[2004]" ), MAY_31 ) );
  }

  @Test
  void comparisonWindows() {
    Periods.Window qtd = win( "2005-04-01", "2005-05-31" );
    assertEquals( win( "2004-04-01", "2004-05-31" ), Periods.compare( val( "td:quarter" ), qtd, "yearAgo" ) );
    // the previous quarter to the same day; May 31 clamps to Feb 28
    assertEquals( win( "2005-01-01", "2005-02-28" ), Periods.compare( val( "td:quarter" ), qtd, "previous" ) );
    assertEquals( win( "2004-12-01", "2005-02-28" ), Periods.compare( val( "rel:3:month:1" ), win( "2005-03-01", "2005-05-31" ), "previous" ) );
    // a custom range: as many days just before
    assertEquals( win( "2004-01-21", "2004-01-31" ), Periods.compare( val( "d:2004-02-01", "d:2004-02-11" ), win( "2004-02-01", "2004-02-11" ), "previous" ) );
  }

  @Test
  void contextUsesAsOfAndTheDefaultPeriod() {
    JsonNode dash = Json.parse( "{\"time\":{\"parameter\":\"period\",\"compare\":\"yearAgo\",\"asOf\":\"2005-05-31\"}}" );
    Periods.Context c = Periods.context( dash, StudioParams.none(), LocalDate.of( 2026, 12, 3 ) );
    assertEquals( win( "2005-04-01", "2005-05-31" ), c.current );
    assertEquals( win( "2004-04-01", "2004-05-31" ), c.compare );
    assertEquals( "Quarter to date (Apr 1 – May 31, 2005)  vs same period last year (Apr 1 – May 31, 2004)", c.periodText );
    assertNull( Periods.context( Json.parse( "{}" ), StudioParams.none(), MAY_31 ) );
  }

  @Test
  void periodsAsMembers() {
    assertEquals( List.of( "[Time].[2005].[QTR1]", "[Time].[2005].[QTR2]" ),
      Periods.members( "[Time]", "[yyyy].['QTR'q]", win( "2005-02-10", "2005-05-31" ) ) );
    assertEquals( List.of( "[Time].[2005].[QTR2].[Apr]", "[Time].[2005].[QTR2].[May]" ),
      Periods.members( "[Time]", "[yyyy].['QTR'q].[MMM]", win( "2005-04-01", "2005-05-31" ) ) );
    assertEquals( "Filter([Time].[Months].Members, [Time].CurrentMember.UniqueName = \"[Time].[2005]\")",
      Periods.memberSet( "[Time].[Months]", "[Time]", List.of( "[Time].[2005]" ) ) );
    assertEquals( "{}", Periods.memberSet( "[Time].[Months]", "[Time]", List.of() ) );
  }

  // ------------------------------------------------------------------ snapshots

  private static final JsonNode OLAP_SNAP = Json.parse( "{\"mdx\":\"SELECT x ON 0 FROM [C] WHERE /*@p:period*/{[Time].[Quarters].Members}/*@/p*/\","
    + "\"totalsMdx\":\"T /*@p:period*/{[Time].[Quarters].Members}/*@/p*/ /*@p:Territory*/{[Markets].[EMEA]}/*@/p*/\","
    + "\"totals\":[{\"rows\":0,\"mdx\":\"S /*@p:period*/{[Time].[Quarters].Members}/*@/p*/\"},{\"rows\":\"grand\",\"mdx\":null}],"
    + "\"params\":[{\"name\":\"period\",\"level\":\"[Time].[Quarters]\",\"hierarchy\":\"[Time]\",\"values\":[],\"allowAll\":true},"
    + "{\"name\":\"Territory\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"values\":[]}],"
    + "\"period\":{\"param\":\"period\",\"kind\":\"olap\",\"level\":\"[Time].[Quarters]\",\"hierarchy\":\"[Time]\",\"dateFormat\":\"[yyyy].['QTR'q]\",\"onRows\":true}}" );

  @Test
  void cubeSnapshotGetsTheWindowsPeriods() {
    JsonNode out = PeriodRun.apply( OLAP_SNAP, win( "2005-04-01", "2005-05-31" ) );
    String set = "Filter([Time].[Quarters].Members, [Time].CurrentMember.UniqueName = \"[Time].[2005].[QTR2]\")";
    assertEquals( "SELECT x ON 0 FROM [C] WHERE " + set, out.path( "mdx" ).asText() );
    // other parameters' markers are left for StudioParams
    assertEquals( "T " + set + " /*@p:Territory*/{[Markets].[EMEA]}/*@/p*/", out.path( "totalsMdx" ).asText() );
    assertEquals( "S " + set, out.path( "totals" ).get( 0 ).path( "mdx" ).asText() );
    assertTrue( out.path( "totals" ).get( 1 ).path( "mdx" ).isNull() );
    assertEquals( 1, out.path( "params" ).size() );
    assertEquals( "Territory", out.path( "params" ).get( 0 ).path( "name" ).asText() );
    // the saved snapshot is untouched
    assertTrue( OLAP_SNAP.path( "mdx" ).asText().contains( "/*@p:period*/" ) );
  }

  @Test
  void badPeriodNamesAreRefused() {
    for ( String bad : new String[] { "[Time]) ON 0 FROM x --", "Time.Quarters", "[Markets].[Territory]" } ) {
      String snap = OLAP_SNAP.toString().replace( "\"level\":\"[Time].[Quarters]\",\"hierarchy\":\"[Time]\",\"dateFormat\"",
        "\"level\":" + Json.MAPPER.valueToTree( bad ) + ",\"hierarchy\":\"[Time]\",\"dateFormat\"" );
      assertThrows( Json.BadRequest.class, () -> PeriodRun.apply( Json.parse( snap ), win( "2005-04-01", "2005-05-31" ) ), bad );
    }
  }

  @Test
  void reportSnapshotFiltersTheDateColumn() {
    JsonNode snap = Json.parse( "{\"query\":{\"filters\":[{\"column\":\"BC_ORDERS_ORDERDATE\",\"op\":\"IN\",\"values\":[],\"param\":\"period\"},"
      + "{\"column\":\"BC_CUSTOMER_COUNTRY\",\"op\":\"IN\",\"values\":[\"France\"],\"param\":\"f1\"}]},"
      + "\"params\":[{\"name\":\"period\"},{\"name\":\"f1\"}],\"period\":{\"param\":\"period\",\"kind\":\"report\",\"column\":\"BC_ORDERS_ORDERDATE\"}}" );
    JsonNode out = PeriodRun.apply( snap, win( "2005-04-01", "2005-05-31" ) );
    JsonNode f = out.path( "query" ).path( "filters" ).get( 0 );
    assertEquals( "BETWEEN", f.path( "op" ).asText() );
    assertEquals( "[\"2005-04-01\",\"2005-05-31\"]", f.path( "values" ).toString() );
    assertFalse( f.has( "param" ) );
    assertEquals( "f1", out.path( "query" ).path( "filters" ).get( 1 ).path( "param" ).asText() );
    assertEquals( "EQUAL", PeriodRun.apply( snap, win( "2005-04-01", "2005-04-01" ) ).path( "query" ).path( "filters" ).get( 0 ).path( "op" ).asText() );
  }

  // ------------------------------------------------------------------ comparison

  static TableData table( String label, Object[][] rows ) {
    TableData t = new TableData();
    t.labelColumns = 1;
    t.headers.addAll( List.of( label, "Sales" ) );
    t.numeric.addAll( List.of( false, true ) );
    t.keys.addAll( Arrays.asList( null, "[Measures].[Sales]" ) );
    for ( Object[] r : rows ) {
      TableData.RowKind kind = "Grand total".equals( r[ 0 ] ) ? TableData.RowKind.TOTAL : TableData.RowKind.DATA;
      t.addRow( kind, new ArrayList<>( List.of( (String) r[ 0 ], String.valueOf( r[ 1 ] ) ) ), new ArrayList<>( Arrays.asList( r[ 0 ], r[ 1 ] ) ) );
    }
    return t;
  }

  @Test
  void comparisonMatchesRowsByLabel() {
    TableData cur = table( "Line", new Object[][] { { "Cars", 200d }, { "Ships", 50d }, { "Grand total", 250d } } );
    TableData was = table( "Line", new Object[][] { { "Ships", 100d }, { "Cars", 160d }, { "Grand total", 260d } } );
    TableData m = PeriodRun.merge( cur, was, "last year", false, true );
    assertEquals( List.of( "Line", "Sales", "Sales · last year", "Sales change %" ), m.headers );
    assertEquals( Arrays.asList( "Cars", 200d, 160d, 0.25 ), m.rows.get( 0 ).raw );
    assertEquals( "+25%", m.rows.get( 0 ).cells.get( 3 ) );
    assertEquals( "-50%", m.rows.get( 1 ).cells.get( 3 ) );
    assertEquals( 260d, m.rows.get( 2 ).raw.get( 2 ) );
    assertEquals( "cmp:[Measures].[Sales]", m.keys.get( 2 ) );
  }

  @Test
  void periodRowsMatchByPositionAndMissingOnesStayEmpty() {
    TableData cur = table( "Quarter", new Object[][] { { "2005 QTR2", 300d }, { "2005 QTR3", 10d } } );
    TableData was = table( "Quarter", new Object[][] { { "2004 QTR2", 150d } } );
    TableData m = PeriodRun.merge( cur, was, "last year", true, false );
    assertEquals( List.of( "Quarter", "Sales", "Sales · last year" ), m.headers );
    assertEquals( 150d, m.rows.get( 0 ).raw.get( 2 ) );
    assertNull( m.rows.get( 1 ).raw.get( 2 ) );
    assertEquals( "", m.rows.get( 1 ).cells.get( 2 ) );
  }

  @Test
  void periodColumnsKeepTheComparisonsCaption() {
    TableData cur = table( "Line", new Object[][] { { "Cars", 200d } } );
    cur.headers.set( 1, "2005" );
    TableData was = table( "Line", new Object[][] { { "Cars", 100d } } );
    was.headers.set( 1, "2004" );
    TableData m = PeriodRun.merge( cur, was, "last year", false, false );
    assertEquals( "2004 · last year", m.headers.get( 2 ) );
    assertEquals( 100d, m.rows.get( 0 ).raw.get( 2 ) );
  }

  @Test
  void aSinglePointLineStaysALine() throws Exception {
    // the browser draws a line through one point as a dot, and so does the PDF since CWBA-165 (JFreeChart drew nothing)
    TableData one = table( "Quarter", new Object[][] { { "2005 QTR2", 300d } } );
    one.view = "line";
    assertEquals( "line", org.pentaho.studio.render.PdfCharts.input( one, null, null, null, null, 400, 240 ).path( "view" ).asText() );
  }

  @Test
  void reportTotalsOnlyAddUpColumnsThatAddUp() {
    JsonNode report = Json.parse( "{\"columns\":[{\"caption\":\"Sales\",\"dataType\":\"NUMERIC\",\"aggregation\":\"SUM\"},"
      + "{\"caption\":\"Avg\",\"dataType\":\"NUMERIC\",\"aggregation\":\"AVERAGE\"}]}" );
    TableData cur = table( "Line", new Object[][] { { "Cars", 200d }, { "Ships", 100d } } );
    TableData was = table( "Line", new Object[][] { { "Cars", 240d } } );
    cur.labelColumns = 0;
    was.labelColumns = 0;
    assertEquals( List.of( "Sales: 300 vs 240 last year (+25%)" ), PeriodRun.reportTotals( report, cur, was, "last year" ) );
  }

  // ------------------------------------------------------------------ the PDF

  @Test
  void scheduledPdfRunsBothWindowsAndShowsThePeriod() throws Exception {
    JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"title\":\"Sales\",\"rowHeight\":40,"
      + "\"time\":{\"parameter\":\"period\",\"compare\":\"yearAgo\",\"asOf\":\"2005-05-31\"},"
      + "\"parameters\":[{\"name\":\"period\",\"label\":\"Period\",\"type\":\"period\",\"defaults\":[{\"u\":\"td:quarter\",\"c\":\"Quarter to date\"}]}],"
      + "\"widgets\":[{\"id\":\"a\",\"type\":\"analysis\",\"title\":\"By quarter\",\"showTitle\":true,\"x\":0,\"y\":0,\"w\":6,\"h\":6,\"path\":\"/a.xview\"},"
      + "{\"id\":\"k\",\"type\":\"kpi\",\"title\":\"Sales\",\"x\":6,\"y\":0,\"w\":6,\"h\":3,\"path\":\"/a.xview\",\"kpi\":{\"measure\":\"[Measures].[Sales]\",\"compare\":\"previous\",\"compareLevel\":\"[Time].[Quarters]\"}}],"
      + "\"exec\":{\"widgets\":{\"a\":" + OLAP_SNAP + ",\"k\":" + OLAP_SNAP.toString().replace( "\"onRows\":true}", "\"onRows\":false,\"kpi\":{\"measure\":\"[Measures].[Sales]\",\"compare\":\"none\"}}" ) + "}}}" );
    List<String> seen = new ArrayList<>();
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> {
      String mdx = file.path( "exec" ).path( "mdx" ).asText();
      seen.add( mdx.contains( "[2005].[QTR2]" ) ? "2005" : mdx.contains( "[2004].[QTR2]" ) ? "2004" : mdx );
      // the KPI query has no rows: the period's total
      assertEquals( 0, file.path( "rows" ).size() );
      TableData t = table( "Quarter", new Object[][] { { "Q2", mdx.contains( "2005" ) ? 869565d : 479587d } } );
      t.view = "table";
      return t;
    }, p -> Json.parse( "{\"kind\":\"analysis\",\"rows\":[]}" ) );
    r.today = LocalDate.of( 2026, 12, 3 );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    assertEquals( List.of( "2005", "2004", "2005", "2004" ), seen );
    String text = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    assertTrue( text.contains( "Period: Quarter to date (Apr 1 – May 31, 2005)" ), text );
    assertTrue( text.contains( "Sales · last year" ), text );
    assertTrue( text.contains( "+81.3% (+389,978) vs same period last year (479587.0)" ), text );
    // the period isn't repeated among the filters
    assertFalse( text.contains( "Period: Quarter to date  ·" ), text );
  }
}
