package org.pentaho.studio.dashboards;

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
}
