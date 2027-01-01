/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Brand themes (CWBA-166): an administrator's palettes, typography and logo, which any dashboard can use instead of the
 * built-in light, dark, slate and ocean themes. A dashboard stores the theme's id in {@code theme}. Kept in an
 * administrator's settings file ({@link LoadTimeQueries#adminFile}); every theme is checked here before it is stored,
 * so what the page and the PDF read is always plain colours, a font from a fixed list and a PNG or JPEG logo.
 *
 * <p>A theme: {@code {id, name, dark?, font?, logo?, colors: {accent, accentHover?, accentSoft?, bg?, surface?, fg?,
 * fgMuted?, border?}, chart?: [colour…]}}. Colours are {@code #rrggbb}.</p>
 */
final class BrandThemes {
  private static final Log LOG = LogFactory.getLog( BrandThemes.class );
  static final LoadTimeQueries.Store SETTINGS = LoadTimeQueries.adminFile( "dashboard-themes.json", "Studio Dashboards brand themes" );

  static final int MAX_THEMES = 20;
  static final int MAX_LOGO_BYTES = 150 * 1024;
  static final List<String> COLOR_KEYS = List.of( "accent", "accentHover", "accentSoft", "bg", "surface", "fg", "fgMuted", "border" );
  /** Fonts the page has or every browser and the PDF can stand in for: no font is downloaded from anywhere. */
  static final List<String> FONTS = List.of( "Plus Jakarta Sans", "system-ui", "Arial", "Helvetica", "Verdana", "Georgia", "Times New Roman", "Courier New" );
  /** The built-in themes' accents, for the PDF; their ids can't be taken by a brand theme. */
  static final Map<String, String> BUILT_IN = Map.of( "light", "#3451d1", "dark", "#3451d1", "slate", "#475569", "ocean", "#0e7490" );
  /**
   * CWBA-1492: the theme made from the server's published brand (the page reads GET /api/helix/brand, the PDF platform
   * core's PublishedBrand). Its id can't be taken by a brand theme.
   */
  static final String COMPANY = "company";

  private static final Pattern ID = Pattern.compile( "[a-z0-9][a-z0-9-]{0,39}" );
  private static final Pattern HEX = Pattern.compile( "#[0-9a-fA-F]{6}" );
  private static final Pattern LOGO = Pattern.compile( "data:image/(png|jpeg);base64,([A-Za-z0-9+/=]+)" );
  private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G' };

  private BrandThemes() {
  }

  /** The stored themes, or none when the file is missing, unreadable, or not written by an administrator. */
  static ArrayNode read( LoadTimeQueries.Store store ) {
    try {
      if ( store.trusted() ) {
        String json = store.read();
        if ( json != null && !json.isBlank() ) {
          return clean( Json.parse( json ).path( "themes" ) );
        }
      }
    } catch ( Exception | LinkageError e ) { // LinkageError: outside a running server (tests)
      LOG.warn( "Brand themes: couldn't read them", e );
    }
    return Json.MAPPER.createArrayNode();
  }

  /** The themes as they may be stored; throws {@link Json.BadRequest} naming the first problem. */
  static ArrayNode clean( JsonNode in ) {
    ArrayNode out = Json.MAPPER.createArrayNode();
    if ( in == null || in.isMissingNode() || in.isNull() ) {
      return out;
    }
    if ( !in.isArray() || in.size() > MAX_THEMES ) {
      throw new Json.BadRequest( "Themes must be a list of at most " + MAX_THEMES );
    }
    Set<String> ids = new HashSet<>();
    for ( JsonNode t : in ) {
      String id = Json.text( t, "id", "" );
      if ( !ID.matcher( id ).matches() || BUILT_IN.containsKey( id ) || COMPANY.equals( id ) || !ids.add( id ) ) {
        throw new Json.BadRequest( "Theme id “" + id + "” must be new, lower case letters, digits and dashes" );
      }
      String name = Json.text( t, "name", "" ).strip();
      if ( name.isEmpty() || name.length() > 60 || name.chars().anyMatch( Character::isISOControl ) ) {
        throw new Json.BadRequest( "Theme “" + id + "” needs a name of at most 60 characters" );
      }
      ObjectNode theme = out.addObject();
      theme.put( "id", id );
      theme.put( "name", name );
      if ( t.path( "dark" ).asBoolean( false ) ) {
        theme.put( "dark", true );
      }
      ObjectNode colors = theme.putObject( "colors" );
      for ( String k : COLOR_KEYS ) {
        String c = Json.text( t.path( "colors" ), k, "" );
        if ( c.isEmpty() && !k.equals( "accent" ) ) {
          continue;
        }
        if ( !HEX.matcher( c ).matches() ) {
          throw new Json.BadRequest( "Theme “" + name + "”: " + k + " must be a colour like #1a2b3c" );
        }
        colors.put( k, c.toLowerCase( java.util.Locale.ROOT ) );
      }
      JsonNode chart = t.path( "chart" );
      if ( chart.isArray() && chart.size() > 0 ) {
        if ( chart.size() > 12 ) {
          throw new Json.BadRequest( "Theme “" + name + "”: at most 12 chart colours" );
        }
        ArrayNode series = theme.putArray( "chart" );
        for ( JsonNode c : chart ) {
          if ( !HEX.matcher( c.asText( "" ) ).matches() ) {
            throw new Json.BadRequest( "Theme “" + name + "”: chart colours must be like #1a2b3c" );
          }
          series.add( c.asText().toLowerCase( java.util.Locale.ROOT ) );
        }
      }
      String font = Json.text( t, "font", "" );
      if ( !font.isEmpty() ) {
        if ( !FONTS.contains( font ) ) {
          throw new Json.BadRequest( "Theme “" + name + "”: choose one of the listed fonts" );
        }
        theme.put( "font", font );
      }
      String logo = Json.text( t, "logo", "" );
      if ( !logo.isEmpty() ) {
        logoBytes( logo, name );
        theme.put( "logo", logo );
      }
    }
    return out;
  }

  /** A logo's image: a PNG or JPEG data address of at most {@link #MAX_LOGO_BYTES}, whose bytes are what it says. */
  static byte[] logoBytes( String logo, String name ) {
    var m = LOGO.matcher( logo );
    if ( !m.matches() ) {
      throw new Json.BadRequest( "Theme “" + name + "”: the logo must be a PNG or JPEG image" );
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode( m.group( 2 ) );
    } catch ( IllegalArgumentException e ) {
      throw new Json.BadRequest( "Theme “" + name + "”: the logo isn't a readable image" );
    }
    if ( bytes.length > MAX_LOGO_BYTES ) {
      throw new Json.BadRequest( "Theme “" + name + "”: the logo must be at most " + MAX_LOGO_BYTES / 1024 + " KB" );
    }
    boolean png = bytes.length > 4 && bytes[ 0 ] == PNG[ 0 ] && bytes[ 1 ] == PNG[ 1 ] && bytes[ 2 ] == PNG[ 2 ] && bytes[ 3 ] == PNG[ 3 ];
    boolean jpeg = bytes.length > 3 && ( bytes[ 0 ] & 0xff ) == 0xff && ( bytes[ 1 ] & 0xff ) == 0xd8;
    if ( m.group( 1 ).equals( "png" ) ? !png : !jpeg ) {
      throw new Json.BadRequest( "Theme “" + name + "”: the logo isn't the image it says it is" );
    }
    return bytes;
  }

  /** What the PDF takes from a dashboard's theme. */
  record Pdf( Color accent, boolean serif, byte[] logo, String name, List<Color> chart ) {
    static final Pdf DEFAULT = new Pdf( color( BUILT_IN.get( "light" ) ), false, null, "light", List.of() );
  }

  /** The dashboard's theme for the PDF: a brand theme from the list, a built-in one, or the light theme. */
  static Pdf forPdf( String id, ArrayNode themes ) {
    if ( id == null ) {
      return Pdf.DEFAULT;
    }
    if ( BUILT_IN.containsKey( id ) ) {
      return new Pdf( color( BUILT_IN.get( id ) ), false, null, id, List.of() );
    }
    if ( COMPANY.equals( id ) ) {
      return companyPdf();
    }
    for ( JsonNode t : themes ) {
      if ( id.equals( t.path( "id" ).asText() ) ) {
        String font = Json.text( t, "font", "" );
        byte[] logo = null;
        if ( t.has( "logo" ) ) {
          try {
            logo = logoBytes( t.path( "logo" ).asText(), id );
          } catch ( Json.BadRequest e ) {
            LOG.warn( "Brand theme " + id + ": " + e.getMessage() );
          }
        }
        // its chart series colours (CWBA-796), checked again: the file may have been edited by hand
        List<Color> chart = new ArrayList<>();
        for ( JsonNode c : t.path( "chart" ) ) {
          if ( chart.size() < 12 && HEX.matcher( c.asText( "" ) ).matches() ) {
            chart.add( color( c.asText() ) );
          }
        }
        return new Pdf( color( t.path( "colors" ).path( "accent" ).asText( BUILT_IN.get( "light" ) ) ),
          font.equals( "Georgia" ) || font.equals( "Times New Roman" ), logo, id, List.copyOf( chart ) );
      }
    }
    return Pdf.DEFAULT; // a theme that was taken away: as the page shows it
  }

  /**
   * CWBA-1492: the Company theme for the PDF, from the server's published brand: its accent, chart colours, whether its
   * font is a serif, and its word mark (else its mark). The light theme, as the page shows it, when the server has no
   * brand, can't read it, or is older than PublishedBrand (platform core, CWBA-1509).
   */
  static Pdf companyPdf() {
    try {
      var brand = com.crosswalkdata.platform.brand.PublishedBrand.current();
      if ( brand.isDefault() ) {
        return Pdf.DEFAULT;
      }
      String font = brand.font();
      var logo = brand.wordmark() != null ? brand.wordmark() : brand.mark();
      List<Color> chart = new ArrayList<>();
      for ( String c : brand.chart() ) {
        chart.add( color( c ) );
      }
      return new Pdf( color( brand.color( "accent" ) ), "Georgia".equals( font ) || "Times New Roman".equals( font ),
        logo == null ? null : logo.bytes(), COMPANY, List.copyOf( chart ) );
    } catch ( RuntimeException | LinkageError e ) { // LinkageError: a server without PublishedBrand
      LOG.warn( "The Company theme's brand can't be read, so the PDF uses the light theme: " + e );
      return Pdf.DEFAULT;
    }
  }

  static Color color( String hex ) {
    return Color.decode( hex );
  }

  /** The themes' ids and names, for log lines. */
  static List<String> ids( ArrayNode themes ) {
    List<String> out = new ArrayList<>();
    themes.forEach( t -> out.add( t.path( "id" ).asText() ) );
    return out;
  }
}
