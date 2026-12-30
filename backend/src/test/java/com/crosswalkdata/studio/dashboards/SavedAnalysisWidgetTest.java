/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.lowagie.text.pdf.PdfReader;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.NoDataAccess;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.mdx.MdxBuilder;
import org.pentaho.studio.mdx.SavedAnalysis;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-427: a widget that shows a saved analysis gets its query when the PDF is made, with its own filters and period. */
class SavedAnalysisWidgetTest {
  private static final LocalDate TODAY = LocalDate.of( 2005, 5, 17 );
  /** The widgets the runs warned about. */
  private static final Set<String> oldRows = new HashSet<>();

  private static BuilderResource.Cubes cubes( JsonNode meta, int[] asked ) {
    return new BuilderResource.Cubes() {
      @Override
      public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
        asked[ 0 ]++;
        if ( meta == null ) {
          throw new PluginQueries.Failure( 403, "no" );
        }
        return meta;
      }

      @Override
      public JsonNode run( String catalog, String mdx ) {
        throw new AssertionError( "building a query runs nothing" );
      }
    };
  }

  private static ObjectNode saved( JsonNode spec ) {
    ObjectNode file = spec.deepCopy();
    file.put( "version", 1 );
    if ( !file.path( "options" ).isObject() ) {
      file.putObject( "options" );
    }
    return file;
  }

  /** The golden file's widgets, each showing its analysis from a file: the same query as the browser's. */
  @Test
  void itsQueryIsTheBrowsers() throws Exception {
    JsonNode golden = InlineCubeGoldenTest.golden();
    int same = 0;
    for ( JsonNode c : golden.path( "cases" ) ) {
      JsonNode meta = InlineCubeGoldenTest.meta( golden, c );
      for ( JsonNode w : c.path( "dashboard" ).path( "widgets" ) ) {
        JsonNode expected = c.path( "expected" ).path( w.path( "id" ).asText() );
        if ( expected.isMissingNode() || !w.path( "query" ).path( "spec" ).isObject() ) {
          continue;
        }
        ObjectNode widget = w.deepCopy();
        JsonNode file = saved( widget.remove( "query" ).path( "spec" ) );
        widget.put( "path", "/a.xview" );
        JsonNode built;
        try {
          built = InlineWidgets.savedAnalysis( widget, file, c.path( "dashboard" ), cubes( meta, new int[ 1 ] ), TODAY );
        } catch ( InlineWidgets.Refused e ) {
          built = null;
        }
        if ( expected.isNull() ) {
          assertNull( built, c.path( "name" ).asText() );
        } else {
          assertNull( InlineCubeGoldenTest.difference( "", expected, built ), c.path( "name" ).asText() );
          same++;
        }
      }
    }
    assertTrue( same > 40, same + " widgets" );
  }

  /** CWBA-449: what a table lacks is said above it and named for the email; a chart doesn't show it anyway. */
  @Test
  void aTileSaysWhatItsTableLacks() throws Exception {
    for ( String view : List.of( "table", "bar" ) ) {
      DashboardRenderer r = new DashboardRenderer( ( f, p ) -> {
        TableData t = new TableData();
        t.headers.addAll( List.of( "Month", "Sales" ) );
        t.numeric.addAll( List.of( false, true ) );
        t.keys.add( null );
        t.keys.add( "[Measures].[Sales]" );
        t.labelColumns = 1;
        t.view = view;
        t.addNotice( SavedAnalysis.TOTALS_MISSING );
        t.addRow( TableData.RowKind.DATA, List.of( "Jan", "5" ), List.of( "Jan", 5.0 ) );
        return t;
      }, path -> file(), src -> null, new BuilderResourceTest.FakeReports(), cubes( ChartFixtures.META, new int[ 1 ] ) );
      r.today = TODAY;
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      r.pdf( Json.parse( "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"D\",\"theme\":\"light\",\"rowHeight\":40,\"parameters\":[],"
        + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":12,\"h\":8}]}}],"
        + "\"widgets\":[{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"Sales by month\",\"path\":\"/a.xview\"}]}" ), StudioParams.none(), out );
      String text = new PdfTextExtractor( new PdfReader( out.toByteArray() ) ).getTextFromPage( 1 ).replaceAll( "\\s+", " " );
      boolean table = "table".equals( view );
      assertEquals( table, text.contains( SavedAnalysis.TOTALS_MISSING ), text );
      assertEquals( table ? Set.of( "Sales by month" ) : Set.of(), r.incomplete );
      assertTrue( r.oldRows.isEmpty(), "saving it again doesn't help" );
    }
  }

  /** A refusal (CWBA-472) and a note about missing totals stand side by side, each at its own tile. */
  @Test
  void aRefusalAndAMissingTotalDontHideEachOther() throws Exception {
    NoDataAccess refused = new NoDataAccess( "Продажи" );
    DashboardRenderer r = new DashboardRenderer( ( f, p ) -> {
      if ( "Closed".equals( f.path( "title" ).asText() ) ) {
        throw refused;
      }
      TableData t = new TableData();
      t.headers.add( "Month" );
      t.numeric.add( false );
      t.labelColumns = 1;
      t.addNotice( SavedAnalysis.TOTALS_MISSING );
      t.addRow( TableData.RowKind.DATA, List.of( "Jan" ), List.of( "Jan" ) );
      return t;
    }, path -> {
      ObjectNode f = file();
      f.put( "title", path.startsWith( "/closed" ) ? "Closed" : "Open" );
      return f;
    }, src -> null, new BuilderResourceTest.FakeReports(), cubes( ChartFixtures.META, new int[ 1 ] ) );
    r.today = TODAY;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( Json.parse( "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"D\",\"theme\":\"light\",\"rowHeight\":40,\"parameters\":[],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":12,\"h\":8},{\"i\":\"w2\",\"x\":0,\"y\":8,\"w\":12,\"h\":8}]}}],"
      + "\"widgets\":[{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"First\",\"path\":\"/closed.xview\"},{\"id\":\"w2\",\"type\":\"analysis\",\"title\":\"Second\",\"path\":\"/open.xview\"}]}" ), StudioParams.none(), out );
    String text = new PdfTextExtractor( new PdfReader( out.toByteArray() ) ).getTextFromPage( 1 ).replaceAll( "\\s+", " " );
    assertTrue( text.contains( refused.getMessage() ), text );
    assertTrue( text.contains( SavedAnalysis.TOTALS_MISSING ), text );
    assertTrue( text.indexOf( refused.getMessage() ) < text.indexOf( "Second" ), text );
    assertEquals( Set.of( "Second" ), r.incomplete );
  }

  /** What the analytics plugin is asked to run for two widgets on the same saved analysis. */
  private static List<JsonNode> run( JsonNode file, JsonNode meta, int[] asked ) throws Exception {
    List<JsonNode> ran = new ArrayList<>();
    DashboardRenderer r = new DashboardRenderer( ( f, p ) -> {
      ran.add( f );
      TableData t = new TableData();
      t.headers.add( "Month" );
      t.numeric.add( false );
      t.keys.add( null );
      t.labelColumns = 1;
      t.view = "table";
      t.addRow( TableData.RowKind.DATA, List.of( "Jan" ), List.of( "Jan" ) );
      return t;
    }, path -> file, src -> null, new BuilderResourceTest.FakeReports(), cubes( meta, asked ) );
    r.today = TODAY;
    String binding = "\"bindings\":[{\"parameter\":\"territory\",\"target\":{\"kind\":\"olapLevel\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"Territory\"}}],";
    String dash = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"D\",\"theme\":\"light\",\"rowHeight\":40,"
      + "\"parameters\":[{\"name\":\"territory\",\"label\":\"Territory\",\"type\":\"members\",\"defaults\":[{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"}]}],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":6,\"h\":8},{\"i\":\"w2\",\"x\":6,\"y\":0,\"w\":6,\"h\":8}]}}],"
      + "\"exec\":{\"widgets\":{\"w1\":{\"mdx\":\"SELECT OLD SNAPSHOT\",\"params\":[]}}},"
      + "\"widgets\":[{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"A\"," + binding + "\"path\":\"/a.xview\"},{\"id\":\"w2\",\"type\":\"analysis\",\"title\":\"B\",\"path\":\"/a.xview\"}]}";
    r.pdf( Json.parse( dash ), StudioParams.none(), new ByteArrayOutputStream() );
    oldRows.addAll( r.oldRows );
    assertEquals( 2, ran.size() );
    return ran;
  }

  private static ObjectNode file() {
    ObjectNode file = saved( ChartFixtures.spec() );
    file.putObject( "exec" ).put( "mdx", "SELECT OLD FILE" );
    return file;
  }

  @Test
  void thePdfRunsTheBuiltQueryWithTheWidgetsFilters() throws Exception {
    int[] asked = new int[ 1 ];
    List<JsonNode> ran = run( file(), ChartFixtures.META, asked );
    String bound = ran.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    String plain = ran.get( 1 ).path( "exec" ).path( "mdx" ).asText();
    assertTrue( bound.contains( "/*@p:territory*/{[Markets].[EMEA]}" ), bound );
    assertTrue( plain.contains( "[Time].[Months].Members" ) && !plain.contains( "[Markets]" ), plain );
    assertFalse( ( bound + plain ).contains( "OLD" ) );
    assertEquals( 1, asked[ 0 ], "the cube is described once per PDF" );
  }

  @Test
  void whatCantBeBuiltRunsAsSaved() throws Exception {
    ObjectNode newer = file().put( "version", 2 );
    ObjectNode unsafe = file();
    unsafe.withArray( "measures" ).addObject().put( "id", "x" ).put( "kind", "calc" ).put( "caption", "x" ).put( "expression", "1; 2" );
    for ( ObjectNode f : List.of( newer, unsafe ) ) {
      List<JsonNode> ran = run( f, ChartFixtures.META, new int[ 1 ] );
      assertEquals( "SELECT OLD SNAPSHOT", ran.get( 0 ).path( "exec" ).path( "mdx" ).asText() );
      assertEquals( "SELECT OLD FILE", ran.get( 1 ).path( "exec" ).path( "mdx" ).asText() );
    }
    assertEquals( "SELECT OLD SNAPSHOT", run( file(), null, new int[ 1 ] ).get( 0 ).path( "exec" ).path( "mdx" ).asText(), "no cube description" );
  }

  // ------------------------------------------------------------------ what the reader is told (CWBA-446)

  private static final JsonNode PLAIN = Json.parse( "{\"type\":\"analysis\"}" );
  private static final JsonNode BOUND = Json.parse( "{\"type\":\"analysis\",\"bindings\":[{\"parameter\":\"t\"}]}" );
  private static final JsonNode NONE = Json.MAPPER.missingNode();

  private static ObjectNode ranked() {
    ObjectNode f = file();
    f.withArray( "filters" ).addObject().put( "id", "t" ).put( "kind", "topN" ).put( "level", "[Markets].[Territory]" ).put( "hierarchy", "[Markets]" );
    return f;
  }

  /** The copy a dashboard saved with this analysis. */
  private static ObjectNode copy( ObjectNode file, int build, String... levels ) {
    ObjectNode snap = Json.MAPPER.createObjectNode().put( "mdx", "SELECT" ).put( "build", build ).put( "from", file.path( "exec" ).path( "mdx" ).asText().hashCode() );
    for ( String l : levels ) {
      snap.withArray( "params" ).addObject().put( "level", l ).put( "hierarchy", l.substring( 0, l.indexOf( '.' ) ) ).put( "allowAll", true );
    }
    return snap;
  }

  @Test
  void aStoredQueryIsOnlyReportedWhenItsRowsCanDiffer() {
    assertNull( InlineWidgets.oldRows( PLAIN, file(), NONE ) );
    assertEquals( SavedAnalysis.MAY_DIFFER, InlineWidgets.oldRows( PLAIN, ranked(), NONE ) );
    assertEquals( InlineWidgets.OLD_COPY, InlineWidgets.oldRows( BOUND, file(), NONE ), "it runs without the dashboard's filter" );

    assertNull( InlineWidgets.oldRows( BOUND, file(), copy( file(), 0, "[Markets].[Territory]" ) ) );
    assertNull( InlineWidgets.oldRows( BOUND, ranked(), copy( ranked(), MdxBuilder.BUILD, "[Markets].[Territory]" ) ) );
    assertEquals( InlineWidgets.OLD_COPY, InlineWidgets.oldRows( BOUND, ranked(), copy( ranked(), 0 ) ) );

    ObjectNode changed = file();
    ( (ObjectNode) changed.path( "exec" ) ).put( "mdx", "SELECT SOMETHING ELSE" );
    assertEquals( InlineWidgets.OLD_COPY, InlineWidgets.oldRows( BOUND, changed, copy( file(), MdxBuilder.BUILD ) ), "the analysis was saved after the dashboard" );
    ObjectNode before = copy( file(), MdxBuilder.BUILD );
    before.remove( "from" );
    assertEquals( InlineWidgets.OLD_COPY, InlineWidgets.oldRows( BOUND, file(), before ), "it doesn't say what it was made from" );
  }

  /** The browser writes {@code from}: exec.test.ts has the same text and number. */
  @Test
  void theBrowserHashesATextTheSame() {
    assertEquals( 932021445, "SELECT {[Märkte].[日本 😀]} ON COLUMNS".hashCode() );
  }

  @Test
  void aDashboardFilterReplacesTheAnalysissOwn() {
    ObjectNode f = file();
    f.withArray( "filters" ).addObject().put( "id", "t" ).put( "kind", "members" ).put( "level", "[Markets].[Territory]" ).put( "hierarchy", "[Markets]" );
    assertNull( InlineWidgets.oldRows( BOUND, f, copy( f, 0, "[Markets].[Territory]" ) ) );
    assertEquals( InlineWidgets.OLD_COPY, InlineWidgets.oldRows( BOUND, f, copy( f, 0, "[Markets].[Country]" ) ), "two levels of one field" );
  }

  @Test
  void theRunNamesTheWidgets() throws Exception {
    oldRows.clear();
    run( file(), ChartFixtures.META, new int[ 1 ] );
    assertTrue( oldRows.isEmpty(), oldRows.toString() );
    run( file().put( "version", 2 ), ChartFixtures.META, new int[ 1 ] );
    assertEquals( Set.of( "A" ), oldRows, "B shows the file's own query, where nothing can differ" );
  }
}
