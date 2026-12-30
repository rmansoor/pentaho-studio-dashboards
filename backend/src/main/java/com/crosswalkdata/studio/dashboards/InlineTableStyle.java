/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * How a table built in the dashboard looks, for its PDF (CWBA-351): each cell's text by its column's number or date
 * format, and its conditional formatting (colour rules, colour scales, data bars, icons). It mirrors what the browser
 * shows, so a PDF looks like the screen: {@code formatValue} / {@code formatNumber} (studio-common lib/format.ts) and
 * {@code evaluateRules} (studio-common report/rules.ts). A golden file both test suites check keeps them the same
 * ({@code inline-table-golden.json}).
 *
 * <p>The browser formats in the reader's locale; a PDF has no reader yet, so numbers and dates are written as en-US
 * writes them.
 */
final class InlineTableStyle {
  private InlineTableStyle() {
  }

  /** A cell's conditional formatting; nulls (and false) mean "as the column is". */
  record Effect( String color, String background, boolean bold, boolean italic, String icon, Double barLength, String barColor ) {
    static final Effect NONE = new Effect( null, null, false, false, null, null, null );

    boolean isNone() {
      return equals( NONE );
    }

    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      if ( color != null ) {
        m.put( "color", color );
      }
      if ( background != null ) {
        m.put( "background", background );
      }
      if ( bold ) {
        m.put( "bold", true );
      }
      if ( italic ) {
        m.put( "italic", true );
      }
      if ( icon != null ) {
        m.put( "icon", icon );
      }
      if ( barLength != null ) {
        m.put( "bar", Map.of( "length", barLength, "color", barColor ) );
      }
      return m;
    }
  }

  // ---------------------------------------------------------------- text (formatValue)

  private static final Map<String, double[]> SCALE = Map.of( "none", new double[] { 1 }, "K", new double[] { 1e3 }, "M", new double[] { 1e6 }, "B", new double[] { 1e9 } );

  /** A cell's text, as the browser shows it: {@code formatValue(v, dataType, format)}. */
  static String text( JsonNode v, String dataType, JsonNode format ) {
    if ( v == null || v.isNull() || v.isMissingNode() ) {
      return "";
    }
    if ( v.isNumber() ) {
      return number( v.asDouble(), format );
    }
    if ( v.isBoolean() ) {
      return v.asBoolean() ? "Yes" : "No";
    }
    String s = v.asText();
    if ( "DATE".equals( dataType ) && s.matches( "^\\d{4}-\\d{2}-\\d{2}.*" ) ) {
      try {
        // the date as stored: the browser would show it in the reader's time zone, which a PDF doesn't have
        LocalDate d = LocalDate.parse( s.substring( 0, 10 ) );
        String style = format == null ? "" : Json.text( format, "date", "" );
        if ( "iso".equals( style ) ) {
          return s.substring( 0, 10 );
        }
        return d.format( "long".equals( style ) ? DateTimeFormatter.ofLocalizedDate( FormatStyle.LONG ).withLocale( Locale.US )
          : DateTimeFormatter.ofPattern( "M/d/yyyy", Locale.US ) );
      } catch ( RuntimeException e ) {
        return s;
      }
    }
    return s;
  }

  /** {@code formatNumber(v, f)} in en-US. */
  static String number( double v, JsonNode f ) {
    if ( Double.isNaN( v ) ) {
      return "";
    }
    String cat = f == null || f.isNull() || f.isMissingNode() ? "default" : Json.text( f, "category", "default" );
    if ( "default".equals( cat ) ) {
      boolean integer = !Double.isInfinite( v ) && v == Math.rint( v );
      return decimals( v, integer ? 0 : 0, integer ? 0 : 2 );
    }
    double[] scale = SCALE.getOrDefault( Json.text( f, "scale", "none" ), SCALE.get( "none" ) );
    String suffix = scale[0] == 1 ? "" : Json.text( f, "scale", "" );
    int d = Math.min( 10, Math.max( 0, f.path( "decimals" ).asInt( 0 ) ) );
    if ( "percent".equals( cat ) ) {
      return decimals( v * 100, d, d ) + "%";
    }
    String s = decimals( v / scale[0], d, d ) + suffix;
    if ( "currency".equals( cat ) ) {
      String sym = f.hasNonNull( "currencySymbol" ) ? f.get( "currencySymbol" ).asText() : "$";
      return v < 0 ? "-" + sym + s.replaceFirst( "-", "" ) : sym + s;
    }
    return s;
  }

  /** {@code toLocaleString('en-US', {minimumFractionDigits, maximumFractionDigits})}: grouped, rounded half away from zero. */
  private static String decimals( double v, int min, int max ) {
    BigDecimal b = BigDecimal.valueOf( v ).setScale( max, RoundingMode.HALF_UP );
    DecimalFormat df = new DecimalFormat( "#,##0", DecimalFormatSymbols.getInstance( Locale.US ) );
    df.setMinimumFractionDigits( min );
    df.setMaximumFractionDigits( max );
    df.setRoundingMode( RoundingMode.HALF_UP );
    String s = df.format( b );
    return "-0".equals( s ) ? "0" : s;
  }

  // ---------------------------------------------------------------- conditional formatting (evaluateRules)

  private static final int STEPS = 5;
  private static final String[] ICONS = { "▲", "►", "▼" };
  private static final String[] ICON_COLORS = { "#2e7d32", "#b26a00", "#c62828" };

  /**
   * The effects of the table's rules, by {@code "row:column"} (indexes into {@code rows} and the table's columns: the
   * groups first, then the spec's columns, as {@link InlineWidgets#table} lays it out). As {@code evaluateRules}: per
   * style property the first matching rule wins; ranks, colour scales, data bars and icons are measured within the
   * innermost group that shows summaries, else the whole table.
   */
  static Map<String, Effect> evaluate( JsonNode spec, List<JsonNode> rows ) {
    Map<String, Effect> out = new HashMap<>();
    JsonNode groups = spec.path( "groups" );
    int g = groups.isArray() ? groups.size() : 0;
    int level = 0;
    for ( int i = 0; i < g; i++ ) {
      if ( groups.get( i ).path( "showSummary" ).asBoolean( false ) ) {
        level = i + 1;
      }
    }
    JsonNode columns = spec.path( "columns" );
    for ( int c = 0; c < columns.size(); c++ ) {
      JsonNode rules = columns.get( c ).path( "rules" );
      if ( !rules.isArray() || rules.isEmpty() ) {
        continue;
      }
      int ci = g + c;
      // the group each row is in, and the numbers of each group
      List<String> keys = new ArrayList<>();
      Map<String, List<Double>> byGroup = new LinkedHashMap<>();
      for ( JsonNode row : rows ) {
        StringBuilder k = new StringBuilder();
        for ( int i = 0; i < level; i++ ) {
          JsonNode v = row.path( i );
          k.append( v.isNull() || v.isMissingNode() ? "(empty)" : v.asText() ).append( '\u0001' );
        }
        keys.add( k.toString() );
        JsonNode v = row.path( ci );
        if ( v.isNumber() ) {
          byGroup.computeIfAbsent( k.toString(), x -> new ArrayList<>() ).add( v.asDouble() );
        }
      }
      for ( int r = 0; r < rows.size(); r++ ) {
        JsonNode cell = rows.get( r ).path( ci );
        if ( !cell.isNumber() ) {
          continue;
        }
        double v = cell.asDouble();
        List<Double> vs = byGroup.get( keys.get( r ) );
        double min = vs.stream().mapToDouble( Double::doubleValue ).min().orElse( v );
        double max = vs.stream().mapToDouble( Double::doubleValue ).max().orElse( v );
        double ratio = max == min ? 0.5 : ( v - min ) / ( max - min );
        Builder e = new Builder();
        String scaleBg = null;
        for ( JsonNode rule : rules ) {
          String kind = Json.text( rule, "kind", "" );
          if ( "value".equals( kind ) || "rank".equals( kind ) ) {
            boolean hit = "value".equals( kind ) ? valueMatch( rule, v ) : rankMatch( rule, v, vs );
            if ( hit ) {
              JsonNode st = rule.path( "style" );
              e.color( str( st, "color" ) );
              e.background( str( st, "background" ) );
              if ( st.path( "bold" ).asBoolean( false ) ) {
                e.bold();
              }
              if ( st.path( "italic" ).asBoolean( false ) ) {
                e.italic();
              }
            }
          } else if ( "scale".equals( kind ) && scaleBg == null ) {
            JsonNode s = rule.path( "scale" );
            String low = s.isObject() ? Json.text( s, "low", "#fde0dc" ) : "#fde0dc";
            String high = s.isObject() ? Json.text( s, "high", "#c8e6c9" ) : "#c8e6c9";
            int step = Math.min( STEPS - 1, (int) Math.floor( ratio * STEPS ) );
            scaleBg = step == STEPS - 1 ? high : mix( low, high, (double) step / ( STEPS - 1 ) );
          } else if ( "bar".equals( kind ) && e.barLength == null ) {
            // at least a sliver, so the smallest value still shows a bar
            e.barLength = Math.max( 0.04, max > 0 && min >= 0 ? v / max : ratio );
            e.barColor = rule.path( "bar" ).isObject() ? Json.text( rule.path( "bar" ), "color", "#9ecae1" ) : "#9ecae1";
          } else if ( "icons".equals( kind ) && e.icon == null ) {
            int idx = ratio >= 2.0 / 3 ? 0 : ratio <= 1.0 / 3 ? 2 : 1;
            e.icon = ICONS[idx];
            e.color( ICON_COLORS[idx] );
          }
        }
        e.background( scaleBg );
        out.put( r + ":" + ci, e.build() );
      }
    }
    return out;
  }

  private static boolean valueMatch( JsonNode r, double v ) {
    JsonNode values = r.path( "values" );
    if ( !values.isArray() || values.isEmpty() || !values.get( 0 ).isNumber() ) {
      return false;
    }
    double a = values.get( 0 ).asDouble();
    switch ( Json.text( r, "op", "GT" ) ) {
      case "GT":
        return v > a;
      case "GTE":
        return v >= a;
      case "LT":
        return v < a;
      case "LTE":
        return v <= a;
      case "EQ":
        return v == a;
      case "NEQ":
        return v != a;
      case "BETWEEN":
        return values.size() > 1 && values.get( 1 ).isNumber() && v >= a && v <= values.get( 1 ).asDouble();
      default:
        return false;
    }
  }

  private static boolean rankMatch( JsonNode r, double v, List<Double> vs ) {
    JsonNode rk = r.path( "rank" );
    boolean top = !rk.isObject() || !"bottom".equals( Json.text( rk, "dir", "top" ) );
    double n = rk.isObject() ? rk.path( "n" ).asDouble( 10 ) : 10;
    boolean percent = !rk.isObject() || rk.path( "percent" ).asBoolean( false );
    double t = threshold( vs, top, n, percent );
    return top ? v >= t : v <= t;
  }

  /** The Nth largest (top) or smallest (bottom) value; N% is a share of the rows, at least one. */
  static double threshold( List<Double> values, boolean top, double n, boolean percent ) {
    List<Double> sorted = new ArrayList<>( values );
    sorted.sort( top ? ( a, b ) -> Double.compare( b, a ) : Double::compare );
    int k = percent ? Math.max( 1, (int) Math.ceil( sorted.size() * n / 100 ) ) : Math.min( sorted.size(), Math.max( 1, (int) Math.round( n ) ) );
    return sorted.get( k - 1 );
  }

  /** Between two #rrggbb colours, as rules.ts mixes them. */
  static String mix( String a, String b, double t ) {
    int[] pa = rgb( a );
    int[] pb = rgb( b );
    if ( pa == null || pb == null ) {
      return t < 0.5 ? a : b;
    }
    StringBuilder s = new StringBuilder( "#" );
    for ( int i = 0; i < 3; i++ ) {
      s.append( String.format( "%02x", (int) Math.round( pa[i] + ( pb[i] - pa[i] ) * t ) ) );
    }
    return s.toString();
  }

  /** #rrggbb or #rgb as red, green, blue; null for anything else. */
  static int[] rgb( String c ) {
    if ( c == null ) {
      return null;
    }
    String h = c.trim();
    if ( h.matches( "#[0-9a-fA-F]{3}" ) ) {
      h = "#" + h.charAt( 1 ) + h.charAt( 1 ) + h.charAt( 2 ) + h.charAt( 2 ) + h.charAt( 3 ) + h.charAt( 3 );
    }
    if ( !h.matches( "#[0-9a-fA-F]{6}" ) ) {
      return null;
    }
    return new int[] { Integer.parseInt( h.substring( 1, 3 ), 16 ), Integer.parseInt( h.substring( 3, 5 ), 16 ), Integer.parseInt( h.substring( 5, 7 ), 16 ) };
  }

  private static String str( JsonNode o, String key ) {
    JsonNode v = o.path( key );
    return v.isTextual() && !v.asText().isEmpty() ? v.asText() : null;
  }

  /** First set wins, as {@code set()} in rules.ts. */
  private static final class Builder {
    String color;
    String background;
    boolean bold;
    boolean italic;
    String icon;
    Double barLength;
    String barColor;

    void color( String c ) {
      if ( color == null ) {
        color = c;
      }
    }

    void background( String c ) {
      if ( background == null ) {
        background = c;
      }
    }

    void bold() {
      bold = true;
    }

    void italic() {
      italic = true;
    }

    Effect build() {
      return new Effect( color, background, bold, italic, icon, barLength, barColor );
    }
  }
}
