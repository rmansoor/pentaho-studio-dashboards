/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a comment is pinned, and the check as the viewer (CWBA-162). */
class CommentAnchorTest {
  static final JsonNode DASH = Json.parse( "{\"widgets\":["
    + "{\"id\":\"cube\",\"query\":{\"kind\":\"analysis\",\"spec\":{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"Sales\"}}},"
    + "{\"id\":\"model\",\"query\":{\"kind\":\"chart\",\"spec\":{\"kind\":\"modelChart\",\"source\":{\"domain\":\"sales.xmi\",\"model\":\"BV\"}}}},"
    + "{\"id\":\"saved\",\"path\":\"/public/a.xanalyzer\"},"
    + "{\"id\":\"text\",\"type\":\"text\"}]}" );

  /** A cube where the viewer's role hides the West member. */
  static final class Cubes implements BuilderResource.Cubes {
    final List<String> mdx = new ArrayList<>();

    @Override
    public JsonNode describe( String catalog, String cube ) {
      return Json.parse( "{}" );
    }

    @Override
    public JsonNode run( String catalog, String q ) throws PluginQueries.Failure {
      mdx.add( catalog + ": " + q );
      if ( q.contains( "[West]" ) ) {
        throw new PluginQueries.Failure( 400, "MDX object '[Region].[West]' not found in cube 'Sales'" );
      }
      return Json.parse( "{\"columns\":[\"x\"],\"rows\":[[\"y\"]],\"cells\":[[1]]}" );
    }
  }

  /** A model where the viewer can't see the SALARY column, and only rows of region East exist. */
  static final class Reports implements BuilderResource.Reports {
    final List<JsonNode> bodies = new ArrayList<>();

    @Override
    public JsonNode describe( String domain, String model ) {
      return Json.parse( "{\"categories\":[{\"id\":\"c\",\"columns\":[{\"id\":\"REGION\"},{\"id\":\"AMOUNT\"}]}]}" );
    }

    @Override
    public JsonNode run( JsonNode body ) {
      bodies.add( body );
      boolean east = body.path( "filters" ).toString().contains( "\"East\"" );
      return Json.parse( east ? "{\"rows\":[[\"East\"]]}" : "{\"rows\":[]}" );
    }
  }

  static JsonNode anchor( String json ) throws InvalidSpec {
    return CommentAnchor.parse( Json.parse( json ) );
  }

  @Test
  void theSamePointHasTheSameKeyWhateverTheOrder() throws Exception {
    JsonNode a = anchor( "{\"widget\":\"cube\",\"members\":[\"[Time].[2026]\",\"[Region].[East]\"]}" );
    JsonNode b = anchor( "{\"widget\":\"cube\",\"members\":[\"[Region].[East]\",\"[Time].[2026]\"],\"filters\":[\"ignored\"]}" );
    assertEquals( CommentAnchor.key( a ), CommentAnchor.key( b ) );
    assertFalse( b.has( "filters" ), "filters aren't part of a point" );
  }

  @Test
  void onlyUniqueNamesAndPlainValuesAreAccepted() {
    for ( String bad : new String[] {
      "{\"widget\":\"\"}",
      "{\"widget\":\"a b\"}",
      "{\"widget\":\"w\",\"members\":[\"West\"]}",
      "{\"widget\":\"w\",\"members\":[\"[Region].[West]) ON 0 FROM [HR]\"]}",
      "{\"widget\":\"w\",\"members\":[1]}",
      "{\"widget\":\"w\",\"cells\":[{\"column\":\"R\",\"value\":{\"x\":1}}]}",
      "{\"widget\":\"w\",\"cells\":[{\"column\":\"R\",\"value\":\"a\"},{\"column\":\"R\",\"value\":\"b\"}]}",
      "{\"widget\":\"w\",\"measure\":\"m\\u202E\"}" } ) {
      assertThrows( InvalidSpec.class, () -> anchor( bad ), bad );
    }
  }

  @Test
  void aCubePointIsCheckedWithItsWidgetsOwnCube() throws Exception {
    Cubes cubes = new Cubes();
    JsonNode east = anchor( "{\"widget\":\"cube\",\"measure\":\"[Measures].[Sales]\",\"members\":[\"[Region].[East]\",\"[Time].[2026]\"]}" );
    assertTrue( CommentAnchor.visible( DASH, east, new Reports(), cubes, p -> null ) );
    assertEquals( "SteelWheels: SELECT {[Measures].[Sales]} ON COLUMNS, {([Region].[East], [Time].[2026])} ON ROWS FROM [Sales]", cubes.mdx.get( 0 ) );
    JsonNode west = anchor( "{\"widget\":\"cube\",\"members\":[\"[Region].[West]\"]}" );
    assertFalse( CommentAnchor.visible( DASH, west, new Reports(), cubes, p -> null ), "a member the role hides" );
    assertNull( CommentAnchor.cubeMdx( "Sales", Json.parse( "{\"measure\":\"[Region].[West]\"}" ) ), "a measure must be a measure" );
    assertEquals( "[a]]b]", CommentAnchor.bracket( "a]b" ) );
  }

  @Test
  void aModelPointIsCheckedWithAOneRowQueryOnTheWidgetsOwnModel() throws Exception {
    Reports reports = new Reports();
    JsonNode east = anchor( "{\"widget\":\"model\",\"measure\":\"AMOUNT\",\"cells\":[{\"column\":\"REGION\",\"value\":\"East\"}]}" );
    assertTrue( CommentAnchor.visible( DASH, east, reports, new Cubes(), p -> null ) );
    JsonNode body = reports.bodies.get( 0 );
    assertEquals( "sales.xmi", body.path( "domain" ).asText() );
    assertEquals( "BV", body.path( "model" ).asText() );
    assertEquals( 1, body.path( "limit" ).asInt() );
    assertEquals( "EQUAL", body.path( "filters" ).get( 0 ).path( "op" ).asText() );
    JsonNode west = anchor( "{\"widget\":\"model\",\"cells\":[{\"column\":\"REGION\",\"value\":\"West\"}]}" );
    assertFalse( CommentAnchor.visible( DASH, west, reports, new Cubes(), p -> null ), "no row the viewer may see" );
    JsonNode hiddenColumn = anchor( "{\"widget\":\"model\",\"cells\":[{\"column\":\"SALARY\",\"value\":\"1\"}]}" );
    int before = reports.bodies.size();
    assertFalse( CommentAnchor.visible( DASH, hiddenColumn, reports, new Cubes(), p -> null ), "a column the viewer can't see" );
    assertEquals( before, reports.bodies.size(), "refused before any query runs" );
  }

  @Test
  void widgetsThatAreGoneOrHaveNoPointsFailClosed() throws Exception {
    assertFalse( CommentAnchor.visible( DASH, anchor( "{\"widget\":\"removed\"}" ), new Reports(), new Cubes(), p -> null ) );
    assertTrue( CommentAnchor.visible( DASH, anchor( "{\"widget\":\"text\"}" ), new Reports(), new Cubes(), p -> null ) );
    assertFalse( CommentAnchor.visible( DASH, anchor( "{\"widget\":\"text\",\"members\":[\"[A].[B]\"]}" ), new Reports(), new Cubes(), p -> null ) );
    // a saved analysis is read as the viewer: one they can't read fails
    CommentAnchor.Files unreadable = p -> {
      throw new IllegalStateException( "no access" );
    };
    assertFalse( CommentAnchor.visible( DASH, anchor( "{\"widget\":\"saved\",\"members\":[\"[Region].[East]\"]}" ), new Reports(), new Cubes(), unreadable ) );
    CommentAnchor.Files analysis = p -> Json.parse( "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"Sales\"}" );
    assertTrue( CommentAnchor.visible( DASH, anchor( "{\"widget\":\"saved\",\"members\":[\"[Region].[East]\"]}" ), new Reports(), new Cubes(), analysis ) );
  }
}
