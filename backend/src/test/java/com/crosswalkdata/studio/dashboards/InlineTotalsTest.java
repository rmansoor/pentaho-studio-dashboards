/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lowagie.text.pdf.PdfPTable;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-797: a built table's group and grand totals in the PDF, with their small charts, as on screen; exact totals come
 * from queries run like the table's own, so a caller's row restriction holds for them too.
 */
class InlineTotalsTest {
  /** region, city, amount, customer */
  static final Object[][] ORDERS = {
    { "East", "Boston", 10d, "c1" }, { "East", "Boston", 5d, "c2" }, { "East", "Albany", 20d, "c1" },
    { "North", "Fargo", 7d, "c3" }, { "West", "Reno", 1000d, "c9" }, { "West", "Napa", 2000d, "c8" } };

  /**
   * The reporting plugin as the caller sees it: rows outside the caller's restriction (West, for suzy) never come back,
   * whichever query asks. Groups by the columns without an aggregation; SUM and COUNT_DISTINCT; IN filters.
   */
  static final class RestrictedReports implements BuilderResource.Reports {
    final List<JsonNode> ran = new ArrayList<>();
    final boolean restricted;

    RestrictedReports( boolean restricted ) {
      this.restricted = restricted;
    }

    @Override
    public JsonNode describe( String domain, String model ) {
      return Json.parse( "{\"categories\":[{\"id\":\"c1\",\"columns\":[{\"id\":\"REGION\",\"dataType\":\"STRING\"},{\"id\":\"CITY\",\"dataType\":\"STRING\"},"
        + "{\"id\":\"AMOUNT\",\"dataType\":\"NUMERIC\"},{\"id\":\"CUSTOMER\",\"dataType\":\"STRING\"}]}]}" );
    }

    @Override
    public JsonNode run( JsonNode body ) {
      ran.add( body );
      List<String> names = List.of( "REGION", "CITY", "AMOUNT", "CUSTOMER" );
      Map<List<Object>, List<Object[]>> groups = new LinkedHashMap<>();
      List<JsonNode> cols = new ArrayList<>();
      body.path( "columns" ).forEach( cols::add );
      outer:
      for ( Object[] o : ORDERS ) {
        if ( restricted && "West".equals( o[ 0 ] ) ) {
          continue; // the caller's row restriction, inside the query
        }
        for ( JsonNode f : body.path( "filters" ) ) {
          Set<String> vals = new HashSet<>();
          f.path( "values" ).forEach( v -> vals.add( v.asText() ) );
          if ( !vals.contains( String.valueOf( o[ names.indexOf( f.path( "column" ).asText() ) ] ) ) ) {
            continue outer;
          }
        }
        List<Object> key = new ArrayList<>();
        for ( JsonNode c : cols ) {
          if ( "NONE".equals( c.path( "aggregation" ).asText() ) ) {
            key.add( o[ names.indexOf( c.path( "column" ).asText() ) ] );
          }
        }
        groups.computeIfAbsent( key, k -> new ArrayList<>() ).add( o );
      }
      ObjectNode out = Json.MAPPER.createObjectNode();
      ArrayNode rows = out.putArray( "rows" );
      for ( Map.Entry<List<Object>, List<Object[]>> e : groups.entrySet() ) {
        ArrayNode r = rows.addArray();
        int k = 0;
        for ( JsonNode c : cols ) {
          int at = names.indexOf( c.path( "column" ).asText() );
          switch ( c.path( "aggregation" ).asText() ) {
            case "SUM" -> r.add( e.getValue().stream().mapToDouble( o -> (Double) o[ at ] ).sum() );
            case "COUNT_DISTINCT" -> r.add( e.getValue().stream().map( o -> o[ at ] ).collect( Collectors.toSet() ).size() );
            default -> r.add( String.valueOf( e.getKey().get( k++ ) ) );
          }
        }
      }
      return out;
    }
  }

  static final String TABLE = "{\"kind\":\"report\",\"spec\":{\"kind\":\"report\",\"domain\":\"sales.xmi\",\"model\":\"M\","
    + "\"groups\":[{\"column\":\"REGION\",\"caption\":\"Region\",\"showSummary\":true}],"
    + "\"filters\":[{\"column\":\"REGION\",\"op\":\"IN\",\"values\":[\"East\",\"North\",\"West\"]}],"
    + "\"columns\":[{\"column\":\"CITY\",\"caption\":\"City\",\"aggregation\":\"NONE\",\"summary\":\"NONE\"},"
    + "{\"column\":\"AMOUNT\",\"caption\":\"Amount\",\"aggregation\":\"SUM\",\"summary\":\"SUM\"},"
    + "{\"column\":\"AMOUNT\",\"caption\":\"Trend\",\"aggregation\":\"SUM\",\"summary\":\"NONE\",\"sparkline\":{\"type\":\"bar\"}},"
    + "{\"column\":\"CUSTOMER\",\"caption\":\"Customers\",\"aggregation\":\"COUNT_DISTINCT\",\"summary\":\"COUNT_DISTINCT\"}],"
    + "\"options\":{\"distinct\":false,\"rowLimit\":999999,\"showGrandTotal\":true}}}";

  private static List<String> firstCells( TableData t ) {
    return t.rows.stream().map( r -> r.kind + ":" + r.cells.get( 0 ) ).toList();
  }

  @Test
  void groupFootersAndAGrandTotalWithTheirSmallCharts() throws Exception {
    RestrictedReports reports = new RestrictedReports( false );
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( TABLE, "" ), org.pentaho.studio.render.StudioParams.none(), reports );
    assertEquals( List.of( "DATA:East", "DATA:East", "GROUP:East total", "DATA:North", "GROUP:North total", "DATA:West", "DATA:West",
      "GROUP:West total", "TOTAL:Grand total" ), firstCells( t ) );
    TableData.Row east = t.rows.get( 2 );
    // the sum from the rows; the distinct customers from the database (c1 twice in East is one customer)
    assertEquals( 35d, east.raw.get( 2 ) );
    assertEquals( 2d, east.raw.get( 4 ) );
    // the small chart: one point per row of the group, no text
    assertEquals( List.of( 15d, 20d ), t.sparks.get( 2 ).get( 3 ) );
    assertEquals( "", east.cells.get( 3 ) );
    assertEquals( "bar", t.sparkTypes.get( 3 ) );
    assertEquals( 3042d, t.rows.get( 8 ).raw.get( 2 ) );
    assertEquals( 5d, t.rows.get( 8 ).raw.get( 4 ) );
    // the table's query, one for the region footers and one for the grand total, all with the table's filters
    assertEquals( 3, reports.ran.size() );
    for ( JsonNode body : reports.ran ) {
      assertEquals( reports.ran.get( 0 ).path( "filters" ), body.path( "filters" ) );
      assertEquals( "sales.xmi", body.path( "domain" ).asText() );
    }
    PdfPTable pdf = InlineTablePdf.table( t, 50, 7 );
    assertEquals( 5, pdf.getNumberOfColumns() );
    assertEquals( 1 + 9, pdf.getRows().size() );
  }

  @Test
  void aRestrictedCallersTotalsNeverCountRowsTheyCantSee() throws Exception {
    RestrictedReports reports = new RestrictedReports( true );
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( TABLE, "" ), org.pentaho.studio.render.StudioParams.none(), reports );
    assertFalse( firstCells( t ).stream().anyMatch( s -> s.contains( "West" ) ) );
    TableData.Row grand = t.rows.get( t.rows.size() - 1 );
    assertEquals( TableData.RowKind.TOTAL, grand.kind );
    assertEquals( 42d, grand.raw.get( 2 ) );
    // the exact distinct count is the database's, run as the caller: c1, c2, c3 and not West's
    assertEquals( 3d, grand.raw.get( 4 ) );
    assertEquals( List.of( 15d, 20d, 7d ), t.sparks.get( t.rows.size() - 1 ).get( 3 ) );
  }

  @Test
  void summariesFollowTheScreensRules() {
    assertTrue( InlineTotals.allowed( "SUM", "SUM" ) );
    assertFalse( InlineTotals.allowed( "AVERAGE", "SUM" ) );
    assertTrue( InlineTotals.allowed( "AVERAGE", "AVERAGE" ) );
    assertTrue( InlineTotals.allowed( "AVERAGE", "MAXIMUM" ) );
    assertEquals( "{value} sum".replace( "{value}", "East" ), InlineTotals.footer( Json.parse( "{\"footerLabel\":\"{value} sum\"}" ), "East" ) );
    assertEquals( List.of( 3d, 4d ), InlineTotals.points( List.of( Json.parse( "[\"a\",1]" ), Json.parse( "[\"a\",2]" ), Json.parse( "[\"b\",4]" ) ), 1, 0 ) );
    assertNull( InlineTotals.summarize( List.of( Json.parse( "\"x\"" ) ), "SUM" ) );
  }

  @Test
  void aTableWithoutSummariesOrSmallChartsHasNoTotalRows() throws Exception {
    RestrictedReports reports = new RestrictedReports( false );
    String plain = TABLE.replace( "\"summary\":\"SUM\"", "\"summary\":\"NONE\"" ).replace( ",\"sparkline\":{\"type\":\"bar\"}", "" )
      .replace( "\"summary\":\"COUNT_DISTINCT\"", "\"summary\":\"NONE\"" );
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( plain, "" ), org.pentaho.studio.render.StudioParams.none(), reports );
    assertTrue( t.rows.stream().allMatch( r -> r.kind == TableData.RowKind.DATA ) );
    assertEquals( 1, reports.ran.size() );
  }
}
