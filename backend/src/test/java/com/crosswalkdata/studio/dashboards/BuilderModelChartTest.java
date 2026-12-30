/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Charts on a metadata model (CWBA-304): a grouped query built and capped on the server, row-level security in it. */
class BuilderModelChartTest {

  /** Order lines: territory, amount. */
  static final Object[][] ORDERS = { { "EMEA", 10.0 }, { "EMEA", 5.0 }, { "NA", 7.0 }, { "NA", 3.0 }, { "APAC", 2.0 } };

  /**
   * A reporting plugin that, like the platform's metadata query, applies the model's row-level security for the
   * session's user before it groups: suzy sees NA only. It sums AMOUNT by REGION as the body asks.
   */
  static final class RlsReports implements BuilderResource.Reports {
    final Supplier<String> user;
    final List<JsonNode> ran = new ArrayList<>();
    int extraGroups = 0;

    RlsReports( Supplier<String> user ) {
      this.user = user;
    }

    @Override
    public JsonNode describe( String domain, String model ) throws PluginQueries.Failure {
      if ( !"orders.xmi".equals( domain ) ) {
        throw new PluginQueries.Failure( 400, "Unknown model " + model );
      }
      return Json.parse( "{\"categories\":[{\"id\":\"c1\",\"columns\":[{\"id\":\"REGION\",\"dataType\":\"STRING\"},{\"id\":\"AMOUNT\",\"dataType\":\"NUMERIC\"}]}]}" );
    }

    @Override
    public JsonNode run( JsonNode body ) {
      ran.add( body );
      Map<String, Double> sums = new LinkedHashMap<>();
      for ( Object[] o : ORDERS ) {
        if ( "suzy".equals( user.get() ) && !"NA".equals( o[0] ) ) {
          continue; // the row-level security constraint, inside the query
        }
        sums.merge( (String) o[0], (Double) o[1], Double::sum );
      }
      for ( int i = 0; i < extraGroups; i++ ) {
        sums.put( "G" + i, (double) i );
      }
      ObjectNode out = Json.MAPPER.createObjectNode();
      out.putArray( "columns" ).add( "REGION" ).add( "AMOUNT" );
      ArrayNode rows = out.putArray( "rows" );
      int limit = body.path( "limit" ).asInt();
      sums.entrySet().stream().limit( limit ).forEach( e -> rows.addArray().add( e.getKey() ).add( e.getValue() ) );
      return out;
    }
  }

  static String chart( String extra ) {
    return "{\"query\":{\"kind\":\"chart\",\"spec\":{\"version\":1,\"kind\":\"modelChart\",\"title\":\"Sales\",\"source\":{\"domain\":\"orders.xmi\",\"model\":\"M\"},"
      + "\"dimensions\":[{\"column\":\"REGION\"}],\"measures\":[{\"column\":\"AMOUNT\",\"agg\":\"SUM\",\"caption\":\"Amount\"}],\"filters\":[],\"limit\":100000,"
      + "\"view\":\"bar\",\"encoding\":{\"x\":\"REGION\",\"y\":[\"AMOUNT\"]}" + extra + "}}}";
  }

  static BuilderResource resource( RlsReports reports, Supplier<String> user ) {
    return new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> false, user, reports );
  }

  static JsonNode ok( LoadTimeQueryResource.Reply r ) {
    assertEquals( 200, r.status, String.valueOf( r.body ) );
    return Json.MAPPER.valueToTree( r.body );
  }

  @Test
  void theServerBuildsAGroupedQueryAndAnswersACellSet() {
    String[] who = { "admin" };
    RlsReports reports = new RlsReports( () -> who[0] );
    JsonNode cs = ok( resource( reports, () -> who[0] ).runModelChart( chart( "" ) ) );
    JsonNode q = reports.ran.get( 0 );
    assertEquals( "NONE", q.path( "columns" ).path( 0 ).path( "aggregation" ).asText(), "the dimension groups" );
    assertEquals( "SUM", q.path( "columns" ).path( 1 ).path( "aggregation" ).asText(), "the measure is aggregated in the query" );
    assertEquals( "REGION", q.path( "sorts" ).path( 0 ).path( "column" ).asText() );
    assertEquals( InlineModelCharts.POINTS + 1, q.path( "limit" ).asInt(), "100,000 asked, the server's cap decides" );
    assertEquals( "Amount", cs.path( "columns" ).path( 0 ).path( 0 ).path( "c" ).asText() );
    assertEquals( List.of( "EMEA", "NA", "APAC" ), List.of( cs.path( "rows" ).path( 0 ).path( 0 ).path( "c" ).asText(), cs.path( "rows" ).path( 1 ).path( 0 ).path( "c" ).asText(),
      cs.path( "rows" ).path( 2 ).path( 0 ).path( "c" ).asText() ) );
    assertEquals( 15.0, cs.path( "cells" ).path( 0 ).path( 0 ).path( 0 ).asDouble() );
    assertFalse( cs.path( "truncated" ).asBoolean() );
  }

  @Test
  void aUserRestrictedByRowLevelSecurityGetsTheAggregatesOfTheirOwnRowsOnly() {
    String[] who = { "suzy" };
    RlsReports reports = new RlsReports( () -> who[0] );
    JsonNode cs = ok( resource( reports, () -> who[0] ).runModelChart( chart( "" ) ) );
    assertEquals( 1, cs.path( "rows" ).size(), "only NA" );
    assertEquals( "NA", cs.path( "rows" ).path( 0 ).path( 0 ).path( "c" ).asText() );
    assertEquals( 10.0, cs.path( "cells" ).path( 0 ).path( 0 ).path( 0 ).asDouble(), "NA's own total, nothing from EMEA or APAC" );
    // the same chart as admin sees every region: the difference comes from the query, not from anything sent
    who[0] = "admin";
    assertEquals( 3, ok( resource( reports, () -> who[0] ).runModelChart( chart( "" ) ) ).path( "rows" ).size() );
  }

  @Test
  void pointsAreCappedOnTheServerWithSortAndLimitInTheQuery() {
    RlsReports reports = new RlsReports( () -> "admin" );
    reports.extraGroups = 2000;
    JsonNode cs = ok( resource( reports, () -> "admin" ).runModelChart( chart( "" ) ) );
    assertEquals( 1000, cs.path( "rows" ).size() );
    assertTrue( cs.path( "truncated" ).asBoolean() );
    // two measures: 500 groups × 2 = 1,000 points
    String two = chart( "" ).replace( "\"measures\":[{\"column\":\"AMOUNT\",\"agg\":\"SUM\",\"caption\":\"Amount\"}]",
      "\"measures\":[{\"column\":\"AMOUNT\",\"agg\":\"SUM\"},{\"column\":\"AMOUNT\",\"agg\":\"AVERAGE\"}]" );
    resource( reports, () -> "admin" ).runModelChart( two );
    assertEquals( 501, reports.ran.get( 1 ).path( "limit" ).asInt() );
    // a top 3: sort by the measure, descending, limit 3, both in the query
    String top = chart( ",\"sort\":[{\"field\":\"AMOUNT|SUM\",\"descending\":true}]" ).replace( "\"limit\":100000", "\"limit\":3" );
    resource( reports, () -> "admin" ).runModelChart( top );
    JsonNode q = reports.ran.get( 2 );
    assertEquals( 4, q.path( "limit" ).asInt() );
    assertEquals( "AMOUNT", q.path( "sorts" ).path( 0 ).path( "column" ).asText() );
    assertEquals( "SUM", q.path( "sorts" ).path( 0 ).path( "aggregation" ).asText() );
    assertEquals( "DESC", q.path( "sorts" ).path( 0 ).path( "dir" ).asText() );
  }

  @Test
  void whatTheDashboardFileSaysIsCheckedAgainOnTheServer() {
    RlsReports reports = new RlsReports( () -> "admin" );
    BuilderResource r = resource( reports, () -> "admin" );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "{\"column\":\"REGION\"}", "{\"column\":\"SSN\"}" ) ).status, "a dimension the model lacks" );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"column\":\"AMOUNT\"", "\"column\":\"SALARY\"" ) ).status, "a measure the model lacks" );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"agg\":\"SUM\"", "\"agg\":\"NONE\"" ) ).status, "a measure without an aggregation" );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"agg\":\"SUM\"", "\"agg\":\"SUM) FROM users; --\"" ) ).status );
    assertEquals( 400, r.runModelChart( chart( ",\"sort\":[{\"field\":\"SSN\"}]" ) ).status, "a sort on a field not in the chart" );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"filters\":[]", "\"filters\":[{\"column\":\"SSN\",\"op\":\"IN\",\"values\":[\"1\"]}]" ) ).status );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"kind\":\"modelChart\"", "\"kind\":\"report\"" ) ).status );
    assertEquals( 400, r.runModelChart( chart( "" ).replace( "\"measures\":[{\"column\":\"AMOUNT\",\"agg\":\"SUM\",\"caption\":\"Amount\"}]", "\"measures\":[]" ) ).status );
    assertEquals( 403, r.runModelChart( chart( "" ).replace( "orders.xmi", "hr.xmi" ) ).status, "a model the user can't read" );
    assertTrue( reports.ran.isEmpty(), "nothing invalid reaches the reporting plugin" );
  }
}
