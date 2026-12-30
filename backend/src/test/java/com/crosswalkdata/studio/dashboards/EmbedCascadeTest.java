/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-837: in the interactive embedded view a filter that depends on another is narrowed by the other's values on the
 * server, as the browser narrows it (cascade.ts), each parent value checked as the user first; and a chart widget's
 * answer carries its chart, drawn on the server from the rows.
 */
class EmbedCascadeTest {
  static final String DASH = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"Sales\",\"rowHeight\":40,"
    + "\"parameters\":["
    + "{\"name\":\"territory\",\"label\":\"Territory\",\"type\":\"members\",\"defaults\":[]},"
    + "{\"name\":\"country\",\"label\":\"Country\",\"type\":\"members\",\"defaults\":[],\"dependsOn\":[\"territory\",\"size\",\"nope\"]},"
    + "{\"name\":\"region\",\"label\":\"Region\",\"type\":\"members\",\"defaults\":[]},"
    + "{\"name\":\"product\",\"label\":\"Product\",\"type\":\"members\",\"defaults\":[],\"dependsOn\":[\"region\"]},"
    + "{\"name\":\"size\",\"label\":\"Size\",\"type\":\"members\",\"defaults\":[]},"
    + "{\"name\":\"growth\",\"label\":\"Growth\",\"type\":\"scenario\",\"defaults\":[{\"u\":\"n:0\",\"c\":\"0\"}]}],"
    + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":6,\"h\":8}]}}],"
    + "\"exec\":{\"widgets\":{}},"
    + "\"widgets\":["
    + "{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"By country\"},"
    + prompt( "pt", "territory", "{\"type\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}", "" ) + ","
    + prompt( "pc", "country", "{\"type\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"level\":\"[Markets].[Country]\",\"hierarchy\":\"[Markets]\"}", "" ) + ","
    + prompt( "pr", "region", "{\"type\":\"meta\",\"domain\":\"sales.xmi\",\"model\":\"M\",\"column\":\"REGION\",\"category\":\"c1\"}", "" ) + ","
    + prompt( "pp", "product", "{\"type\":\"meta\",\"domain\":\"sales.xmi\",\"model\":\"M\",\"column\":\"AMOUNT\",\"category\":\"c1\"}", "" ) + ","
    + prompt( "ps", "size", "{\"type\":\"static\",\"values\":[\"Small\",\"Large\"]}", "" ) + ","
    + prompt( "pg", "growth", "{\"type\":\"static\",\"values\":[]}", ",\"range\":{\"min\":-10,\"max\":10}" ) + "]}";

  static String prompt( String id, String param, String source, String extra ) {
    return "{\"id\":\"" + id + "\",\"type\":\"prompt\",\"title\":\"\",\"prompt\":{\"parameter\":\"" + param + "\",\"control\":\"list\",\"multi\":true,"
      + "\"source\":" + source + extra + "}}";
  }

  /** Territories and the countries under them, as alice sees them; the queries asked. */
  static final class Cubes implements BuilderResource.Cubes {
    final List<String> ran = new ArrayList<>();

    @Override
    public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
      if ( !"SteelWheelsSales".equals( cube ) ) {
        throw new PluginQueries.Failure( 403, "no" );
      }
      return ChartFixtures.META;
    }

    @Override
    public JsonNode run( String catalog, String mdx ) {
      ran.add( mdx );
      ObjectNode out = Json.MAPPER.createObjectNode();
      ArrayNode rows = out.putArray( "rows" );
      Matcher unique = Pattern.compile( "UniqueName = \"((?:[^\"]|\"\")*)\"" ).matcher( mdx );
      String only = unique.find() ? unique.group( 1 ) : null;
      String[][] members = mdx.contains( "[Markets].[Country]" )
        ? new String[][] { { "[Markets].[EMEA].[France]", "France", "EMEA" }, { "[Markets].[EMEA].[Germany]", "Germany", "EMEA" }, { "[Markets].[NA].[USA]", "USA", "NA" } }
        : new String[][] { { "[Markets].[APAC]", "APAC", "" }, { "[Markets].[EMEA]", "EMEA", "" }, { "[Markets].[NA]", "NA", "" } };
      for ( String[] m : members ) {
        boolean under = !mdx.contains( "Exists(" ) || mdx.contains( "[Markets].[" + m[ 2 ] + "]}" );
        if ( ( only == null || only.equals( m[ 0 ] ) ) && under ) {
          rows.addArray().addObject().put( "u", m[ 0 ] ).put( "c", m[ 1 ] );
        }
      }
      return out;
    }
  }

  final EmbedResourceTest t = new EmbedResourceTest();
  final Cubes cubes = new Cubes();
  final BuilderResourceTest.FakeReports reports = new BuilderResourceTest.FakeReports();
  String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><rect width=\"10\" height=\"10\"/></svg>";
  String view;

  @BeforeEach
  void setUp() throws Exception {
    t.setUp();
    JsonNode dash = Json.parse( DASH );
    DashboardRenderer renderer = new DashboardRenderer( ( file, params ) -> new TableData(), path -> null ) {
      @Override
      TableData data( JsonNode d, String widgetId, StudioParams given, JsonNode drill ) {
        TableData out = new TableData();
        out.headers.add( "Country" );
        out.headers.add( "Sales" );
        out.labelColumns = 1;
        out.view = "column";
        out.addRow( TableData.RowKind.DATA, List.of( "France", "10" ), List.of( "France", 10.0 ) );
        out.chartSvg = svg;
        return out;
      }
    };
    t.p.liveView = new EmbedLive( dash, cubes, reports, path -> {
      throw new SecurityException( "no documents" );
    }, () -> renderer );
    view = t.view();
  }

  EmbedResource.Reply values( String body ) {
    return t.r.valuesReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", body );
  }

  static List<String> captions( EmbedResource.Reply r ) {
    assertEquals( 200, r.status, r.text() );
    List<String> out = new ArrayList<>();
    Json.parse( r.text() ).path( "values" ).forEach( v -> out.add( v.path( "c" ).asText() ) );
    return out;
  }

  @Test
  void theLayoutNamesTheParentsButNotWhereValuesComeFrom() {
    EmbedResource.Reply r = t.r.layoutReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin" );
    assertEquals( 200, r.status, r.text() );
    for ( String hidden : new String[] { "Markets", "SteelWheels", "sales.xmi", "REGION", "source", "prompt" } ) {
      assertFalse( r.text().contains( hidden ), hidden + " in " + r.text() );
    }
    JsonNode country = Json.parse( r.text() ).path( "parameters" ).path( 1 );
    assertEquals( "[\"territory\",\"size\"]", country.path( "dependsOn" ).toString(), "declared parameters only" );
    assertEquals( -10, Json.parse( r.text() ).path( "parameters" ).path( 5 ).path( "range" ).path( "min" ).asInt() );
  }

  @Test
  void aChildListIsNarrowedByItsParentOnTheCube() {
    assertEquals( List.of( "France", "Germany", "USA" ), captions( values( "{\"param\":\"country\"}" ) ) );
    List<String> narrowed = captions( values( "{\"param\":\"country\",\"parents\":{\"territory\":[{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"}]}}" ) );
    assertEquals( List.of( "France", "Germany" ), narrowed );
    String mdx = cubes.ran.get( cubes.ran.size() - 1 );
    assertEquals( "SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY Head(NonEmpty(Exists({[Markets].[Country].Members}, {[Markets].[EMEA]}), "
      + "{[Measures].DefaultMember}), 500) ON ROWS FROM [SteelWheelsSales]", mdx );
    assertTrue( cubes.ran.stream().anyMatch( q -> q.contains( "UniqueName = \"[Markets].[EMEA]\"" ) ), "the parent's value was checked first" );
    // an empty parent ("All") and a parent that can't narrow (a fixed list) leave the list whole
    assertEquals( 3, captions( values( "{\"param\":\"country\",\"parents\":{\"territory\":[],\"size\":[{\"u\":\"Small\",\"c\":\"Small\"}]}}" ) ).size() );
  }

  @Test
  void aParentValueOrParentTheChildDoesntHaveIsRefused() {
    int before = cubes.ran.size();
    for ( String bad : new String[] {
      "{\"param\":\"country\",\"parents\":{\"territory\":[{\"u\":\"[Markets].[Secret]\"}]}}",
      "{\"param\":\"country\",\"parents\":{\"territory\":[{\"u\":\"[Markets].[EMEA]}, [HR].[x]\"}]}}",
      "{\"param\":\"country\",\"parents\":{\"region\":[{\"u\":\"R1\",\"c\":\"R1\"}]}}",
      "{\"param\":\"country\",\"parents\":{\"nope\":[]}}",
      "{\"param\":\"country\",\"parents\":[]}",
      "{\"param\":\"country\",\"parents\":{\"size\":[{\"u\":\"Medium\"}]}}" } ) {
      EmbedInteractiveTest.fixedError( values( bad ), 400, EmbedResource.BAD_REQUEST );
    }
    assertTrue( cubes.ran.subList( before, cubes.ran.size() ).stream().noneMatch( q -> q.contains( "Exists(" ) ), "no narrowed list was asked" );
  }

  @Test
  void aChildListIsNarrowedByItsParentOnTheModel() {
    captions( values( "{\"param\":\"product\",\"parents\":{\"region\":[{\"u\":\"R1\",\"c\":\"R1\"}]}}" ) );
    JsonNode body = reports.ran.get( reports.ran.size() - 1 );
    assertEquals( "AMOUNT", body.path( "columns" ).path( 0 ).path( "column" ).asText() );
    assertEquals( "[{\"column\":\"REGION\",\"op\":\"IN\",\"values\":[\"R1\"]}]", body.path( "filters" ).toString() );
    assertTrue( body.path( "distinct" ).asBoolean() );
    assertTrue( reports.ran.stream().anyMatch( b -> b.path( "filters" ).toString().contains( "\"REGION\",\"op\":\"IN\",\"values\":[\"R1\"]" )
      && "REGION".equals( b.path( "columns" ).path( 0 ).path( "column" ).asText() ) ), "the parent's value was checked first" );
  }

  @Test
  void aFixedListAndANumberRangeAreChecked() {
    assertEquals( List.of( "Small", "Large" ), captions( values( "{\"param\":\"size\"}" ) ) );
    String ok = "{\"widget\":\"w1\",\"params\":{\"size\":[{\"u\":\"Large\",\"c\":\"Large\"}],\"growth\":[{\"u\":\"n:5\",\"c\":\"5\"}]}}";
    assertEquals( 200, t.r.widgetReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", ok ).status );
    for ( String bad : new String[] {
      "{\"widget\":\"w1\",\"params\":{\"size\":[{\"u\":\"Medium\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"growth\":[{\"u\":\"n:50\"}]}}" } ) {
      EmbedInteractiveTest.fixedError( t.r.widgetReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", bad ), 400,
        EmbedResource.BAD_REQUEST );
    }
  }

  @Test
  void aChartWidgetsAnswerCarriesItsChartAsAnImageOnly() {
    EmbedResource.Reply r = t.r.widgetReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", "{\"widget\":\"w1\"}" );
    assertEquals( 200, r.status, r.text() );
    JsonNode j = Json.parse( r.text() );
    assertEquals( svg, j.path( "chart" ).asText() );
    assertEquals( "column", j.path( "table" ).path( "view" ).asText() );
    assertFalse( j.path( "table" ).has( "chartSvg" ) || j.path( "table" ).has( "chartPng" ) );

    TableData t2 = new TableData();
    t2.chartSvg = "<?xml version=\"1.0\"?>\n" + svg;
    assertEquals( svg, EmbedLive.answer( t2, Json.MAPPER.createArrayNode() ).path( "chart" ).asText(), "an XML prolog is dropped" );
    for ( String bad : new String[] { "<svg><script>alert(1)</script></svg>", "<svg><foreignObject><p/></foreignObject></svg>", "<html/>" } ) {
      TableData t3 = new TableData();
      t3.chartSvg = bad;
      assertFalse( EmbedLive.answer( t3, Json.MAPPER.createArrayNode() ).has( "chart" ), bad );
    }
  }
}
