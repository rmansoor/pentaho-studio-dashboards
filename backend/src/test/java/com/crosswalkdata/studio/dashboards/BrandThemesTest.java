/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.lowagie.text.pdf.PdfDictionary;
import com.lowagie.text.pdf.PdfName;
import com.lowagie.text.pdf.PdfReader;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Brand themes (CWBA-166): what may be stored, who may store it, and what the PDF takes from it. */
class BrandThemesTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  static String png() throws Exception {
    BufferedImage img = new BufferedImage( 40, 12, BufferedImage.TYPE_INT_RGB );
    img.setRGB( 1, 1, Color.ORANGE.getRGB() );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write( img, "png", out );
    return "data:image/png;base64," + Base64.getEncoder().encodeToString( out.toByteArray() );
  }

  private static String theme( String extra ) {
    return "{\"id\":\"acme\",\"name\":\"Acme\",\"colors\":{\"accent\":\"#0E7490\",\"bg\":\"#ffffff\"}" + extra + "}";
  }

  private static ArrayNode clean( String themes ) {
    return BrandThemes.clean( Json.parse( "{\"t\":" + themes + "}" ).path( "t" ) );
  }

  @Test
  void aThemeIsKeptAsPlainColoursAFontFromTheListAndALogo() throws Exception {
    String logo = png();
    ArrayNode out = clean( "[" + theme( ",\"font\":\"Georgia\",\"dark\":true,\"chart\":[\"#112233\"],\"logo\":\"" + logo + "\",\"script\":\"x\"" ) + "]" );
    JsonNode t = out.get( 0 );
    assertEquals( "#0e7490", t.path( "colors" ).path( "accent" ).asText() );
    assertEquals( "Georgia", t.path( "font" ).asText() );
    assertTrue( t.path( "dark" ).asBoolean() );
    assertEquals( logo, t.path( "logo" ).asText() );
    assertFalse( t.has( "script" ) );
    assertEquals( 0, clean( "null" ).size() );
  }

  /** CWBA-1492: "company" is the theme made from the server's brand; an administrator's theme can't take its id. */
  @Test
  void theCompanyIdIsReserved() {
    Json.BadRequest e = assertThrows( Json.BadRequest.class, () -> clean( "[" + theme( "" ).replace( "acme", "company" ) + "]" ) );
    assertTrue( e.getMessage().contains( "must be new" ), e.getMessage() );
  }

  /** CWBA-1492: a Company dashboard's PDF takes the server's published brand (platform core's PublishedBrand). */
  @Test
  void theCompanyPdfIsTheServersBrand() throws Exception {
    byte[] png = pngBytes();
    try {
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( () -> com.crosswalkdata.platform.brand.PublishedBrand.of(
        "Acme Analytics", "Acme", Map.of( "accent", "#0b6e4f" ), List.of( "#0b6e4f", "#e07a5f" ), "Georgia",
        com.crosswalkdata.platform.brand.PublishedBrand.Logo.of( png ), null ) );
      BrandThemes.Pdf pdf = BrandThemes.forPdf( "company", Json.MAPPER.createArrayNode() );
      assertEquals( new Color( 0x0b, 0x6e, 0x4f ), pdf.accent() );
      assertTrue( pdf.serif() );
      assertEquals( "company", pdf.name() );
      assertEquals( List.of( new Color( 0x0b, 0x6e, 0x4f ), new Color( 0xe0, 0x7a, 0x5f ) ), pdf.chart() );
      org.junit.jupiter.api.Assertions.assertArrayEquals( png, pdf.logo() );

      // the mark when there is no word mark; no logo, a sans font
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( () -> com.crosswalkdata.platform.brand.PublishedBrand.of(
        "Acme Analytics", "Acme", Map.of( "accent", "#0b6e4f" ), List.of(), null, null, com.crosswalkdata.platform.brand.PublishedBrand.Logo.of( png ) ) );
      org.junit.jupiter.api.Assertions.assertArrayEquals( png, BrandThemes.forPdf( "company", Json.MAPPER.createArrayNode() ).logo() );
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( () -> com.crosswalkdata.platform.brand.PublishedBrand.of(
        "Acme Analytics", "Acme", Map.of( "accent", "#0b6e4f" ), List.of(), "Arial", null, null ) );
      BrandThemes.Pdf plain = BrandThemes.forPdf( "company", Json.MAPPER.createArrayNode() );
      assertNull( plain.logo() );
      assertFalse( plain.serif() );

      // the PDF of a Company dashboard carries the brand's logo; without a brand it has none
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( () -> com.crosswalkdata.platform.brand.PublishedBrand.of(
        "Acme Analytics", "Acme", Map.of( "accent", "#0b6e4f" ), List.of(), null, com.crosswalkdata.platform.brand.PublishedBrand.Logo.of( png ), null ) );
      JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Company\",\"theme\":\"company\",\"rowHeight\":40,\"parameters\":[],"
        + "\"pages\":[{\"id\":\"p1\",\"title\":\"Page 1\",\"layouts\":{\"lg\":[{\"i\":\"t\",\"x\":0,\"y\":0,\"w\":12,\"h\":2}]}}],"
        + "\"widgets\":[{\"id\":\"t\",\"type\":\"text\",\"title\":\"Intro\",\"showTitle\":false,\"text\":\"Hello\"}]}" );
      DashboardRenderer r = new DashboardRenderer( ( file, params ) -> null, path -> null );
      r.brandThemes = () -> Json.MAPPER.createArrayNode();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      r.pdf( dash, StudioParams.none(), out );
      PdfDictionary branded = new PdfReader( out.toByteArray() ).getPageN( 1 ).getAsDict( PdfName.RESOURCES );
      assertTrue( branded.getAsDict( PdfName.XOBJECT ) != null && branded.getAsDict( PdfName.XOBJECT ).size() == 1, "the brand's logo" );

      // the Helix default, or a provider that fails: the light theme, as the page shows it without a brand
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( com.crosswalkdata.platform.brand.PublishedBrand::helix );
      assertEquals( BrandThemes.Pdf.DEFAULT, BrandThemes.forPdf( "company", Json.MAPPER.createArrayNode() ) );
      out.reset();
      r.pdf( dash, StudioParams.none(), out );
      assertNull( new PdfReader( out.toByteArray() ).getPageN( 1 ).getAsDict( PdfName.RESOURCES ).getAsDict( PdfName.XOBJECT ) );
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( () -> {
        throw new IllegalStateException( "unreadable" );
      } );
      assertEquals( BrandThemes.Pdf.DEFAULT, BrandThemes.forPdf( "company", Json.MAPPER.createArrayNode() ) );
    } finally {
      com.crosswalkdata.platform.brand.PublishedBrand.setProvider( null );
    }
  }

  private static byte[] pngBytes() throws Exception {
    BufferedImage img = new BufferedImage( 4, 2, BufferedImage.TYPE_INT_RGB );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write( img, "png", out );
    return out.toByteArray();
  }

  @Test
  void anythingElseIsRefusedWithTheReason() {
    Map<String, String> bad = Map.of(
      "[" + theme( "" ).replace( "acme", "light" ) + "]", "must be new",
      "[" + theme( "" ) + "," + theme( "" ) + "]", "must be new",
      "[" + theme( "" ).replace( "\"acme\"", "\"Acme Corp\"" ) + "]", "lower case",
      "[" + theme( "" ).replace( "#0E7490", "red;background:url(x)" ) + "]", "accent must be a colour",
      "[" + theme( ",\"font\":\"Comic Sans; src:url(x)\"" ) + "]", "listed fonts",
      "[" + theme( ",\"logo\":\"data:image/svg+xml;base64,PHN2Zz4=\"" ) + "]", "PNG or JPEG",
      "[" + theme( ",\"logo\":\"data:image/png;base64,PHN2Zz4=\"" ) + "]", "isn't the image it says",
      "[" + theme( ",\"chart\":[\"blue\"]" ) + "]", "chart colours",
      "[{\"id\":\"x\",\"name\":\"\",\"colors\":{\"accent\":\"#000000\"}}]", "needs a name" );
    bad.forEach( ( json, why ) -> {
      Json.BadRequest e = assertThrows( Json.BadRequest.class, () -> clean( json ), json );
      assertTrue( e.getMessage().contains( why ), e.getMessage() );
    } );
  }

  @Test
  void onlyAdministratorsSaveAndEveryoneReadsWhatAnAdministratorWrote() {
    WidgetAssistantTest.MemoryStore store = new WidgetAssistantTest.MemoryStore();
    BrandThemesResource suzy = new BrandThemesResource( store, () -> false, () -> "suzy" );
    BrandThemesResource admin = new BrandThemesResource( store, () -> true, () -> "admin" );
    assertEquals( 403, suzy.save( "{\"themes\":[" + theme( "" ) + "]}", false ).status );
    assertNull( store.json );
    assertEquals( 400, admin.save( "{\"themes\":[" + theme( ",\"font\":\"x\"" ) + "]}", true ).status );
    assertEquals( 200, admin.save( "{\"themes\":[" + theme( "" ) + "]}", true ).status );
    @SuppressWarnings( "unchecked" )
    Map<String, Object> seen = (Map<String, Object>) suzy.list( false ).body;
    assertEquals( "acme", ( (ArrayNode) seen.get( "themes" ) ).get( 0 ).path( "id" ).asText() );
    assertEquals( false, seen.get( "admin" ) );
    // a file someone else could have written isn't used
    store.trusted = false;
    assertEquals( 0, BrandThemes.read( store ).size() );
    // nor one that was changed by hand into something not allowed
    store.trusted = true;
    store.json = "{\"themes\":[" + theme( ",\"font\":\"x\"" ) + "]}";
    assertEquals( 0, BrandThemes.read( store ).size() );
  }

  @Test
  void thePdfUsesTheBrandThemesAccentFontAndLogo() throws Exception {
    ArrayNode themes = clean( "[" + theme( ",\"font\":\"Times New Roman\",\"logo\":\"" + png() + "\"" ) + "]" );
    BrandThemes.Pdf brand = BrandThemes.forPdf( "acme", themes );
    assertEquals( new Color( 0x0e, 0x74, 0x90 ), brand.accent() );
    assertTrue( brand.serif() );
    assertTrue( brand.logo().length > 0 );
    assertEquals( new Color( 0x47, 0x55, 0x69 ), BrandThemes.forPdf( "slate", themes ).accent() );
    // a theme that was taken away prints as the light one
    assertEquals( BrandThemes.Pdf.DEFAULT, BrandThemes.forPdf( "gone", themes ) );

    JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Branded\",\"theme\":\"acme\",\"rowHeight\":40,\"parameters\":[],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"Page 1\",\"layouts\":{\"lg\":[{\"i\":\"t\",\"x\":0,\"y\":0,\"w\":12,\"h\":2}]}}],"
      + "\"widgets\":[{\"id\":\"t\",\"type\":\"text\",\"title\":\"Intro\",\"showTitle\":false,\"text\":\"Hello\"}]}" );
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> null, path -> null );
    r.brandThemes = () -> themes;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    PdfReader pdf = new PdfReader( out.toByteArray() );
    assertTrue( new com.lowagie.text.pdf.parser.PdfTextExtractor( pdf ).getTextFromPage( 1 ).contains( "Branded" ) );
    PdfDictionary resources = pdf.getPageN( 1 ).getAsDict( PdfName.RESOURCES );
    PdfDictionary images = resources.getAsDict( PdfName.XOBJECT );
    assertTrue( images != null && images.size() == 1, "the logo is on the first page" );
    // the same dashboard without a brand theme has no logo
    r.brandThemes = () -> Json.MAPPER.createArrayNode();
    out.reset();
    r.pdf( dash, StudioParams.none(), out );
    PdfDictionary plain = new PdfReader( out.toByteArray() ).getPageN( 1 ).getAsDict( PdfName.RESOURCES );
    assertNull( plain.getAsDict( PdfName.XOBJECT ) );
  }

  /** CWBA-796: the dashboard's charts in the PDF take the brand theme's chart colours, unless the dashboard picks a palette. */
  @Test
  void chartsInThePdfTakeTheBrandThemesChartColours() throws Exception {
    ArrayNode themes = clean( "[" + theme( ",\"chart\":[\"#C71585\",\"#00ced1\"]" ) + "]" );
    List<Color> brand = List.of( new Color( 0xC7, 0x15, 0x85 ), new Color( 0x00, 0xCE, 0xD1 ) );
    assertEquals( brand, BrandThemes.forPdf( "acme", themes ).chart() );
    assertEquals( List.of(), BrandThemes.forPdf( "dark", themes ).chart() );

    List<TableData> drawn = new ArrayList<>();
    DashboardRenderer r = new DashboardRenderer( ( file, params ) -> {
      TableData t = new TableData();
      t.view = "column";
      t.labelColumns = 1;
      t.headers.addAll( List.of( "Region", "Sales" ) );
      t.numeric.addAll( List.of( false, true ) );
      t.addRow( TableData.RowKind.DATA, List.of( "East", "50" ), new ArrayList<>( List.of( "East", 50d ) ) );
      t.addRow( TableData.RowKind.DATA, List.of( "West", "80" ), new ArrayList<>( List.of( "West", 80d ) ) );
      drawn.add( t );
      return t;
    }, path -> Json.parse( "{\"kind\":\"analysis\",\"view\":\"column\",\"measures\":[]}" ) );
    r.brandThemes = () -> themes;
    for ( String palette : List.of( "", ",\"palette\":\"colorblind\"" ) ) {
      JsonNode dash = Json.parse( "{\"kind\":\"dashboard\",\"version\":2,\"title\":\"Branded\",\"theme\":\"acme\",\"rowHeight\":40,\"parameters\":[]" + palette + ","
        + "\"pages\":[{\"id\":\"p1\",\"title\":\"Page 1\",\"layouts\":{\"lg\":[{\"i\":\"c\",\"x\":0,\"y\":0,\"w\":12,\"h\":6}]}}],"
        + "\"widgets\":[{\"id\":\"c\",\"type\":\"analysis\",\"title\":\"Sales\",\"path\":\"/public/Sales.xanalyzer\"}]}" );
      r.pdf( dash, StudioParams.none(), new ByteArrayOutputStream() );
    }
    assertEquals( 2, drawn.size() );
    assertEquals( brand, drawn.get( 0 ).colors );
    // the chart is drawn in them
    assertEquals( org.pentaho.studio.render.PdfCharts.hex( brand.get( 0 ) ), org.pentaho.studio.render.PdfCharts.input( drawn.get( 0 ), null, null, null, null, 400, 240 ).path( "options" ).path( "colors" ).get( 0 ).asText() );
    // a palette the dashboard picks wins: Okabe–Ito
    assertEquals( new Color( 0x0072B2 ), drawn.get( 1 ).colors.get( 0 ) );
  }
}
