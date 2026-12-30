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
 * CWBA-820: the interactive embedded view. The page sends widget ids, parameter values and drill captions; the server
 * reads everything else from the token's saved dashboard and checks every value as the token's user.
 */
class EmbedInteractiveTest {
  static final String DASH = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"Sales\",\"rowHeight\":40,"
    + "\"parameters\":["
    + "{\"name\":\"territory\",\"label\":\"Territory\",\"type\":\"members\",\"defaults\":[]},"
    + "{\"name\":\"note\",\"label\":\"Note\",\"type\":\"text\",\"defaults\":[{\"u\":\"saved\",\"c\":\"saved\"}]},"
    + "{\"name\":\"day\",\"label\":\"Day\",\"type\":\"date\",\"defaults\":[]}],"
    + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":6,\"h\":8},"
    + "{\"i\":\"t1\",\"x\":6,\"y\":0,\"w\":6,\"h\":2},{\"i\":\"i1\",\"x\":6,\"y\":2,\"w\":6,\"h\":2},{\"i\":\"r1\",\"x\":0,\"y\":8,\"w\":6,\"h\":4}]}}],"
    + "\"exec\":{\"widgets\":{}},"
    + "\"widgets\":["
    + "{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"By territory\",\"showTitle\":true,"
    + "\"comments\":[{\"text\":\"private note\"}],\"annotations\":[{\"text\":\"secret annotation\"}],"
    + "\"bindings\":[{\"parameter\":\"territory\",\"target\":{\"kind\":\"olapLevel\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"Territory\"}}],"
    + "\"query\":{\"kind\":\"analysis\",\"spec\":{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"rows\":[{\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"Territory\"}],\"columns\":[],"
    + "\"measures\":[{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}],\"filters\":[],\"view\":\"table\"}}},"
    + "{\"id\":\"t1\",\"type\":\"text\",\"title\":\"About\",\"text\":\"Figures in USD\"},"
    + "{\"id\":\"i1\",\"type\":\"image\",\"title\":\"Logo\",\"path\":\"/home/alice/logo.png\"},"
    + "{\"id\":\"r1\",\"type\":\"report\",\"title\":\"Orders\",\"path\":\"/home/alice/orders.sreport\"}]}";

  static final String[][] TERRITORIES = { { "[Markets].[APAC]", "APAC" }, { "[Markets].[EMEA]", "EMEA" }, { "[Markets].[NA]", "NA" } };

  /** The cube as alice sees it: three territories; the queries it was asked. */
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
      Matcher caption = Pattern.compile( "Caption = \"((?:[^\"]|\"\")*)\"" ).matcher( mdx );
      for ( String[] t : TERRITORIES ) {
        boolean keep = unique.find( 0 ) ? unique.group( 1 ).replace( "\"\"", "\"" ).equals( t[ 0 ] )
          : !caption.find( 0 ) || caption.group( 1 ).replace( "\"\"", "\"" ).equals( t[ 1 ] );
        if ( keep && mdx.contains( "[Markets].[Territory]" ) ) {
          rows.addArray().addObject().put( "u", t[ 0 ] ).put( "c", t[ 1 ] );
        }
      }
      return out;
    }
  }

  /** The renderer's per-widget data, recorded: what the server would run. */
  static final class Rendered {
    final List<StudioParams> params = new ArrayList<>();
    final List<JsonNode> drills = new ArrayList<>();
  }

  final EmbedResourceTest t = new EmbedResourceTest();
  final Cubes cubes = new Cubes();
  final Rendered rendered = new Rendered();
  String view;

  @BeforeEach
  void setUp() throws Exception {
    t.setUp();
    JsonNode dash = Json.parse( DASH );
    t.p.liveView = live( dash );
    view = t.view();
  }

  EmbedLive live( JsonNode dash ) {
    DashboardRenderer renderer = new DashboardRenderer( ( file, params ) -> new TableData(), path -> null ) {
      @Override
      TableData data( JsonNode d, String widgetId, StudioParams given, JsonNode drill ) {
        rendered.params.add( given );
        rendered.drills.add( drill );
        TableData out = new TableData();
        out.headers.add( "Territory" );
        out.headers.add( "Sales" );
        out.labelColumns = 1;
        out.addRow( TableData.RowKind.DATA, List.of( "EMEA", "10" ), List.of( "EMEA", 10.0 ) );
        return out;
      }
    };
    return new EmbedLive( dash, cubes, new BuilderResourceTest.FakeReports(), path -> {
      throw new SecurityException( "no documents in this test" );
    }, () -> renderer );
  }

  EmbedResource.Reply layout() {
    return t.r.layoutReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin" );
  }

  EmbedResource.Reply values( String body ) {
    return t.r.valuesReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", body );
  }

  EmbedResource.Reply widget( String body ) {
    return t.r.widgetReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", body );
  }

  /** An error answer is a fixed text and a correlation id, nothing else: never the value or the reason. */
  static void fixedError( EmbedResource.Reply r, int status, String text ) {
    assertEquals( status, r.status, r.text() );
    JsonNode j = Json.parse( r.text() );
    assertEquals( 2, j.size(), r.text() );
    assertEquals( text, j.path( "error" ).asText() );
    assertTrue( j.path( "id" ).asText().matches( "[0-9a-f]{12}" ), r.text() );
  }

  // ---- layout

  @Test
  void theLayoutHasWidgetsTitlesAndParametersButNoQueryPathOrComment() {
    EmbedResource.Reply r = layout();
    assertEquals( 200, r.status, r.text() );
    String text = r.text();
    for ( String hidden : new String[] { "query", "SteelWheels", "Measures", "/home/alice", "bindings", "private note", "secret annotation",
      "Markets", "logo" } ) {
      assertFalse( text.contains( hidden ), hidden + " in " + text );
    }
    JsonNode j = Json.parse( text );
    JsonNode ws = j.path( "pages" ).path( 0 ).path( "widgets" );
    List<String> ids = new ArrayList<>();
    ws.forEach( w -> ids.add( w.path( "id" ).asText() ) );
    assertEquals( List.of( "w1", "t1", "r1" ), ids, "images and other widgets aren't shown" );
    assertEquals( "Figures in USD", ws.path( 1 ).path( "text" ).asText() );
    assertTrue( ws.path( 0 ).path( "drill" ).asBoolean() );
    JsonNode params = j.path( "parameters" );
    assertFalse( params.path( 0 ).path( "fixed" ).asBoolean(), "a list bound to a cube level can change" );
    assertTrue( params.path( 1 ).path( "fixed" ).asBoolean(), "free text is kept at its saved value" );
    assertEquals( "v1", j.path( "version" ).asText() );
    assertEquals( List.of( "alice" ), t.p.liveAs, "worked out as the token's user" );
  }

  @Test
  void embeddingIsOffByDefaultAndEveryCallNeedsAValidToken() {
    t.p.minutes = 0;
    EmbedResourceTest.refused( layout() );
    EmbedResourceTest.refused( values( "{\"param\":\"territory\"}" ) );
    EmbedResourceTest.refused( widget( "{\"widget\":\"w1\"}" ) );
    t.p.minutes = 10;
    EmbedResourceTest.refused( t.r.widgetReply( view, EmbedResourceTest.OTHER, EmbedResourceTest.SERVER, "same-origin", "{\"widget\":\"w1\"}" ) );
    EmbedResourceTest.refused( t.r.widgetReply( "x" + view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", "{\"widget\":\"w1\"}" ) );
    assertTrue( t.p.liveAs.isEmpty(), "nothing was read" );
  }

  // ---- values

  @Test
  void aListOffersTheValuesTheUserSeesAndSearchesThem() {
    EmbedResource.Reply all = values( "{\"param\":\"territory\"}" );
    assertEquals( 200, all.status, all.text() );
    assertEquals( 3, Json.parse( all.text() ).path( "values" ).size() );
    EmbedResource.Reply some = values( "{\"param\":\"territory\",\"search\":\"em\"}" );
    assertEquals( "[{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"}]", Json.parse( some.text() ).path( "values" ).toString() );
    assertEquals( 1, cubes.ran.size(), "the list is kept and searched in memory" );
    assertTrue( cubes.ran.get( 0 ).contains( "HEAD([Markets].[Territory].Members, 500)" ), cubes.ran.get( 0 ) );

    fixedError( values( "{\"param\":\"note\"}" ), 400, EmbedResource.BAD_REQUEST );
    fixedError( values( "{\"param\":\"nope\"}" ), 400, EmbedResource.BAD_REQUEST );
    fixedError( values( "{\"param\":\"territory\",\"mdx\":\"SELECT\"}" ), 400, EmbedResource.BAD_REQUEST );
    fixedError( values( "not json" ), 400, EmbedResource.BAD_REQUEST );
  }

  @Test
  void aNewSaveOfTheDashboardIsNeverAnsweredFromBefore() {
    values( "{\"param\":\"territory\"}" );
    widget( "{\"widget\":\"w1\"}" );
    widget( "{\"widget\":\"w1\"}" );
    assertEquals( 1, rendered.params.size(), "the same request at the same version is kept" );
    assertEquals( 1, cubes.ran.size() );
    t.p.version = "v2";
    widget( "{\"widget\":\"w1\"}" );
    values( "{\"param\":\"territory\"}" );
    assertEquals( 2, rendered.params.size(), "a new save is worked out again" );
    assertEquals( 2, cubes.ran.size() );
  }

  // ---- parameters

  @Test
  void aWidgetTakesOnlyValuesTheParameterOffers() {
    EmbedResource.Reply ok = widget( "{\"widget\":\"w1\",\"params\":{\"territory\":[{\"u\":\"[Markets].[EMEA]\",\"c\":\"anything\"}],\"day\":[{\"u\":\"2026-03-01\"}]}}" );
    assertEquals( 200, ok.status, ok.text() );
    StudioParams got = rendered.params.get( 0 );
    assertEquals( "EMEA", got.get( "territory" ).get( 0 ).c, "the cube's caption, not the page's" );
    assertEquals( "2026-03-01", got.get( "day" ).get( 0 ).u );
    assertFalse( got.has( "note" ), "a parameter not asked for keeps its saved value in the renderer" );

    StringBuilder many = new StringBuilder( "[" );
    for ( int i = 0; i < 51; i++ ) {
      many.append( i == 0 ? "" : "," ).append( "{\"u\":\"[Markets].[EMEA]\"}" );
    }
    many.append( "]" );
    for ( String bad : new String[] {
      "{\"widget\":\"w1\",\"params\":{\"territory\":[{\"u\":\"[Markets].[Secret]\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"territory\":[{\"u\":\"[Markets].[EMEA]} ON 0 FROM [HR] --\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"region\":[{\"u\":\"[Markets].[EMEA]\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"territory\":" + many + "}}",
      "{\"widget\":\"w1\",\"params\":{\"note\":[{\"u\":\"changed\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-13-01\"}]}}",
      "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"3026-01-01\"}]}}",
      "{\"widget\":\"w1\",\"params\":[]}",
      "{\"widget\":\"w1\",\"query\":{}}",
      "{\"widget\":\"i1\"}",
      "{\"widget\":\"t1\"}",
      "{\"widget\":\"nope\"}" } ) {
      EmbedResource.Reply r = widget( bad );
      fixedError( r, 400, EmbedResource.BAD_REQUEST );
      assertFalse( r.text().contains( "Secret" ) || r.text().contains( "HR" ), r.text() );
    }
    assertEquals( 1, rendered.params.size(), "nothing refused reached the renderer" );
  }

  @Test
  void freeTextKeepsItsSavedValue() {
    EmbedResource.Reply r = widget( "{\"widget\":\"w1\",\"params\":{\"note\":[{\"u\":\"saved\",\"c\":\"saved\"}]}}" );
    assertEquals( 200, r.status, r.text() );
  }

  // ---- drill

  @Test
  void aReaderDrillsDownToTheNextLevelOfAMemberTheyCanSee() {
    EmbedResource.Reply r = widget( "{\"widget\":\"w1\",\"drill\":[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"EMEA\"}}]}" );
    assertEquals( 200, r.status, r.text() );
    JsonNode step = rendered.drills.get( 0 ).path( 0 );
    assertEquals( "[Markets].[EMEA]", step.path( "member" ).path( "u" ).asText(), "the member the cube found for the user" );
    assertEquals( "[Markets].[Country]", step.path( "to" ).path( "level" ).asText(), "the cube's next level" );
    assertTrue( cubes.ran.get( cubes.ran.size() - 1 ).contains( "Caption = \"EMEA\"" ) );
    JsonNode levels = Json.parse( r.text() ).path( "levels" );
    assertEquals( "[Markets].[Country]", levels.path( 0 ).path( "level" ).asText(), "the levels after the drill" );

    String[] bad = {
      "[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"Atlantis\"}}]",
      "[{\"from\":{\"level\":\"[Time].[Years]\"},\"member\":{\"c\":\"2005\"}}]",
      "[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"EMEA\"},\"to\":{\"level\":\"[Markets].[State Province]\"}}]",
      "[{\"from\":{\"level\":\"[HR].[Employee]\"},\"member\":{\"c\":\"x\"}}]",
      "[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"\"}}]",
      "[1,2,3,4,5]",
      "{}" };
    for ( String d : bad ) {
      fixedError( widget( "{\"widget\":\"w1\",\"drill\":" + d + "}" ), 400, EmbedResource.BAD_REQUEST );
    }
    fixedError( widget( "{\"widget\":\"r1\",\"drill\":[{\"from\":{\"level\":\"[Markets].[Territory]\"},\"member\":{\"c\":\"EMEA\"}}]}" ), 400,
      EmbedResource.BAD_REQUEST );
    assertEquals( 1, rendered.drills.size(), "nothing refused reached the renderer" );
  }

  // ---- limits

  @Test
  void tooManyCallsGetA429WithRetryAfter() {
    t.state.setLiveLimits( new EmbedState.LiveLimits( 2, 1, 4, 40, 600, 60_000, 1L << 20 ) );
    assertEquals( 200, widget( "{\"widget\":\"w1\"}" ).status );
    assertEquals( 200, widget( "{\"widget\":\"r1\"}" ).status );
    EmbedResource.Reply third = widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-01\"}]}}" );
    fixedError( third, 429, EmbedResource.TOO_MANY );
    assertEquals( "60", third.headers.get( "Retry-After" ) );
    assertEquals( 200, values( "{\"param\":\"territory\"}" ).status, "values have their own limit" );
    fixedError( values( "{\"param\":\"territory\"}" ), 429, EmbedResource.TOO_MANY );

    t.now.addAndGet( 61_000 );
    assertEquals( 200, widget( "{\"widget\":\"w1\"}" ).status, "a minute later" );
  }

  @Test
  void anEmbeddingTriesOnlySoManyParameterCombinations() {
    t.state.setLiveLimits( new EmbedState.LiveLimits( 600, 600, 4, 2, 600, 60_000, 1L << 20 ) );
    assertEquals( 200, widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-01\"}]}}" ).status );
    assertEquals( 200, widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-02\"}]}}" ).status );
    fixedError( widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-03\"}]}}" ), 429, EmbedResource.TOO_MANY );
    assertEquals( 200, widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-01\"}]}}" ).status, "one already asked" );
    t.now.addAndGet( 300_000 );
    view = Json.parse( t.r.refreshReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin" ).text() ).path( "token" ).asText();
    t.now.addAndGet( 301_000 );
    assertEquals( 200, widget( "{\"widget\":\"w1\",\"params\":{\"day\":[{\"u\":\"2026-03-03\"}]}}" ).status, "ten minutes later" );
  }

  @Test
  void aGrantsOwnLimitAlsoGivesA429() {
    List<String> asked = new ArrayList<>();
    EmbedResource withGrant = new EmbedResource( t.p, t.state, t.keys, t.now::get ) {
      @Override
      String grantLimit( EmbedTokens.Claims c, String kind ) {
        asked.add( kind );
        return "widget".equals( kind ) ? "per minute" : null;
      }
    };
    EmbedResource.Reply r = withGrant.widgetReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", "{\"widget\":\"w1\"}" );
    fixedError( r, 429, EmbedResource.TOO_MANY );
    assertEquals( "60", r.headers.get( "Retry-After" ) );
    assertEquals( 200, withGrant.valuesReply( view, EmbedResourceTest.HOST, EmbedResourceTest.SERVER, "same-origin", "{\"param\":\"territory\"}" ).status );
    assertEquals( List.of( "widget", "values" ), asked, "every interactive call is counted against the grant" );
    assertTrue( rendered.params.isEmpty() );
  }

  @Test
  void aDashboardTheUserCanNoLongerReadEndsTheEmbedding() {
    t.p.readers.remove( "alice" );
    EmbedResourceTest.refused( widget( "{\"widget\":\"w1\"}" ) );
    assertTrue( t.p.liveAs.isEmpty(), "nothing was read" );
  }
}
