package org.pentaho.studio.dashboards;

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
      new WidgetAssistantResource.Quota( 100, () -> 0L ) );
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
    WidgetAssistant.Settings s = WidgetAssistant.Settings.parse( store.json );
    assertTrue( s.askSendsData );
    assertEquals( Boolean.TRUE, s.view( false ).get( "ask" ) );
    assertFalse( s.view( false ).containsKey( "askSendsData" ) );
    assertEquals( Boolean.TRUE, s.view( true ).get( "askSendsData" ) );
    assertFalse( s.with( Json.parse( "{\"askSendsData\":false}" ) ).askSendsData );
  }
}
