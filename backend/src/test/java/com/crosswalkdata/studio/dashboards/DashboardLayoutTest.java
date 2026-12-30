/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardLayoutTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  private static String ids( DashboardLayout.Page page ) {
    return page.widgets.stream().map( p -> Json.text( p.widget, "id", "" ) ).collect( Collectors.joining( "," ) );
  }

  @Test
  void versionOneUsesWidgetPositionsInReadingOrder() {
    JsonNode v1 = Json.parse( "{\"kind\":\"dashboard\",\"version\":1,\"widgets\":["
      + "{\"id\":\"b\",\"x\":6,\"y\":0,\"w\":6,\"h\":4},{\"id\":\"c\",\"x\":0,\"y\":4,\"w\":12,\"h\":3},"
      + "{\"id\":\"a\",\"x\":0,\"y\":0,\"w\":6,\"h\":4}]}" );
    List<DashboardLayout.Page> pages = DashboardLayout.pages( v1 );
    assertEquals( 1, pages.size() );
    assertEquals( "a,b,c", ids( pages.get( 0 ) ) );
    assertEquals( 12, pages.get( 0 ).widgets.get( 2 ).w );
  }

  @Test
  void missingVersionMeansVersionOne() {
    JsonNode doc = Json.parse( "{\"kind\":\"dashboard\",\"widgets\":[{\"id\":\"a\",\"x\":0,\"y\":0,\"w\":4,\"h\":2}]}" );
    assertEquals( 4, DashboardLayout.pages( doc ).get( 0 ).widgets.get( 0 ).w );
  }

  @Test
  void versionTwoPlacesWidgetsFromPageLayouts() {
    JsonNode v2 = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,"
      + "\"widgets\":[{\"id\":\"a\"},{\"id\":\"b\"},{\"id\":\"c\"},{\"id\":\"d\"}],"
      + "\"pages\":["
      + "{\"id\":\"p1\",\"title\":\"Summary\",\"layouts\":{\"lg\":[{\"i\":\"b\",\"x\":6,\"y\":0,\"w\":6,\"h\":4},"
      + "{\"i\":\"a\",\"x\":0,\"y\":0,\"w\":6,\"h\":4},{\"i\":\"ghost\",\"x\":0,\"y\":9,\"w\":6,\"h\":4}]}},"
      + "{\"id\":\"p2\",\"title\":\"Detail\",\"layouts\":{\"lg\":[{\"i\":\"c\",\"x\":0,\"y\":0,\"w\":12,\"h\":8},"
      + "{\"i\":\"a\",\"x\":0,\"y\":8,\"w\":12,\"h\":8}]}}]}" );
    List<DashboardLayout.Page> pages = DashboardLayout.pages( v2 );
    assertEquals( 2, pages.size() );
    assertEquals( "Summary", pages.get( 0 ).title );
    // reading order; the unknown id is ignored; d (on no page) goes to the bottom of page 1
    assertEquals( "a,b,d", ids( pages.get( 0 ) ) );
    assertEquals( 4, pages.get( 0 ).widgets.get( 2 ).y );
    // a is already on page 1, so page 2 keeps only c
    assertEquals( "c", ids( pages.get( 1 ) ) );
  }

  @Test
  void versionTwoWithoutPagesPutsEverythingOnOnePage() {
    JsonNode v2 = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"widgets\":[{\"id\":\"a\"},{\"id\":\"b\"}],\"pages\":[]}" );
    List<DashboardLayout.Page> pages = DashboardLayout.pages( v2 );
    assertEquals( 1, pages.size() );
    assertEquals( "a,b", ids( pages.get( 0 ) ) );
  }

  @Test
  void refusesNewerFormats() {
    JsonNode v3 = Json.parse( "{\"kind\":\"dashboard\",\"version\":3,\"widgets\":[]}" );
    Json.BadRequest e = assertThrows( Json.BadRequest.class, () -> DashboardLayout.pages( v3 ) );
    assertTrue( e.getMessage().contains( "newer version" ) );
  }

  @Test
  void rendersEachVersionTwoPageOnItsOwnPdfPage() throws Exception {
    JsonNode v2 = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Two pages\",\"rowHeight\":40,"
      + "\"parameters\":[],"
      + "\"widgets\":[{\"id\":\"t1\",\"type\":\"text\",\"title\":\"One\",\"showTitle\":true,\"text\":\"# First\"},"
      + "{\"id\":\"t2\",\"type\":\"text\",\"title\":\"Two\",\"showTitle\":true,\"text\":\"# Second\"},"
      + "{\"id\":\"pr\",\"type\":\"prompt\",\"title\":\"Only a prompt\"}],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"Summary\",\"layouts\":{\"lg\":[{\"i\":\"t1\",\"x\":0,\"y\":0,\"w\":12,\"h\":3}]}},"
      + "{\"id\":\"p2\",\"title\":\"Detail\",\"layouts\":{\"lg\":[{\"i\":\"t2\",\"x\":0,\"y\":0,\"w\":12,\"h\":3}]}},"
      + "{\"id\":\"p3\",\"title\":\"Filters\",\"layouts\":{\"lg\":[{\"i\":\"pr\",\"x\":0,\"y\":0,\"w\":3,\"h\":3}]}}]}" );
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> new TableData(), path -> {
      throw new Json.BadRequest( "no files in this test" );
    } );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( v2, StudioParams.none(), out );
    String pdf = new String( out.toByteArray(), StandardCharsets.ISO_8859_1 );
    assertTrue( pdf.startsWith( "%PDF" ) );
    // Two pages: the prompt-only page prints nothing, so it is skipped
    Matcher m = Pattern.compile( "/Type\\s*/Page\\b" ).matcher( pdf );
    int pages = 0;
    while ( m.find() ) {
      pages++;
    }
    assertEquals( 2, pages );
  }

  private static final JsonNode PAGES3 = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Three pages\",\"rowHeight\":40,"
    + "\"parameters\":[],"
    + "\"widgets\":[{\"id\":\"s\",\"type\":\"section\",\"title\":\"Regional detail\",\"showTitle\":true,\"collapsed\":true},"
    + "{\"id\":\"c\",\"type\":\"container\",\"title\":\"By view\",\"showTitle\":true,\"container\":{\"style\":\"tabs\",\"tabs\":["
    + "{\"id\":\"a\",\"title\":\"Notes tab\",\"layout\":[{\"i\":\"t2\",\"x\":0,\"y\":0,\"w\":12,\"h\":3},{\"i\":\"s\",\"x\":0,\"y\":3,\"w\":12,\"h\":1}]},"
    + "{\"id\":\"b\",\"title\":\"More tab\",\"layout\":[{\"i\":\"t3\",\"x\":0,\"y\":0,\"w\":6,\"h\":3},{\"i\":\"t2\",\"x\":6,\"y\":0,\"w\":6,\"h\":3}]}]}},"
    + "{\"id\":\"t1\",\"type\":\"text\",\"title\":\"One\",\"showTitle\":false,\"text\":\"# First page text\"},"
    + "{\"id\":\"t2\",\"type\":\"text\",\"title\":\"Two\",\"showTitle\":false,\"text\":\"Inside the first tab\"},"
    + "{\"id\":\"t3\",\"type\":\"text\",\"title\":\"Three\",\"showTitle\":false,\"text\":\"Inside the second tab\"}],"
    + "\"pages\":[{\"id\":\"p1\",\"title\":\"Summary\",\"layouts\":{\"lg\":[{\"i\":\"t1\",\"x\":0,\"y\":0,\"w\":12,\"h\":3}]}},"
    + "{\"id\":\"p2\",\"title\":\"Regions\",\"layouts\":{\"lg\":[{\"i\":\"s\",\"x\":0,\"y\":0,\"w\":12,\"h\":1},{\"i\":\"c\",\"x\":0,\"y\":1,\"w\":12,\"h\":8}]}},"
    + "{\"id\":\"p3\",\"title\":\"Appendix\",\"layouts\":{\"lg\":[]}}]}" );

  @Test
  void containersHoldTheirWidgetsOnceAndNeverSectionsOrThemselves() {
    List<DashboardLayout.Page> pages = DashboardLayout.pages( PAGES3 );
    // t2 and t3 are in the container: not dropped onto the first page
    assertEquals( "t1", ids( pages.get( 0 ) ) );
    assertEquals( "s,c", ids( pages.get( 1 ) ) );
    List<DashboardLayout.Tab> tabs = DashboardLayout.tabs( PAGES3, PAGES3.path( "widgets" ).get( 1 ) );
    assertEquals( "Notes tab", tabs.get( 0 ).title );
    // the section isn't held; t2 is held by the first tab only
    assertEquals( List.of( "t2" ), tabs.get( 0 ).widgets.stream().map( p -> Json.text( p.widget, "id", "" ) ).collect( Collectors.toList() ) );
    assertEquals( List.of( "t3" ), tabs.get( 1 ).widgets.stream().map( p -> Json.text( p.widget, "id", "" ) ).collect( Collectors.toList() ) );
  }

  @Test
  void aThreePageDashboardPrintsEveryPageWithSectionsAndContainers() throws Exception {
    // the empty third page prints nothing; give it a widget
    JsonNode dash = Json.parse( PAGES3.toString().replace( "\"layouts\":{\"lg\":[]}", "\"layouts\":{\"lg\":[{\"i\":\"t4\",\"x\":0,\"y\":0,\"w\":12,\"h\":3}]}" )
      .replace( "\"widgets\":[", "\"widgets\":[{\"id\":\"t4\",\"type\":\"text\",\"title\":\"Four\",\"showTitle\":false,\"text\":\"Third page text\"}," ) );
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> new TableData(), path -> {
      throw new Json.BadRequest( "no files in this test" );
    } );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader( out.toByteArray() );
    assertEquals( 3, reader.getNumberOfPages() );
    com.lowagie.text.pdf.parser.PdfTextExtractor text = new com.lowagie.text.pdf.parser.PdfTextExtractor( reader );
    assertTrue( text.getTextFromPage( 1 ).contains( "First page text" ) );
    String two = text.getTextFromPage( 2 );
    for ( String s : new String[] { "Regions", "Regional detail", "By view", "Notes tab", "Inside the first tab", "More tab", "Inside the second tab" } ) {
      assertTrue( two.contains( s ), s + " missing from: " + two );
    }
    assertTrue( text.getTextFromPage( 3 ).contains( "Third page text" ) );
  }

  @Test
  void aFilterBarPrintsNothingAndAPageWithOnlyABarIsSkipped() throws Exception {
    // CWBA-849: a container holding only filters (the starter's filter bar) has nothing to put on paper
    JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Bars\",\"rowHeight\":40,\"parameters\":[],"
      + "\"widgets\":[{\"id\":\"bar\",\"type\":\"container\",\"title\":\"Filter bar title\",\"showTitle\":true,\"container\":{\"style\":\"card\",\"tabs\":["
      + "{\"id\":\"a\",\"title\":\"Filters\",\"layout\":[{\"i\":\"f1\",\"x\":0,\"y\":0,\"w\":6,\"h\":1},{\"i\":\"f2\",\"x\":6,\"y\":0,\"w\":6,\"h\":1}]}]}},"
      + "{\"id\":\"bar2\",\"type\":\"container\",\"title\":\"Second bar\",\"showTitle\":true,\"container\":{\"style\":\"card\",\"tabs\":["
      + "{\"id\":\"b\",\"title\":\"Filters\",\"layout\":[{\"i\":\"f3\",\"x\":0,\"y\":0,\"w\":12,\"h\":1}]}]}},"
      + "{\"id\":\"f1\",\"type\":\"prompt\",\"title\":\"Years\",\"prompt\":{\"parameter\":\"y\",\"inline\":true}},"
      + "{\"id\":\"f2\",\"type\":\"prompt\",\"title\":\"Line\",\"prompt\":{\"parameter\":\"l\",\"inline\":true}},"
      + "{\"id\":\"f3\",\"type\":\"prompt\",\"title\":\"Region\",\"prompt\":{\"parameter\":\"r\",\"inline\":true}},"
      + "{\"id\":\"t1\",\"type\":\"text\",\"title\":\"One\",\"showTitle\":false,\"text\":\"Under the bar\"}],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"Overview\",\"layouts\":{\"lg\":[{\"i\":\"bar\",\"x\":0,\"y\":0,\"w\":12,\"h\":1},{\"i\":\"t1\",\"x\":0,\"y\":1,\"w\":12,\"h\":3}]}},"
      + "{\"id\":\"p2\",\"title\":\"Only filters\",\"layouts\":{\"lg\":[{\"i\":\"bar2\",\"x\":0,\"y\":0,\"w\":12,\"h\":1}]}}]}" );
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> new TableData(), path -> {
      throw new Json.BadRequest( "no files in this test" );
    } );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader( out.toByteArray() );
    assertEquals( 1, reader.getNumberOfPages() );
    String one = new com.lowagie.text.pdf.parser.PdfTextExtractor( reader ).getTextFromPage( 1 );
    assertTrue( one.contains( "Under the bar" ), one );
    assertTrue( !one.contains( "Filter bar title" ), one );
  }
}
