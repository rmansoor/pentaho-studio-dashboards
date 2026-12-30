/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ask this dashboard (CWBA-157): steps, their checks, and the endpoint's governance. */
class DashboardQuestionsTest {

  static final JsonNode CUBE = WidgetAssistantTest.CUBE;
  static final String QUERY = "{\"title\":\"Sales by quarter\",\"problem\":null,\"chart\":\"line\",\"rows\":[\"[Time].[Quarters]\"],\"columns\":[],"
    + "\"measures\":[\"[Measures].[Sales]\"],\"filters\":[],\"latest\":null,\"top\":null}";
  static final String QUERY_STEP = "{\"action\":\"query\",\"queries\":[{\"id\":\"q1\",\"query\":" + QUERY + "}],\"text\":\"\",\"figures\":[],\"problem\":null}";
  static final JsonNode STEPS = Json.parse( "[{\"queries\":[{\"id\":\"q1\",\"query\":" + QUERY + "}],"
    + "\"results\":[{\"id\":\"q1\",\"columns\":[\"Quarters\",\"Sales\"],\"rows\":[[\"QTR1 2004\",1080741.27],[\"QTR2 2004\",880000]],\"truncated\":false}]}]" );
  static String answer( String value ) {
    return "{\"action\":\"answer\",\"queries\":[],\"text\":\"Sales fell from QTR1 to QTR2 2004.\",\"figures\":[{\"label\":\"QTR1 2004\",\"value\":\""
      + value + "\",\"query\":\"q1\"}],\"problem\":null}";
  }

  /** A model that answers a scripted sequence and records the messages. */
  static final class Script implements WidgetAssistant.Model {
    final List<String> answers;
    final List<String> users = new ArrayList<>();

    Script( String... answers ) {
      this.answers = new ArrayList<>( List.of( answers ) );
    }

    @Override
    public String complete( String system, String user, Map<String, Object> schema ) {
      users.add( user );
      return answers.size() > 1 ? answers.remove( 0 ) : answers.get( 0 );
    }
  }

  @Test
  void aFirstStepAsksForQueriesWithTheCubesOwnNames() throws Exception {
    Script m = new Script( QUERY_STEP );
    JsonNode ctx = Json.parse( "{\"title\":\"Sales overview\",\"widgets\":[\"Sales by month (analysis)\"],\"filters\":[\"Territory: EMEA\"]}" );
    JsonNode step = DashboardQuestions.next( m, "Why did sales dip?", CUBE, ctx, Json.parse( "[]" ) );
    assertEquals( "query", step.path( "action" ).asText() );
    String msg = m.users.get( 0 );
    assertTrue( msg.contains( "Question: Why did sales dip?" ) );
    assertTrue( msg.contains( "- Territory: EMEA" ), "the viewer's filters, said to be applied already" );
    assertTrue( msg.contains( "[Time].[Quarters]" ), "the cube's levels" );
    // a query naming a level the cube lacks goes back once, then fails
    String bad = QUERY_STEP.replace( "[Time].[Quarters]", "[Time].[Weeks]" );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( bad ), "q", CUBE, ctx, Json.parse( "[]" ) ) );
    assertTrue( e.getMessage().contains( "[Time].[Weeks]" ) );
    Script fixes = new Script( bad, QUERY_STEP );
    assertEquals( "query", DashboardQuestions.next( fixes, "q", CUBE, ctx, Json.parse( "[]" ) ).path( "action" ).asText() );
    assertTrue( fixes.users.get( 1 ).contains( "Your previous step failed" ) );
  }

  @Test
  void anAnswersFiguresMustBeValuesTheQueriesReturned() throws Exception {
    JsonNode ctx = Json.parse( "{}" );
    // exact, and rounded to the figure's own decimals
    assertEquals( "answer", DashboardQuestions.next( new Script( answer( "1080741.27" ) ), "q", CUBE, ctx, STEPS ).path( "action" ).asText() );
    assertEquals( "answer", DashboardQuestions.next( new Script( answer( "1080741" ) ), "q", CUBE, ctx, STEPS ).path( "action" ).asText() );
    assertEquals( "answer", DashboardQuestions.next( new Script( answer( "1,080,741.27" ) ), "q", CUBE, ctx, STEPS ).path( "action" ).asText() );
    // a number the results don't have, a missing query, and words for a value are refused
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( answer( "1200000" ) ), "q", CUBE, ctx, STEPS ) );
    assertTrue( e.getMessage().contains( "from query q1: isn't a value that query returned" ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( answer( "1080741.27" ).replace( "\"query\":\"q1\"", "\"query\":\"q9\"" ) ), "q", CUBE, ctx, STEPS ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( answer( "about a million" ) ), "q", CUBE, ctx, STEPS ) );
    // ids are new each step
    assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( QUERY_STEP ), "q", CUBE, ctx, STEPS ) );
  }

  static JsonNode fig( String value, String op, String of, String column ) {
    return Json.parse( "{\"label\":\"x\",\"value\":\"" + value + "\",\"query\":\"q1\",\"op\":\"" + op + "\",\"of\":" + of + ",\"column\":"
      + ( column == null ? "null" : "\"" + column + "\"" ) + "}" );
  }

  @Test
  void aWorkedOutFigureStatesItsArithmeticAndTheServerRedoesIt() throws Exception {
    JsonNode r = Json.parse( "{\"columns\":[\"Row\",\"Sales\"],\"rows\":[[\"2004 QTR1\",877418.97],[\"2005 QTR1\",1111260.1],[\"2004 QTR2\",null]]}" );
    // correct derivations pass, to the figure's own decimals
    assertNull( DashboardQuestions.backed( fig( "233841.13000000012", "difference", "[\"1111260.1\",\"877418.97\"]", null ), r ) );
    assertNull( DashboardQuestions.backed( fig( "26.65", "percent_change", "[\"1111260.1\",\"877418.97\"]", null ), r ) );
    assertTrue( DashboardQuestions.backed( fig( "44.12", "percent", "[\"877418.97\",\"1988679.07\"]", null ), r ).contains( "isn't a value" ),
      "a source that isn't returned (a total worked out elsewhere) can't stand in for one" );
    assertNull( DashboardQuestions.backed( fig( "1988679.07", "total", "[]", "Sales" ), r ) );
    assertNull( DashboardQuestions.backed( fig( "1111260.1", "max", "[]", "sales" ), r ) );
    assertNull( DashboardQuestions.backed( fig( "0.79", "ratio", "[\"877418.97\",\"1111260.1\"]", null ), r ) );
    // a share of a column's total, when the results have no total row (Q6)
    assertNull( DashboardQuestions.backed( fig( "44.12", "share", "[\"877418.97\"]", "Sales" ), r ) );
    assertTrue( DashboardQuestions.backed( fig( "45.12", "share", "[\"877418.97\"]", "Sales" ), r ).contains( "gives" ) );
    assertTrue( DashboardQuestions.backed( fig( "44.12", "share", "[\"877418.97\"]", "Units" ), r ).contains( "column" ) );
    JsonNode two = Json.parse( "{\"columns\":[\"Row\",\"Sales\",\"Units\"],\"rows\":[[\"a\",100,5],[\"b\",300,15]]}" );
    assertNull( DashboardQuestions.backed( fig( "25", "share", "[\"5\"]", "Units" ), two ) );
    assertTrue( DashboardQuestions.backed( fig( "1.67", "share", "[\"5\"]", "Sales" ), two ).contains( "isn't in the column" ), "a value from another column" );
    // a value rounded to two decimals passes where the model's long arithmetic would not (Q8)
    assertNull( DashboardQuestions.backed( fig( "233841.13", "difference", "[\"1111260.1\",\"877418.97\"]", null ), r ) );
    assertTrue( DashboardQuestions.backed( fig( "233841.1290000001", "difference", "[\"1111260.1\",\"877418.97\"]", null ), r ).contains( "gives" ) );
    // the same number with wrong or unreturned sources is refused
    assertTrue( DashboardQuestions.backed( fig( "233841.13", "difference", "[\"1111260.1\",\"877419\"]", null ), r ).contains( "gives" ),
      "a source rounded to whole units is still a returned value, but then the difference doesn't come out" );
    assertTrue( DashboardQuestions.backed( fig( "233841.13", "difference", "[\"1111260.1\",\"877418.96\"]", null ), r ).contains( "isn't a value" ) );
    assertTrue( DashboardQuestions.backed( fig( "233841.13", "sum", "[\"1111260.1\",\"877418.97\"]", null ), r ).contains( "gives" ) );
    assertTrue( DashboardQuestions.backed( fig( "26.75", "percent_change", "[\"1111260.1\",\"877418.97\"]", null ), r ).contains( "gives" ) );
    assertTrue( DashboardQuestions.backed( fig( "1918679.07", "total", "[]", "Sales" ), r ).contains( "gives" ) );
    assertTrue( DashboardQuestions.backed( fig( "877418.97", "max", "[]", "Sales" ), r ).contains( "gives" ), "the wrong row named highest (Q5)" );
    assertTrue( DashboardQuestions.backed( fig( "1988679.07", "total", "[]", "Units" ), r ).contains( "column" ) );
    // a bare plausible number with no arithmetic is refused, however small
    assertTrue( DashboardQuestions.backed( fig( "26.65", "value", "[]", null ), r ).contains( "isn't a value" ) );
    assertTrue( DashboardQuestions.backed( fig( "3", "value", "[]", null ), r ).contains( "isn't a value" ) );
    // through the step check
    JsonNode steps = Json.parse( "[{\"queries\":[{\"id\":\"q1\",\"query\":" + QUERY + "}],\"results\":[" + r.toString().replace( "{\"columns\"", "{\"id\":\"q1\",\"columns\"" ) + "]}]" );
    String ok = "{\"action\":\"answer\",\"queries\":[],\"text\":\"Up 233841.13.\",\"figures\":[" + fig( "233841.13", "difference", "[\"1111260.1\",\"877418.97\"]", null ) + "],\"problem\":null}";
    assertEquals( "answer", DashboardQuestions.next( new Script( ok ), "q", CUBE, Json.parse( "{}" ), steps ).path( "action" ).asText() );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( ok.replace( "\"difference\"", "\"value\"" ).replace( "[\"1111260.1\",\"877418.97\"]", "[]" ) ), "q", CUBE, Json.parse( "{}" ), steps ) );
    assertTrue( e.getMessage().contains( "say how it's worked out" ) );
  }

  static String answerWith( String text, String... figures ) {
    return "{\"action\":\"answer\",\"queries\":[],\"text\":\"" + text + "\",\"figures\":[" + String.join( ",", figures ) + "],\"problem\":null}";
  }

  static String figure( String value, String op, String of, String column, String direction ) {
    return "{\"label\":\"x\",\"value\":\"" + value + "\",\"query\":\"q1\",\"op\":\"" + op + "\",\"of\":" + of + ",\"column\":"
      + ( column == null ? "null" : "\"" + column + "\"" ) + ",\"direction\":\"" + direction + "\"}";
  }

  static final JsonNode TERRITORIES = Json.parse( "[{\"queries\":[{\"id\":\"q1\",\"query\":" + QUERY + "}],\"results\":[{\"id\":\"q1\","
    + "\"columns\":[\"Row\",\"2003\",\"2004\"],\"rows\":[[\"EMEA\",1681987.46,2396407.87],[\"NA\",1400000.0,1821246.78],[\"APAC\",343081.62,601606.09]]}]}]" );

  @Test
  void aSuperlativeNeedsAMaxOrMinOrATopQuery() throws Exception {
    JsonNode ctx = Json.parse( "{}" );
    // Q3/Q7-style: "most" and "top" with only plain values go back, then fail
    String q3 = answerWith( "EMEA had the most sales in 2004.", figure( "2396407.87", "value", "[]", null, "none" ) );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( q3 ), "q", CUBE, ctx, TERRITORIES ) );
    assertTrue( e.getMessage().contains( "\"most\"" ) );
    String q7 = answerWith( "The TOP customers were EMEA and NA.", figure( "2396407.87", "value", "[]", null, "none" ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( q7 ), "q", CUBE, ctx, TERRITORIES ) );
    // whole words only: "topic", "mostly" and "peaked" aren't superlatives here
    assertNull( DashboardQuestions.superlative( "On this topic, sales mostly peaked late." ) );
    // backed by max over a column passes
    String col = answerWith( "EMEA had the highest sales in 2004.", figure( "2396407.87", "max", "[]", "2004", "none" ) );
    assertEquals( "answer", DashboardQuestions.next( new Script( col ), "q", CUBE, ctx, TERRITORIES ).path( "action" ).asText() );
    // or by a top-N query among the steps
    JsonNode ranked = Json.parse( TERRITORIES.toString().replace( "\"top\":null", "\"top\":{\"level\":\"[Markets].[Territory]\",\"count\":3,\"measure\":\"[Measures].[Sales]\"}" ) );
    assertEquals( "answer", DashboardQuestions.next( new Script( q7 ), "q", CUBE, ctx, ranked ).path( "action" ).asText() );
    // the retry fixes it: the second answer is used
    Script fixes = new Script( q3, col );
    assertEquals( "answer", DashboardQuestions.next( fixes, "q", CUBE, ctx, TERRITORIES ).path( "action" ).asText() );
    assertTrue( fixes.users.get( 1 ).contains( "nothing backs it" ) );
  }

  @Test
  void growthTheMostIsAMaxOverTheAnswersOwnFigures() throws Exception {
    JsonNode ctx = Json.parse( "{}" );
    String emea = figure( "714420.41", "difference", "[\"2396407.87\",\"1681987.46\"]", null, "none" );
    String na = figure( "421246.78", "difference", "[\"1821246.78\",\"1400000\"]", null, "none" );
    String apac = figure( "258524.47", "difference", "[\"601606.09\",\"343081.62\"]", null, "none" );
    // Q8-style, backed: max over the three differences
    String ok = answerWith( "EMEA grew the most.", emea, na, apac, figure( "714420.41", "max", "[\"714420.41\",\"421246.78\",\"258524.47\"]", null, "none" ) );
    assertEquals( "answer", DashboardQuestions.next( new Script( ok ), "q", CUBE, ctx, TERRITORIES ).path( "action" ).asText() );
    // the max is computed, not taken from the model
    String wrongMax = answerWith( "NA grew the most.", emea, na, apac, figure( "421246.78", "max", "[\"714420.41\",\"421246.78\",\"258524.47\"]", null, "none" ) );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( wrongMax ), "q", CUBE, ctx, TERRITORIES ) );
    assertTrue( e.getMessage().contains( "the max of those values is 714420.41" ) );
    // a candidate that isn't itself a figure (here, a made-up smaller list) is refused
    String partial = answerWith( "EMEA grew the most.", emea, figure( "714420.41", "max", "[\"714420.41\",\"1\"]", null, "none" ) );
    e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( new Script( partial ), "q", CUBE, ctx, TERRITORIES ) );
    assertTrue( e.getMessage().contains( "isn't another figure" ) );
  }

  @Test
  void aFallIsSignedUnlessMarkedDown() {
    JsonNode r = Json.parse( "{\"columns\":[\"Row\",\"Sales\"],\"rows\":[[\"Nov\",1089048.01],[\"Dec\",475326.56]]}" );
    String of = "[\"475326.56\",\"1089048.01\"]";
    assertNull( DashboardQuestions.backed( Json.parse( figure( "-56.35", "percent_change", of, null, "none" ) ), r ) );
    assertNull( DashboardQuestions.backed( Json.parse( figure( "56.35", "percent_change", of, null, "down" ) ), r ), "a fall stated as positive, marked down" );
    assertNull( DashboardQuestions.backed( Json.parse( figure( "613721.45", "difference", of, null, "down" ) ), r ) );
    // Q9: positive without direction is refused, and the message says why
    String why = DashboardQuestions.backed( Json.parse( figure( "56.35", "percent_change", of, null, "none" ) ), r );
    assertTrue( why.contains( "is signed" ) && why.contains( "direction \"down\"" ), why );
    // "down" on a rise is refused: Dec to Nov went up
    String rise = "[\"1089048.01\",\"475326.56\"]";
    assertTrue( DashboardQuestions.backed( Json.parse( figure( "129.12", "percent_change", rise, null, "down" ) ), r ).contains( "gives" ) );
    // "down" means nothing on other ops
    assertTrue( DashboardQuestions.backed( Json.parse( figure( "2.29", "ratio", rise, null, "down" ) ), r ) == null );
  }

  @Test
  void aShareOfAnUnreturnedTotalPointsAtOpShare() {
    JsonNode r = Json.parse( "{\"columns\":[\"Row\",\"Sales\"],\"rows\":[[\"Classic Cars\",1838274.85],[\"Motorcycles\",3149465.0]]}" );
    String why = DashboardQuestions.backed( Json.parse( figure( "36.86", "percent", "[\"1838274.85\",\"4987739.84\"]", null, "none" ) ), r );
    assertTrue( why.contains( "use op share" ) && why.contains( "\"Sales\"" ), why );
    assertNull( DashboardQuestions.backed( Json.parse( figure( "36.86", "share", "[\"1838274.85\"]", "Sales", "none" ) ), r ) );
  }

  @Test
  void theLastStepMustAnswer() {
    StringBuilder steps = new StringBuilder( "[" );
    for ( int i = 1; i <= DashboardQuestions.MAX_STEPS; i++ ) {
      steps.append( i > 1 ? "," : "" ).append( "{\"queries\":[{\"id\":\"s" ).append( i ).append( "\",\"query\":" ).append( QUERY ).append( "}],\"results\":[]}" );
    }
    JsonNode full = Json.parse( steps.append( "]" ).toString() );
    Script m = new Script( QUERY_STEP.replace( "\"q1\"", "\"q9\"" ) );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> DashboardQuestions.next( m, "q", CUBE, Json.parse( "{}" ), full ) );
    assertTrue( e.getMessage().contains( "No more queries" ) );
    assertTrue( m.users.get( 0 ).contains( "This is the last step" ) );
  }

  @Test
  void limitsOnWhatARequestCarries() {
    assertNull( DashboardQuestions.tooBig( STEPS ) );
    assertNull( DashboardQuestions.tooBig( Json.parse( "[]" ) ) );
    StringBuilder rows = new StringBuilder( "[" );
    for ( int i = 0; i <= DashboardQuestions.MAX_ROWS; i++ ) {
      rows.append( i > 0 ? "," : "" ).append( "[1]" );
    }
    assertEquals( "a result is too large", DashboardQuestions.tooBig( Json.parse( "[{\"results\":[{\"rows\":" + rows + "]}]}]" ) ) );
    assertEquals( "a result cell is too long", DashboardQuestions.tooBig( Json.parse( "[{\"results\":[{\"rows\":[[\"" + "x".repeat( 81 ) + "\"]]}]}]" ) ) );
    assertFalse( DashboardQuestions.returned( "12", Json.parse( "{\"rows\":[[\"a\"]]}" ) ) );
  }

  @Test
  void theLogSeesOnlyWhatAStepAsksNotItsAnswer() {
    String withFilter = QUERY_STEP.replace( "\"filters\":[]", "\"filters\":[{\"level\":\"[Markets].[Territory]\",\"members\":[\"EMEA\"],\"exclude\":false}]" );
    assertEquals( "query, q1 on [Time].[Quarters] [Measures].[Sales] [Markets].[Territory], 0 figures", DashboardQuestions.summary( Json.parse( withFilter ) ) );
    String logged = DashboardQuestions.summary( Json.parse( answer( "1080741.27" ) ) );
    assertEquals( "answer, 1 figures", logged );
    assertFalse( logged.contains( "1080741" ) || logged.contains( "Sales fell" ) || logged.contains( "EMEA" ) );
    // a failure at WARN is its class and status, not its message
    assertEquals( "IllegalStateException, status 429", WidgetAssistantResource.failure( new IllegalStateException( "OpenAI answered 429: Rate limit, 1080741" ) ) );
    assertEquals( "IllegalStateException", WidgetAssistantResource.failure( new IllegalStateException( "The assistant's answer was cut off." ) ) );
  }

  @Test
  void theEndpointIsOffUntilAnAdministratorAllowsIt() {
    WidgetAssistantTest.MemoryStore store = new WidgetAssistantTest.MemoryStore();
    store.json = new WidgetAssistant.Settings( true, "openai", "gpt-x", "", "sk-test", false, false ).toJson();
    Script m = new Script( QUERY_STEP );
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> m, () -> "suzy", ( kind, src ) -> WidgetAssistantTest.CUBE_META,
      new WidgetAssistantResource.Quota( 100, () -> 0L ), WidgetAssistantTest.READY );
    String body = "{\"question\":\"Why did sales dip?\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"},\"context\":{},\"steps\":[]}";
    WidgetAssistantResource.Quota quota = new WidgetAssistantResource.Quota( 2, () -> 0L );
    assertEquals( 403, r.ask( body, false, quota ).status );
    assertTrue( m.users.isEmpty(), "nothing reaches the service while it's off" );
    store.json = new WidgetAssistant.Settings( true, "openai", "gpt-x", "", "sk-test", false, true ).toJson();
    assertEquals( 200, r.ask( body, false, quota ).status );
    assertEquals( 400, r.ask( body.replace( "\"olap\"", "\"meta\"" ), false, quota ).status );
    assertEquals( 200, r.ask( body, false, quota ).status );
    assertEquals( 429, r.ask( body, false, quota ).status, "each step counts toward the hourly asks" );
    assertEquals( 413, r.ask( "x".repeat( WidgetAssistantResource.MAX_ASK_BODY + 1 ), false, quota ).status );
    // the switch shows to administrators, and whether asking is on to everyone
    WidgetAssistant.Settings s = WidgetAssistant.Settings.parse( store.json ).withAi( WidgetAssistantTest.READY_AI );
    assertTrue( s.askSendsData );
    assertEquals( Boolean.TRUE, s.view( false ).get( "ask" ) );
    assertFalse( s.view( false ).containsKey( "askSendsData" ) );
    assertEquals( Boolean.TRUE, s.view( true ).get( "askSendsData" ) );
    assertFalse( s.with( Json.parse( "{\"askSendsData\":false}" ) ).askSendsData );
  }

  // ------------------------------------------------------------------ totals that don't exist (CWBA-417)

  static final JsonNode TOTALS_CUBE = DashboardQuestions.catalog( Json.parse( "{\"catalog\":\"c\",\"cube\":\"Sales\",\"dimensions\":[{\"uniqueName\":\"[Markets]\",\"caption\":\"Markets\",\"hierarchies\":[{\"uniqueName\":\"[Markets]\",\"hasAll\":true,"
    + "\"levels\":[{\"uniqueName\":\"[Markets].[Territory]\",\"caption\":\"Territory\",\"depth\":1}]}]}],\"measures\":[{\"uniqueName\":\"[Measures].[Sales]\",\"caption\":\"Sales\",\"aggregator\":\"SUM\"},"
    + "{\"uniqueName\":\"[Measures].[Margin]\",\"caption\":\"Margin\",\"aggregator\":\"UNKNOWN\",\"calculated\":true},{\"uniqueName\":\"[Measures].[Price]\",\"caption\":\"Price\",\"aggregator\":\"AVG\"}]}" ) );

  static String ask( String rows, String columns, String... measures ) {
    return "{\"title\":\"t\",\"problem\":null,\"chart\":\"table\",\"rows\":[" + rows + "],\"columns\":[" + columns + "],\"measures\":[\"[Measures].[" + String.join( "]\",\"[Measures].[", measures )
      + "]\"],\"filters\":[],\"latest\":null,\"top\":null}";
  }

  static JsonNode steps( String query, String columns, String rows, boolean truncated ) {
    return Json.parse( "[{\"queries\":[{\"id\":\"q1\",\"query\":" + query + "}],\"results\":[{\"id\":\"q1\",\"columns\":" + columns + ",\"rows\":" + rows + ",\"truncated\":" + truncated + "}]}]" );
  }

  static final String TERRITORY = "\"[Markets].[Territory]\"";
  static final JsonNode MARGINS = steps( ask( TERRITORY, "", "Margin" ), "[\"Row\",\"Margin\"]", "[[\"EMEA\",40],[\"NA\",30]]", false );

  static String says( String text, String value, String op, String of, String column ) {
    return "{\"action\":\"answer\",\"queries\":[],\"text\":\"" + text + "\",\"figures\":" + ( value == null ? "[]" : "[" + fig( value, op, of, column ) + "]" ) + ",\"problem\":null}";
  }

  static JsonNode next( JsonNode steps, String... answers ) throws Exception {
    return DashboardQuestions.next( new Script( answers ), "What's the total margin?", TOTALS_CUBE, Json.parse( "{}" ), steps );
  }

  static final String WHY = "I can’t give a total of Margin by adding up its values: it’s worked out from other numbers, so the result would be wrong. Ask for Margin overall, and the cube can work it out.";

  @Test
  void theAssistantIsToldWhichMeasuresCantBeAddedUp() throws Exception {
    Script m = new Script( says( "Margins differ.", null, null, null, null ) );
    DashboardQuestions.next( m, "q", TOTALS_CUBE, Json.parse( "{}" ), MARGINS );
    assertTrue( m.users.get( 0 ).contains( "Measures that can't be added up: Margin, Price\n" ), m.users.get( 0 ) );
  }

  @Test
  void aTotalOfARatioIsNeverGivenAndTheAnswerSaysWhy() throws Exception {
    for ( String wrong : List.of( says( "The total margin is 70.", "70", "total", "[]", "Margin" ), says( "Together 70.", "70", "sum", "[\"40\",\"30\"]", null ),
      says( "EMEA has 57.14% of it.", "57.14", "share", "[\"40\"]", "Margin" ) ) ) {
      JsonNode a = next( MARGINS, wrong );
      assertEquals( "answer", a.path( "action" ).asText() );
      assertEquals( wrong.contains( "share" ) ? WHY.replace( "a total of", "shares of" ) : WHY, a.path( "text" ).asText() );
      assertEquals( 0, a.path( "figures" ).size() );
    }
    // an average by its own name
    assertTrue( next( steps( ask( TERRITORY, "", "Price" ), "[\"Row\",\"Price\"]", "[[\"EMEA\",40],[\"NA\",30]]", false ), says( "70.", "70", "total", "[]", "Price" ) ).path( "text" ).asText().contains( "it’s an average" ) );
  }

  @Test
  void aSecondTryMayAskTheCubeOrAnswerButNeverDropsTheReason() throws Exception {
    String wrong = says( "The total margin is 70.", "70", "total", "[]", "Margin" );
    String query = "{\"action\":\"query\",\"queries\":[{\"id\":\"q2\",\"query\":" + ask( "", "", "Margin" ) + "}],\"text\":\"\",\"figures\":[],\"problem\":null}";
    assertEquals( "query", next( MARGINS, wrong, query ).path( "action" ).asText() );
    // the figure is gone but not the number: replaced
    assertEquals( WHY, next( MARGINS, wrong, says( "The total margin is 70.0.", null, null, null, null ) ).path( "text" ).asText() );
    // an answer about something else keeps its words, and gains the reason
    assertEquals( "EMEA leads NA.\n\n" + WHY, next( MARGINS, wrong, says( "EMEA leads NA.", null, null, null, null ) ).path( "text" ).asText() );
    // the cube's own total, from a query without rows, needs no excuse
    JsonNode both = Json.parse( "[" + MARGINS.get( 0 ) + "," + steps( ask( "", "", "Margin" ), "[\"\",\"Margin\"]", "[[\"\",36]]", false ).get( 0 ).toString().replace( "q1", "q2" ) + "]" );
    assertEquals( "Margin is 36 overall.", next( both, wrong, says( "Margin is 36 overall.", "36", "value", "[]", null ).replace( "\"query\":\"q1\"", "\"query\":\"q2\"" ) ).path( "text" ).asText() );
  }

  @Test
  void sumsAndOtherArithmeticWorkAsBefore() throws Exception {
    JsonNode sales = steps( ask( TERRITORY, "", "Sales" ), "[\"Row\",\"Sales\"]", "[[\"EMEA\",40],[\"NA\",30]]", false );
    assertEquals( "Sales are 70.", next( sales, says( "Sales are 70.", "70", "total", "[]", "Sales" ) ).path( "text" ).asText() );
    assertEquals( "answer", next( MARGINS, says( "EMEA is 10 higher.", "10", "difference", "[\"40\",\"30\"]", null ) ).path( "action" ).asText() );
    // several measures: each column goes by its own name
    JsonNode two = steps( ask( TERRITORY, "", "Sales", "Margin" ), "[\"Row\",\"Sales\",\"Margin\"]", "[[\"EMEA\",400,4],[\"NA\",300,3]]", false );
    assertEquals( "Sales are 700.", next( two, says( "Sales are 700.", "700", "total", "[]", "Sales" ) ).path( "text" ).asText() );
    assertEquals( "Sales are 700.", next( two, says( "Sales are 700.", "700", "sum", "[\"400\",\"300\"]", null ) ).path( "text" ).asText() );
    assertEquals( WHY, next( two, says( "Margins make 7.", "7", "sum", "[\"4\",\"3\"]", null ) ).path( "text" ).asText() );
    // columns named by members only: they may hold either measure
    JsonNode wide = steps( ask( "", TERRITORY, "Sales", "Margin" ), "[\"\",\"EMEA\",\"EMEA\"]", "[[\"\",400,4]]", false );
    assertEquals( WHY, next( wide, says( "404.", "400", "total", "[]", "EMEA" ) ).path( "text" ).asText() );
  }

  @Test
  void aTotalOfACutResultIsntGivenEither() throws Exception {
    JsonNode cut = steps( ask( TERRITORY, "", "Sales" ), "[\"Row\",\"Sales\"]", "[[\"EMEA\",40],[\"NA\",30]]", true );
    String text = next( cut, says( "Sales are 70.", "70", "total", "[]", "Sales" ) ).path( "text" ).asText();
    assertTrue( text.startsWith( "I can’t give a total of Sales from that result: it has more rows than I can read" ), text );
  }

  @Test
  void aCatalogThatDoesntSayCountsAsNotAddable() throws Exception {
    assertTrue( DashboardQuestions.next( new Script( says( "Sales are 1960741.27.", "1960741.27", "total", "[]", "Sales" ) ), "q", CUBE, Json.parse( "{}" ), STEPS ).path( "text" ).asText().contains( "can’t give a total of Sales" ) );
  }
}
