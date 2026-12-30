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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Widgets built in the dashboard, run on the server for PDFs and schedules (CWBA-308): checked as the endpoints check them. */
class InlineWidgetsTest {

  static JsonNode widget( String query, String extra ) {
    return Json.parse( "{\"id\":\"w1\",\"type\":\"report\",\"title\":\"Orders\",\"showTitle\":true,\"query\":" + query + extra + "}" );
  }

  static final String TABLE = "{\"kind\":\"report\",\"spec\":{\"kind\":\"report\",\"domain\":\"sales.xmi\",\"model\":\"M\",\"groups\":[],\"filters\":[],"
    + "\"columns\":[{\"column\":\"REGION\",\"caption\":\"Region\",\"aggregation\":\"NONE\"},{\"column\":\"AMOUNT\",\"caption\":\"Amount\",\"aggregation\":\"SUM\"}],"
    + "\"options\":{\"distinct\":false,\"rowLimit\":999999}}}";
  static final String BOUND = ",\"bindings\":[{\"parameter\":\"region\",\"target\":{\"kind\":\"metaColumn\",\"column\":\"REGION\",\"category\":\"c1\",\"caption\":\"Region\",\"dataType\":\"STRING\"}},"
    + "{\"parameter\":\"region\",\"target\":{\"kind\":\"olapLevel\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}}]";

  static StudioParams params( String name, String... captions ) {
    List<StudioParams.Value> vals = new ArrayList<>();
    for ( String c : captions ) {
      vals.add( new StudioParams.Value( "[Markets].[" + c + "]", c ) );
    }
    return StudioParams.none().with( Map.of( name, vals ) );
  }

  @Test
  void theScheduleFiltersBoundColumnsByItsValues() {
    JsonNode f = InlineWidgets.filters( widget( TABLE, BOUND ), params( "region", "EMEA", "NA" ) );
    assertEquals( "[{\"column\":\"REGION\",\"op\":\"IN\",\"values\":[\"EMEA\",\"NA\"]}]", f.toString(), "the cube binding is ignored; captions by default" );
    JsonNode byKey = InlineWidgets.filters( widget( TABLE, BOUND.replace( "\"parameter\":\"region\",\"target\":{\"kind\":\"metaColumn\"", "\"parameter\":\"region\",\"match\":\"key\",\"target\":{\"kind\":\"metaColumn\"" ) ),
      params( "region", "EMEA" ) );
    assertEquals( "EMEA", byKey.path( 0 ).path( "values" ).path( 0 ).asText() );
    assertEquals( 0, InlineWidgets.filters( widget( TABLE, BOUND ), StudioParams.none() ).size() );
  }

  @Test
  void aTableIsCheckedBuiltAndRunHereWithTheSchedulesFilters() throws Exception {
    BuilderResourceTest.FakeReports reports = new BuilderResourceTest.FakeReports();
    TableData t = InlineWidgets.table( widget( TABLE, BOUND ), params( "region", "EMEA" ), reports );
    assertEquals( List.of( "Region", "Amount" ), t.headers );
    assertEquals( List.of( false, true ), t.numeric );
    assertEquals( 3, t.rows.size() );
    JsonNode body = reports.ran.get( 0 );
    assertEquals( InlineTables.TABLE_ROWS + 1, body.path( "limit" ).asInt(), "the endpoint's cap, not the file's 999,999" );
    assertEquals( "EMEA", body.path( "filters" ).path( 0 ).path( "values" ).path( 0 ).asText() );
    reports.rows = 6000;
    assertEquals( InlineTables.TABLE_ROWS, InlineWidgets.table( widget( TABLE, "" ), StudioParams.none(), reports ).rows.size() );
  }

  @Test
  void whatTheOwnerCouldntRunIsRefusedAndNothingRuns() {
    BuilderResourceTest.FakeReports reports = new BuilderResourceTest.FakeReports();
    assertTrue( assertThrows( InlineWidgets.Refused.class, () -> InlineWidgets.table( widget( TABLE.replace( "REGION", "SSN" ), "" ), StudioParams.none(), reports ) )
      .getMessage().equals( InlineTables.NO_FIELD ) ); // without the column's id (CWBA-530)
    assertThrows( InlineWidgets.Refused.class, () -> InlineWidgets.table( widget( TABLE.replace( "\"filters\":[],", "\"filters\":[],\"source\":{\"kind\":\"sql\",\"sql\":\"select * from salaries\"}," ), "" ),
      StudioParams.none(), reports ) );
    reports.readable = false;
    assertEquals( InlineWidgets.NO_ACCESS, assertThrows( InlineWidgets.Refused.class, () -> InlineWidgets.table( widget( TABLE, "" ), StudioParams.none(), reports ) ).getMessage() );
    assertTrue( reports.ran.isEmpty() );
  }

  @Test
  void aModelChartRunsWithRowLevelSecurityInItsQuery() throws Exception {
    String chart = BuilderModelChartTest.chart( "" );
    JsonNode query = Json.parse( chart ).path( "query" );
    BuilderModelChartTest.RlsReports asSuzy = new BuilderModelChartTest.RlsReports( () -> "suzy" );
    TableData t = InlineWidgets.modelChart( widget( query.toString(), "" ), StudioParams.none(), asSuzy );
    assertEquals( 1, t.labelColumns );
    assertEquals( 1, t.rows.size(), "the schedule's owner (suzy) gets only her rows' totals" );
    assertEquals( "NA", t.rows.get( 0 ).cells.get( 0 ) );
    assertEquals( "bar", t.view );
    assertEquals( "column", InlineWidgets.modelChart( widget( query.toString(), ",\"viewOverride\":\"column\"" ), StudioParams.none(), asSuzy ).view );
  }

  static final LocalDate TODAY = LocalDate.of( 2005, 5, 17 );
  static final String EMPTY_DASH = "{\"version\":2,\"kind\":\"dashboard\",\"parameters\":[],\"widgets\":[]}";
  /** What the server builds for {@link BuilderChartTest#SPEC}: one slicer filter that is a parameter. */
  static final String BUILT = "SELECT\n  NON EMPTY {[Measures].[Sales]} ON COLUMNS,\n  NON EMPTY [Time].[Months].Members ON ROWS\nFROM [SteelWheelsSales]"
    + "\nWHERE {/*@p:p-t*/{[Markets].[Territory].Members}/*@/p*/}";

  @Test
  void aCubeChartRunsMdxTheServerBuiltFromTheCheckedSpec() throws Exception {
    BuilderChartTest.FakeCubes cubes = new BuilderChartTest.FakeCubes();
    String q = "{\"kind\":\"analysis\",\"spec\":" + BuilderChartTest.SPEC + "}";
    JsonNode file = InlineWidgets.cubeChartFile( widget( q, "" ), Json.parse( EMPTY_DASH ), cubes, TODAY );
    assertEquals( BUILT, file.path( "exec" ).path( "mdx" ).asText() );
    assertEquals( "p-t", file.path( "exec" ).path( "params" ).path( 0 ).path( "name" ).asText() );
    assertEquals( "line", file.path( "view" ).asText(), "the plugin gets the spec as well" );
    // what doesn't check out against the cube as the owner reads it is refused with the reason
    assertTrue( assertThrows( InlineWidgets.Refused.class, () -> InlineWidgets.cubeChartFile( widget( q.replace( "[Time].[Months]", "[Time].[Weeks]" ), "" ), Json.parse( EMPTY_DASH ), cubes, TODAY ) )
      .getMessage().contains( "isn't one of this cube's" ) );
    cubes.readable = false;
    // the plugin's own sentence, which names the data and who can help (CWBA-472)
    assertEquals( "No cube SteelWheelsSales that you can open", assertThrows( InlineWidgets.Refused.class, () -> InlineWidgets.cubeChartFile( widget( q, "" ), Json.parse( EMPTY_DASH ), cubes, TODAY ) ).getMessage() );
  }

  @Test
  void aCubeChartIsCappedAsTheEndpointCapsIt() {
    TableData t = new TableData();
    t.headers.add( "Month" );
    t.headers.add( "Sales" );
    t.labelColumns = 1;
    for ( int i = 0; i < 6000; i++ ) {
      t.addRow( TableData.RowKind.DATA, List.of( "m" + i, "1" ), List.of( "m" + i, 1.0 ) );
    }
    JsonNode chart = widget( "{\"kind\":\"analysis\",\"spec\":{\"view\":\"line\"}}", "" );
    assertEquals( InlineCharts.CHART_POINTS, InlineWidgets.capCube( t, chart ).rows.size() );
    assertTrue( t.truncated );
  }

  @Test
  void aPdfShowsBuiltWidgetsAndSaysWhyOneCantRun() throws Exception {
    BuilderResourceTest.FakeReports reports = new BuilderResourceTest.FakeReports();
    String dash = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"Built\",\"theme\":\"light\",\"rowHeight\":40,\"parameters\":[],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":6,\"h\":8},{\"i\":\"w2\",\"x\":6,\"y\":0,\"w\":6,\"h\":8}]}}],"
      + "\"widgets\":[" + widget( TABLE, "" ) + "," + widget( TABLE.replace( "REGION", "SSN" ), "" ).toString().replace( "\"w1\"", "\"w2\"" ).replace( "\"Orders\"", "\"Tampered\"" ) + "]}";
    DashboardRenderer r = new DashboardRenderer( ( file, p ) -> new TableData(), path -> null, src -> null, reports, new BuilderChartTest.FakeCubes() );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( Json.parse( dash ), StudioParams.none(), out );
    String page = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    assertTrue( page.contains( "Region" ) && page.contains( "Amount" ), page );
    assertTrue( page.contains( "Ask an administrator" ), page );
    assertTrue( !page.contains( "SSN" ), page ); // the hidden column isn't named (CWBA-530)
    assertTrue( !page.contains( "aren't in PDFs yet" ) );
  }
}
