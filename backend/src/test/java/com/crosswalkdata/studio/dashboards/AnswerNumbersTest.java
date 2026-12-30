/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.pentaho.studio.util.Json;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-421: every number an answer's sentences state is backed, or the viewer doesn't see it as a fact. */
class AnswerNumbersTest {
  static final JsonNode CUBE = Json.parse( "{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"levels\":["
    + "{\"u\":\"[Markets].[Territory]\",\"caption\":\"Markets › Territory\",\"hierarchy\":\"[Markets]\"},{\"u\":\"[Product].[Product]\",\"caption\":\"Product › Product\",\"hierarchy\":\"[Product]\"},"
    + "{\"u\":\"[Customers].[Customer]\",\"caption\":\"Customer\",\"hierarchy\":\"[Customers]\"},{\"u\":\"[Time].[Months]\",\"caption\":\"Time › Months\",\"hierarchy\":\"[Time]\"}],"
    + "\"measures\":[{\"u\":\"[Measures].[Sales]\",\"caption\":\"Sales\",\"adds\":true},{\"u\":\"[Measures].[Margin]\",\"caption\":\"Margin\"},{\"u\":\"[Measures].[Buyers]\",\"caption\":\"Customers served\"}]}" );
  static final String QUERY = "{\"title\":\"t\",\"rows\":[\"[Markets].[Territory]\"],\"columns\":[],\"measures\":[\"[Measures].[Sales]\"],\"filters\":[],\"latest\":null,\"top\":{\"count\":5}}";
  static final JsonNode STEPS = Json.parse( "[{\"queries\":[{\"id\":\"q1\",\"query\":" + QUERY + "}],\"results\":[{\"id\":\"q1\",\"columns\":[\"Row\",\"Sales\"],\"rows\":["
    + "[\"EMEA\",1187402],[\"NA\",1940000],[\"1969 Harley Davidson Ultimate Chopper\",877418.97],[\"Boeing 747\",5000]]}]}]" );
  static final String FIGURES = "[" + figure( "1187402", "value" ) + "," + figure( "26.65", "percent_change" ) + "," + figure( "59", "percent" ) + "," + figure( "0.5876", "value" ) + ","
    + figure( "-613721.45", "difference" ) + "]";

  static String figure( String value, String op ) {
    return "{\"label\":\"x\",\"value\":\"" + value + "\",\"query\":\"q1\",\"op\":\"" + op + "\",\"of\":[],\"column\":null}";
  }

  private static AnswerNumbers numbers() {
    return new AnswerNumbers( "What are the top 5 customers with sales over 1 million?", Json.parse( "{\"filters\":[\"Period: Jan, Feb, Mar\",\"Years: 2004\"]}" ), STEPS, Json.parse( FIGURES ), CUBE );
  }

  @ParameterizedTest
  @ValueSource( strings = {
    // the story's examples
    "The top 5 customers are all in EMEA.", "Sales fell in 2004.", "Sales fell in Q3 2004.", "May 2005 was slow.", "They closed on 31 December.", "That holds over the last 3 months.",
    "Two of the four territories grew.", "2 of the 4 territories grew.", "The Boeing 747 sold well.", "The 1969 Harley Davidson led.", "Sales were up 26.7%.",
    // a figure, rounded or shortened
    "Sales were 1,187,402.", "Sales were $1,187,402.", "Sales were 1.2 million.", "Sales were 1.19M.", "Sales were $1.2m.", "Sales were 1,187 thousand.", "Sales were about 1,190,000.",
    "Sales passed over 1.1 million.", "Sales were nearly 1.2 million.", "Sales rose 27 percent.", "The margin is 59%.", "The margin is about 60%.", "The margin is 58.8%.",
    "Sales fell by 613,721.", "Sales changed by -613,721.45.", "Sales changed by −613,721.45.", "Les ventes ont augmenté de 26,7 %.", "Sales were 1.187.402,00.", "Sales were 1 187 402.",
    // given by the viewer, dates, names and lists
    "Five customers sold over 1 million.", "Sales rose between 2003 and 2004.", "Sales in the 1990s aren't included.", "From 1 to 15 March 2004 sales were flat.", "On March 31, 2004 the quarter closed.",
    "See 2004-03-31 and 31/03/2004.", "FY2004 ended well.", "Week 12 was quiet.", "1. EMEA leads.\n2. NA follows.", "EMEA is 1st and NA 2nd.", "The three months differ.", "One of them leads.",
    "Product S18_2325 sold well.", "The 747 sold well.", "Two-thirds of it is EMEA." } )
  void backed( String text ) {
    assertEquals( List.of(), numbers().unbacked( text ), text );
  }

  @ParameterizedTest
  @ValueSource( strings = {
    // the story's examples
    "Sales were 1.4 million.", "The margin is about 35%.",
    // near misses
    "Sales were 1.3 million.", "Sales were 1,187,502.", "Sales were 1 million euros too low at 2 million.", "Sales were over 1.2 million.", "Sales were under 1.1 million.", "Sales rose 26.8%.",
    "Sales rose 28 percent.", "Sales rose thirty-five percent.", "Sales were two million.", "Sales were half a million.", "Sales changed by -26.65%.",
    // a name's, a date's or a count's number isn't a value
    "Sales were 747.", "Sales were 747%.", "Sales were 2004 units.", "Sales were $2004.", "Sales grew 5%.", "EMEA sold 12 units.", "Nine of the territories grew.", "7 of the 9 territories grew.",
    "In March 35% were new.", "EMEA served 3 customers.", "Sales tripled to 3x.", "Sales were USD400.", "It took 1.2.3 tries." } )
  void notBacked( String text ) {
    assertFalse( numbers().unbacked( text ).isEmpty(), text );
  }

  @Test
  void onlyTheUnbackedSentenceGoes() {
    AnswerNumbers.Kept k = numbers().keep( "EMEA sold 1.2 million vs. a target of 3 million. NA grew 26.7%. Gift Ideas Co. Ltd. lost 44%. It isn't clear why." );
    assertEquals( "NA grew 26.7%. It isn't clear why.", k.text() );
    assertEquals( 2, k.leftOut() );
    assertEquals( new AnswerNumbers.Kept( "The list:\n1. EMEA leads.\n3. Both grew.", 1 ), numbers().keep( "The list:\n1. EMEA leads.\n2. NA lost 44%.\n3. Both grew." ) );
    assertEquals( new AnswerNumbers.Kept( "", 1 ), numbers().keep( "Sales were 1.4 million." ) );
    String fine = "EMEA sold 1.2 million.\n\nNA grew 26.7%.";
    assertEquals( new AnswerNumbers.Kept( fine, 0 ), numbers().keep( fine ) );
  }

  // ------------------------------------------------------------------ through the steps

  static String answer( String text, String label, String problem ) {
    return "{\"action\":\"answer\",\"queries\":[],\"text\":\"" + text + "\",\"figures\":[" + figure( "1187402", "value" ).replace( "\"x\"", "\"" + label + "\"" ) + "],\"problem\":"
      + ( problem == null ? "null" : "\"" + problem + "\"" ) + "}";
  }

  private static JsonNode next( DashboardQuestionsTest.Script model ) throws Exception {
    return DashboardQuestions.next( model, "How did EMEA do?", CUBE, Json.parse( "{}" ), STEPS );
  }

  @Test
  void theAssistantGetsOneMoreTryAndIsToldWhichNumber() throws Exception {
    DashboardQuestionsTest.Script m = new DashboardQuestionsTest.Script( answer( "EMEA sold 1.4 million.", "EMEA", null ), answer( "EMEA sold 1.2 million.", "EMEA", null ) );
    JsonNode a = next( m );
    assertEquals( "EMEA sold 1.2 million.", a.path( "text" ).asText() );
    assertFalse( a.has( "leftOut" ) );
    assertTrue( m.users.get( 1 ).contains( "Your previous step failed: The answer states 1.4 million, but no figure" ), m.users.get( 1 ) );
  }

  @Test
  void aSecondUnbackedSentenceIsLeftOutWithANote() throws Exception {
    JsonNode a = next( new DashboardQuestionsTest.Script( answer( "EMEA sold 1.2 million. That is 35% of all sales.", "EMEA", null ) ) );
    assertEquals( "EMEA sold 1.2 million.\n\nI left out a sentence because the data I read doesn’t back a number in it.", a.path( "text" ).asText() );
    assertEquals( 1, a.path( "figures" ).size() );
    String log = DashboardQuestions.summary( a );
    assertEquals( "answer, 1 figures, left out 1 sentence with numbers nothing backs", log );

    JsonNode none = next( new DashboardQuestionsTest.Script( answer( "EMEA sold 1.4 million.", "EMEA", null ) ) );
    assertTrue( none.path( "text" ).asText().startsWith( "I can’t give an answer that the data backs." ), none.toString() );
  }

  @Test
  void labelsAndTheProblemAreCheckedToo() throws Exception {
    JsonNode a = next( new DashboardQuestionsTest.Script( answer( "EMEA leads by sales.", "EMEA, up 35%", "Only 80% of sales have a territory." ) ) );
    assertEquals( "EMEA leads by sales.", a.path( "text" ).asText() );
    assertEquals( "Figure", a.path( "figures" ).path( 0 ).path( "label" ).asText() );
    assertTrue( a.path( "problem" ).isNull() );
  }

  @Test
  void anUnusableSecondTryKeepsTheFirstAnswersBackedSentences() throws Exception {
    JsonNode a = next( new DashboardQuestionsTest.Script( answer( "EMEA sold 1.2 million. NA sold 9 million.", "EMEA", null ), "not JSON" ) );
    assertTrue( a.path( "text" ).asText().startsWith( "EMEA sold 1.2 million.\n\nI left out a sentence" ), a.toString() );
    // and a second try that asks for another query goes on
    String query = "{\"action\":\"query\",\"queries\":[{\"id\":\"q2\",\"query\":" + DashboardQuestionsTest.QUERY.replace( "[Time].[Quarters]", "[Time].[Months]" ) + "}],\"text\":\"\",\"figures\":[],\"problem\":null}";
    assertEquals( "query", next( new DashboardQuestionsTest.Script( answer( "NA sold 9 million.", "EMEA", null ), query ) ).path( "action" ).asText() );
  }
}
