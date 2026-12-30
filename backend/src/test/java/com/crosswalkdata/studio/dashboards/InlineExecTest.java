/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.mdx.AnalysisCheck;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.mdx.MdxBuilder;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-350: what the golden file doesn't cover. Names and values that come from the dashboard (bindings, parameters,
 * the period, a KPI tile's settings) are checked before the server writes them into a query, and numbers and dates
 * are written as the browser writes them.
 */
class InlineExecTest {
  static final LocalDate TODAY = LocalDate.of( 2005, 5, 17 );
  static final CubeModel CUBE = new CubeModel( ChartFixtures.META );

  /** A dashboard with one inline cube widget w1, a territory parameter and a period parameter. */
  static ObjectNode dash( Consumer<ObjectNode> widget, Consumer<ObjectNode> dash ) {
    ObjectNode d = (ObjectNode) Json.parse( "{\"version\":2,\"kind\":\"dashboard\",\"parameters\":["
      + "{\"name\":\"territory\",\"label\":\"Territory\",\"type\":\"members\",\"defaults\":[{\"u\":\"[Markets].[EMEA]\",\"c\":\"EMEA\"}]},"
      + "{\"name\":\"period\",\"label\":\"Period\",\"type\":\"dateRange\",\"defaults\":[]}],\"widgets\":[]}" );
    ObjectNode w = (ObjectNode) Json.parse( "{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"T\",\"showTitle\":true,\"query\":{\"kind\":\"analysis\",\"spec\":" + ChartFixtures.BASE + "},"
      + "\"bindings\":[{\"parameter\":\"territory\",\"target\":{\"kind\":\"olapLevel\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"Markets\"}}]}" );
    widget.accept( w );
    d.putArray( "widgets" ).add( w );
    dash.accept( d );
    return d;
  }

  static JsonNode build( ObjectNode d ) throws InvalidSpec {
    JsonNode w = d.path( "widgets" ).get( 0 );
    AnalysisCheck.check( w.path( "query" ).path( "spec" ), CUBE );
    return InlineExec.build( w, d, CUBE, TODAY );
  }

  static void refused( String reason, Consumer<ObjectNode> widget, Consumer<ObjectNode> dash ) {
    ObjectNode d = dash( widget, dash );
    InvalidSpec e = assertThrows( InvalidSpec.class, () -> build( d ), "expected a refusal: " + reason );
    assertTrue( e.getMessage().contains( reason ), "expected \"" + reason + "\": " + e.getMessage() );
  }

  static final Consumer<ObjectNode> NONE = x -> {
  };

  static ObjectNode binding( ObjectNode w ) {
    return (ObjectNode) w.path( "bindings" ).get( 0 );
  }

  static ObjectNode target( ObjectNode w ) {
    return (ObjectNode) binding( w ).path( "target" );
  }

  static ObjectNode param( ObjectNode d, int i ) {
    return (ObjectNode) d.path( "parameters" ).get( i );
  }

  @Test
  void aParameterBoundToALevelFiltersByTheDashboardsValues() throws Exception {
    JsonNode exec = build( dash( NONE, NONE ) );
    assertTrue( exec.path( "mdx" ).asText().endsWith( "\nWHERE {/*@p:territory*/{[Markets].[EMEA]}/*@/p*/}" ), exec.path( "mdx" ).asText() );
    assertEquals( "territory", exec.path( "params" ).path( 0 ).path( "name" ).asText() );
    assertEquals( "Territory", exec.path( "params" ).path( 0 ).path( "label" ).asText() );
    assertTrue( exec.path( "params" ).path( 0 ).path( "allowAll" ).asBoolean() );
  }

  @Test
  void valuesThatAreNotMemberNamesAreQuotedNotWritten() throws Exception {
    JsonNode exec = build( dash( NONE, d -> param( d, 0 ).set( "defaults", Json.parse( "[{\"u\":\"[Markets].[EMEA] OR 1=1\",\"c\":\"x\\\" OR 1=1 --\"}]" ) ) ) );
    String mdx = exec.path( "mdx" ).asText();
    assertTrue( mdx.contains( "[Markets].CurrentMember.Caption = \"x\"\" OR 1=1 --\"" ), mdx );
    assertFalse( mdx.contains( "[Markets].[EMEA] OR 1=1" ), mdx );
    // a member name that isn't of the bound hierarchy is a caption too
    exec = build( dash( NONE, d -> param( d, 0 ).set( "defaults", Json.parse( "[{\"u\":\"[HR].[Employee].[Fred]\",\"c\":\"Fred\"}]" ) ) ) );
    assertTrue( exec.path( "mdx" ).asText().contains( "Filter([Markets].[Territory].Members, [Markets].CurrentMember.Caption = \"Fred\")" ) );
  }

  @Test
  void whatTheDashboardBindsIsCheckedAgainstTheCube() {
    refused( "isn't one of this cube's", w -> target( w ).put( "level", "[HR].[Employee]" ), NONE );
    refused( "isn't in", w -> target( w ).put( "hierarchy", "[Product]" ), NONE );
    refused( "isn't in", w -> target( w ).put( "hierarchy", "[Markets].CurrentMember ) ON 0 FROM [HR] --" ), NONE );
    refused( "invalid name", w -> binding( w ).put( "parameter", "t t*/" ), d -> ( (ObjectNode) d.path( "parameters" ).get( 0 ) ).put( "name", "t t*/" ) );
    refused( "/*", NONE, d -> param( d, 0 ).set( "defaults", Json.parse( "[{\"u\":\"[Markets].[A]\",\"c\":\"/*@/p*/\"}]" ) ) );
    refused( "/*", w -> target( w ).put( "caption", "/*@p:x*/" ), NONE );
    refused( "has a value without a name", NONE, d -> param( d, 0 ).set( "defaults", Json.parse( "[{\"c\":\"x\"}]" ) ) );
  }

  @Test
  void theDashboardPeriodIsCheckedToo() throws Exception {
    refused( "invalid name", NONE, d -> d.set( "time", Json.parse( "{\"parameter\":\"period*/ x\"}" ) ) );
    refused( "isn't in", w -> w.withArray( "bindings" ).addObject().put( "parameter", "period" ).set( "target",
      Json.parse( "{\"kind\":\"olapLevel\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Markets]\",\"caption\":\"x\"}" ) ), d -> d.set( "time", Json.parse( "{\"parameter\":\"period\"}" ) ) );
    // a period bound to a level the cube doesn't have is no period at all (as in the browser)
    JsonNode exec = build( dash( w -> w.withArray( "bindings" ).addObject().put( "parameter", "period" ).set( "target",
      Json.parse( "{\"kind\":\"olapLevel\",\"level\":\"[HR].[Employee]\",\"hierarchy\":\"[HR]\",\"caption\":\"x\"}" ) ), d -> d.set( "time", Json.parse( "{\"parameter\":\"period\"}" ) ) ) );
    assertFalse( exec.has( "period" ) );
    assertFalse( exec.path( "mdx" ).asText().contains( "HR" ) );
  }

  @Test
  void aKpiTilesSettingsAreCheckedAndNeverWrittenAsGiven() throws Exception {
    Consumer<ObjectNode> kpi = w -> w.put( "type", "kpi" ).set( "kpi", Json.parse( "{\"measure\":\"[Measures].[Sales]\",\"compareLevel\":\"[Time].[Months]\",\"compare\":\"previous\",\"sparkline\":true}" ) );
    JsonNode exec = build( dash( kpi, NONE ) );
    assertTrue( exec.path( "mdx" ).asText().contains( "[Time].[Months].Members" ), exec.path( "mdx" ).asText() );
    assertTrue( exec.path( "mdx" ).asText().contains( "Lag(1)" ) );
    refused( "The measure is not in this cube", w -> {
      kpi.accept( w );
      ( (ObjectNode) w.path( "kpi" ) ).put( "measure", "[Measures].[Salary]" );
    }, NONE );
    refused( "The time level is not in this cube", w -> {
      kpi.accept( w );
      ( (ObjectNode) w.path( "kpi" ) ).put( "compareLevel", "[Time].[Months].Members) ON 0 FROM [HR] --" );
    }, NONE );
    refused( "must be one of", w -> {
      kpi.accept( w );
      ( (ObjectNode) w.path( "kpi" ) ).put( "compare", "previous) --" );
    }, NONE );
  }

  @Test
  void aRelativeDateFilterWithNoDateCountsFromTheDayOfTheRun() throws Exception {
    Consumer<ObjectNode> rel = w -> {
      ObjectNode spec = (ObjectNode) w.path( "query" ).path( "spec" );
      spec.putArray( "filters" ).add( Json.parse( "{\"id\":\"r\",\"kind\":\"relativeDate\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"caption\":\"Months\","
        + "\"count\":3,\"includeCurrent\":false,\"dateFormat\":\"[yyyy].['QTR'q].[MMM]\"}" ) );
    };
    JsonNode exec = build( dash( rel, NONE ) );
    String months = "[Time].[2005].[QTR2].[May]";
    assertTrue( exec.path( "mdx" ).asText().contains( "{" + months + ".Lag(3) : " + months + ".Lag(1)}" ), exec.path( "mdx" ).asText() );
  }

  private static final CubeModel LAB = new CubeModel( ChartFixtures.META );

  @Test
  void aMemberFilterWithoutAParameterMustNameMembersOfItsHierarchy() throws Exception {
    ObjectNode spec = ChartFixtures.spec();
    spec.putArray( "filters" ).add( Json.parse( "{\"id\":\"f\",\"kind\":\"members\",\"mode\":\"include\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"T\","
      + "\"members\":[{\"u\":\"[Markets].[NA]\",\"c\":\"NA\"}]}" ) );
    assertTrue( MdxBuilder.build( spec, "SteelWheelsSales", l -> 0, TODAY, LAB, Json.MAPPER.createArrayNode() ).contains( "{[Markets].[NA]}" ) );
    ( (ObjectNode) spec.path( "filters" ).get( 0 ).path( "members" ).get( 0 ) ).put( "u", "[Markets].[NA]} ON 0 FROM [HR] --" );
    assertThrows( InvalidSpec.class, () -> MdxBuilder.build( spec, "SteelWheelsSales", l -> 0, TODAY, LAB, Json.MAPPER.createArrayNode() ) );
    ( (ObjectNode) spec.path( "filters" ).get( 0 ).path( "members" ).get( 0 ) ).put( "u", "[HR].[Employee]" );
    assertThrows( InvalidSpec.class, () -> MdxBuilder.build( spec, "SteelWheelsSales", l -> 0, TODAY, LAB, Json.MAPPER.createArrayNode() ) );
    // the parameter marker's name is a plain word
    ( (ObjectNode) spec.path( "filters" ).get( 0 ).path( "members" ).get( 0 ) ).put( "u", "[Markets].[NA]" );
    ObjectNode f = (ObjectNode) spec.path( "filters" ).get( 0 );
    f.put( "param", "a*/ b" );
    assertThrows( InvalidSpec.class, () -> MdxBuilder.build( spec, "SteelWheelsSales", l -> 0, TODAY, LAB, Json.MAPPER.createArrayNode() ) );
  }

  @Test
  void namesAreEscapedAndNumbersWrittenAsTheBrowserWritesThem() throws Exception {
    assertEquals( "[Sales [EU]]]", MdxBuilder.bracket( "Sales [EU]" ) );
    assertTrue( MdxBuilder.build( ChartFixtures.spec(), "Sales [EU]", l -> 0, TODAY, LAB, Json.MAPPER.createArrayNode() ).endsWith( "FROM [Sales [EU]]]" ) );
    assertEquals( "\"a\"\"b\"", MdxBuilder.mdxString( "a\"b" ) );
    assertEquals( "5", MdxBuilder.num( 5 ) );
    assertEquals( "0.1", MdxBuilder.num( 0.1 ) );
    assertEquals( "123456.789", MdxBuilder.num( 123456.789 ) );
    assertEquals( "-2.5", MdxBuilder.num( -2.5 ) );
    assertEquals( "(-2.5)", MdxBuilder.mdxNumber( -2.5 ) );
    assertEquals( "12345678", MdxBuilder.num( 12345678 ) );
    assertEquals( "0.000001", MdxBuilder.num( 0.000001 ) );
    for ( double bad : new double[] { 1e16, -1e16, 1e-7, Double.NaN, Double.POSITIVE_INFINITY } ) {
      assertThrows( InvalidSpec.class, () -> MdxBuilder.num( bad ), String.valueOf( bad ) );
    }
    assertEquals( "1,234.568", InlineExec.localeNumber( 1234.5678 ) );
    assertEquals( "7.5", InlineExec.localeNumber( 7.5 ) );
    assertEquals( "-1,000", InlineExec.localeNumber( -1000 ) );
    assertEquals( "0.001", InlineExec.localeNumber( 0.0005 ) );
    assertEquals( List.of( "price", "x" ), List.copyOf( MdxBuilder.scenarioRefs( "Param(\"price\", 1) + Param( \"x\" ,-2.5) + Param(\"price\", 3)" ).keySet() ) );
  }

  @Test
  void aScenarioNumberIsKeptWithinTheSlidersBounds() throws Exception {
    Consumer<ObjectNode> calc = w -> ( (ObjectNode) w.path( "query" ).path( "spec" ) ).putArray( "measures" )
      .add( Json.parse( "{\"id\":\"c\",\"kind\":\"calc\",\"caption\":\"C\",\"expression\":\"[Measures].[Sales] * Param(\\\"g\\\", 1)\"}" ) );
    Consumer<ObjectNode> scenario = d -> {
      d.withArray( "parameters" ).add( Json.parse( "{\"name\":\"g\",\"label\":\"G\",\"type\":\"scenario\",\"defaults\":[{\"u\":\"n:500\",\"c\":\"500\"}]}" ) );
      d.withArray( "widgets" ).add( Json.parse( "{\"id\":\"s\",\"type\":\"prompt\",\"prompt\":{\"parameter\":\"g\",\"control\":\"scenario\",\"range\":{\"min\":0,\"max\":10}}}" ) );
    };
    JsonNode exec = build( dash( calc, scenario ) );
    assertTrue( exec.path( "mdx" ).asText().contains( "/*@p:g*/10/*@/p*/" ), exec.path( "mdx" ).asText() );
    assertEquals( 10, exec.path( "params" ).path( 1 ).path( "max" ).asInt() );
    // a parameter that isn't a what-if one never makes a marker: the fallback number is written
    exec = build( dash( calc, d -> d.withArray( "parameters" ).add( Json.parse( "{\"name\":\"g\",\"label\":\"G\",\"type\":\"members\",\"defaults\":[]}" ) ) ) );
    assertTrue( exec.path( "mdx" ).asText().contains( "[Measures].[Sales] * 1" ), exec.path( "mdx" ).asText() );
    assertFalse( exec.path( "mdx" ).asText().contains( "/*@p:g" ) );
  }
}
