package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-427: a widget that shows a saved analysis gets its query when the PDF is made, with its own filters and period. */
class SavedAnalysisWidgetTest {
  private static final LocalDate TODAY = LocalDate.of( 2005, 5, 17 );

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
}
