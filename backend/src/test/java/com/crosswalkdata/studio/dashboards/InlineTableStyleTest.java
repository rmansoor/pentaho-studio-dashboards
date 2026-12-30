/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.lowagie.text.Document;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-351: a table built in the dashboard looks in its PDF as it does on screen. */
class InlineTableStyleTest {

  /** Numbers compared by value: the browser writes a bar's length 1 as an integer, Java as 1.0. */
  private static final Comparator<JsonNode> BY_VALUE = ( a, b ) -> a.isNumber() && b.isNumber()
    ? Double.compare( a.asDouble(), b.asDouble() ) : a.equals( b ) ? 0 : 1;

  static JsonNode golden() throws Exception {
    try ( InputStream in = InlineTableStyleTest.class.getResourceAsStream( "/inline-table-golden.json" ) ) {
      return Json.parse( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    }
  }

  @Test
  void theServerFormatsAndStylesCellsAsTheBrowserDoes() throws Exception {
    // the same file the frontend checks against the browser's own code (inlineTableGolden.test.ts)
    for ( JsonNode c : golden().path( "cases" ) ) {
      String name = c.path( "name" ).asText();
      JsonNode spec = c.path( "spec" );
      List<JsonNode> columns = new ArrayList<>();
      spec.path( "groups" ).forEach( columns::add );
      spec.path( "columns" ).forEach( columns::add );
      List<JsonNode> rows = new ArrayList<>();
      c.path( "rows" ).forEach( rows::add );

      ArrayNode text = Json.MAPPER.createArrayNode();
      for ( JsonNode r : rows ) {
        ArrayNode line = text.addArray();
        for ( int j = 0; j < columns.size(); j++ ) {
          JsonNode col = columns.get( j );
          JsonNode format = j < spec.path( "groups" ).size() ? null : col.path( "format" ).isObject() ? col.path( "format" ) : null;
          line.add( InlineTableStyle.text( r.path( j ), col.path( "dataType" ).asText(), format ) );
        }
      }
      assertEquals( c.path( "expected" ).path( "text" ), text, name );

      Map<String, Object> effects = new TreeMap<>();
      InlineTableStyle.evaluate( spec, rows ).forEach( ( k, e ) -> effects.put( k, e.toMap() ) );
      JsonNode actual = Json.MAPPER.valueToTree( effects );
      JsonNode expected = c.path( "expected" ).path( "effects" );
      assertEquals( fieldNames( expected ), fieldNames( actual ), name + ": the same cells" );
      expected.fieldNames().forEachRemaining( k -> assertTrue( expected.get( k ).equals( BY_VALUE, actual.get( k ) ),
        name + " " + k + ": expected " + expected.get( k ) + ", got " + actual.get( k ) ) );
    }
  }

  private static List<String> fieldNames( JsonNode o ) {
    List<String> out = new ArrayList<>();
    o.fieldNames().forEachRemaining( out::add );
    out.sort( null );
    return out;
  }

  @Test
  void datesWithoutAFormatAreWrittenAsEnUsWritesThem() {
    assertEquals( "12/9/2026", InlineTableStyle.text( Json.parse( "\"2026-12-09T00:00:00\"" ), "DATE", null ) );
    assertEquals( "December 9, 2026", InlineTableStyle.text( Json.parse( "\"2026-12-09\"" ), "DATE", Json.parse( "{\"date\":\"long\"}" ) ) );
    assertEquals( "2026-12-09", InlineTableStyle.text( Json.parse( "\"2026-12-09\"" ), "STRING", null ), "not a date column: as it is" );
    assertEquals( "not a date", InlineTableStyle.text( Json.parse( "\"not a date\"" ), "DATE", null ) );
  }

  @Test
  void coloursAreHexOrIgnored() {
    assertEquals( List.of( 255, 0, 170 ), List.of( InlineTableStyle.rgb( "#f0a" )[0], InlineTableStyle.rgb( "#f0a" )[1], InlineTableStyle.rgb( "#f0a" )[2] ) );
    assertNull( InlineTableStyle.rgb( "red" ) );
    assertNull( InlineTableStyle.rgb( "rgb(1,2,3)" ) );
    assertEquals( "#808080", InlineTableStyle.mix( "#ffffff", "#000000", 0.498 ) ); // 255 - 127.0 = 128.0
    assertEquals( "#d5e5ce", InlineTableStyle.mix( "#fde0dc", "#c8e6c9", 0.75 ) ); // as rules.ts (golden case 3)
  }

  // ---------------------------------------------------------------- the dashboard's table, through the PDF

  static final String STYLED = "{\"kind\":\"report\",\"spec\":{\"kind\":\"report\",\"domain\":\"sales.xmi\",\"model\":\"M\",\"groups\":[],\"filters\":[],"
    + "\"columns\":[{\"column\":\"REGION\",\"caption\":\"Region\",\"aggregation\":\"NONE\",\"style\":{\"bold\":true,\"color\":\"#333333\"}},"
    + "{\"column\":\"AMOUNT\",\"caption\":\"Amount\",\"aggregation\":\"SUM\",\"format\":{\"category\":\"currency\",\"decimals\":2},"
    + "\"rules\":[{\"id\":\"r\",\"kind\":\"value\",\"op\":\"GTE\",\"values\":[2],\"style\":{\"color\":\"#c62828\",\"background\":\"#fff3e0\"}},"
    + "{\"id\":\"b\",\"kind\":\"bar\",\"bar\":{\"color\":\"#a8dbb5\"}},{\"id\":\"i\",\"kind\":\"icons\",\"icons\":\"arrows\"}]}],"
    + "\"options\":{\"distinct\":false,\"rowLimit\":100}}}";

  @Test
  void aBuiltTableKeepsItsFormatsStylesAndRules() throws Exception {
    BuilderResourceTest.FakeReports reports = new BuilderResourceTest.FakeReports(); // rows R0..R2 with 0, 1, 2
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( STYLED, "" ), StudioParams.none(), reports );
    assertEquals( List.of( "R0", "$0.00" ), t.rows.get( 0 ).cells );
    assertEquals( List.of( "R2", "$2.00" ), t.rows.get( 2 ).cells );
    assertEquals( 2.0, t.rows.get( 2 ).raw.get( 1 ), "CSV still gets the number" );
    assertEquals( "#333333", t.styles.get( 0 ).path( "color" ).asText() );
    InlineTableStyle.Effect top = t.effects.get( "2:1" );
    assertEquals( "#c62828", top.color() );
    assertEquals( "#fff3e0", top.background() );
    assertEquals( 1.0, top.barLength() );
    assertEquals( "▲", top.icon() );
    assertEquals( 0.04, t.effects.get( "0:1" ).barLength(), "at least a sliver" );
    assertNull( t.effects.get( "0:0" ), "no rules on the region column" );
  }

  @Test
  void thePdfCellsCarryTheStylesAndDrawBarsAndIcons() throws Exception {
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( STYLED, "" ), StudioParams.none(), new BuilderResourceTest.FakeReports() );
    PdfPCell region = InlineTablePdf.cell( t, 0, 0, t.rows.get( 0 ), 7 );
    assertEquals( new Color( 0x33, 0x33, 0x33 ), region.getPhrase().getFont().getColor(), "the column's own colour" );
    assertEquals( "Helvetica-Bold", region.getPhrase().getFont().getBaseFont().getPostscriptFontName(), "the column's own bold" );
    assertNull( region.getCellEvent() );

    PdfPCell amount = InlineTablePdf.cell( t, 2, 1, t.rows.get( 2 ), 7 );
    assertEquals( "$2.00", amount.getPhrase().getContent() );
    assertEquals( new Color( 0xc6, 0x28, 0x28 ), amount.getPhrase().getFont().getColor(), "the rule's colour" );
    assertNull( amount.getBackgroundColor(), "a data bar takes the place of the background, as on screen" );
    InlineTablePdf.Marks marks = assertInstanceOf( InlineTablePdf.Marks.class, amount.getCellEvent() );
    assertEquals( 1.0, marks.bar );
    assertEquals( new Color( 0xa8, 0xdb, 0xb5 ), marks.barColor );
    assertEquals( "▲", marks.icon );
    assertTrue( amount.getPaddingLeft() > region.getPaddingLeft(), "room for the icon" );
    assertEquals( com.lowagie.text.Element.ALIGN_RIGHT, amount.getHorizontalAlignment() );
  }

  @Test
  void theTableRendersInAPdfWithItsFormattedValues() throws Exception {
    InlineTableData t = InlineWidgets.table( InlineWidgetsTest.widget( STYLED, "" ), StudioParams.none(), new BuilderResourceTest.FakeReports() );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Document doc = new Document();
    PdfWriter.getInstance( doc, out );
    doc.open();
    PdfPTable table = InlineTablePdf.table( t, 2, 7 );
    doc.add( table );
    doc.close();
    String text = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    assertTrue( text.contains( "$1.00" ), text );
    assertTrue( text.contains( "1 more row" ), "the cap is kept: " + text );
    assertTrue( !text.contains( "$2.00" ), text );
  }

  @Test
  void theDashboardPdfShowsABuiltTableAsFormatted() throws Exception {
    JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"title\":\"Sales\",\"rowHeight\":40,\"parameters\":[],\"widgets\":["
      + "{\"id\":\"w1\",\"type\":\"report\",\"title\":\"Orders\",\"showTitle\":true,\"x\":0,\"y\":0,\"w\":12,\"h\":6,\"query\":" + STYLED + "}]}" );
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> new TableData(), path -> null, src -> null,
      new BuilderResourceTest.FakeReports(), null );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    String text = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    assertTrue( text.contains( "$2.00" ) && text.contains( "$0.00" ), "the column's currency format: " + text );
  }
}
