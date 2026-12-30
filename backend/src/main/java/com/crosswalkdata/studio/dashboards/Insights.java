/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Narrative insights in the PDF (CWBA-153), the same as insights.ts in the browser: facts computed from the widget's
 * data rows (the latest change and the change on a year earlier, what drove it, a turn after a run, the peak,
 * outliers; for a breakdown, the leader and the last with their shares), phrased by the same template. Numbers are
 * formatted the same way on both sides, so a caption reads alike on screen and on paper. Facts are maps with the same
 * keys as the browser's, so the language model gets the same input wherever it's asked.
 */
final class Insights {
  private Insights() {
  }

  static final Map<String, Integer> PER_YEAR = Map.of( "day", 365, "week", 52, "month", 12, "quarter", 4, "year", 1 );

  /** A widget's data rows: one label per row, and the value columns. */
  static final class Table {
    final List<String> labels = new ArrayList<>();
    final List<String> names = new ArrayList<>();
    /** Per column, per row. */
    final List<List<Double>> values = new ArrayList<>();
    final List<List<String>> formatted = new ArrayList<>();
  }

  /**
   * An analysis result's data rows (totals left out). A column is named by its members ("Classic Cars"), as in the
   * browser: the measure's caption is dropped from headers like "Classic Cars / Sales" and kept when it's all there is.
   */
  static Table fromTableData( TableData t, Set<String> measureCaptions ) {
    Table out = new Table();
    int labels = Math.max( 0, t.labelColumns );
    for ( int j = labels; j < t.headers.size(); j++ ) {
      List<String> parts = new ArrayList<>( List.of( t.headers.get( j ).split( " / " ) ) );
      List<String> other = new ArrayList<>( parts );
      other.removeIf( measureCaptions::contains );
      out.names.add( String.join( " / ", other.isEmpty() ? parts : other ) );
      out.values.add( new ArrayList<>() );
      out.formatted.add( new ArrayList<>() );
    }
    for ( TableData.Row r : t.rows ) {
      if ( r.kind != TableData.RowKind.DATA ) {
        continue;
      }
      out.labels.add( String.join( " · ", r.cells.subList( 0, Math.min( labels, r.cells.size() ) ) ) );
      for ( int j = labels; j < t.headers.size(); j++ ) {
        Object v = j < r.raw.size() ? r.raw.get( j ) : null;
        out.values.get( j - labels ).add( v instanceof Number && Double.isFinite( ( (Number) v ).doubleValue() ) ? ( (Number) v ).doubleValue() : null );
        String f = j < r.cells.size() ? r.cells.get( j ) : null;
        out.formatted.get( j - labels ).add( f == null || f.isEmpty() ? null : f );
      }
    }
    return out;
  }

  static boolean addsUp( TableData t ) {
    Set<String> measures = new HashSet<>();
    for ( int j = Math.max( 0, t.labelColumns ); j < t.keys.size(); j++ ) {
      if ( t.keys.get( j ) != null ) {
        measures.add( t.keys.get( j ) );
      }
    }
    return measures.size() <= 1;
  }

  // ------------------------------------------------------------------ numbers, as the browser writes them

  private static DecimalFormat format( String pattern ) {
    DecimalFormat f = new DecimalFormat( pattern, DecimalFormatSymbols.getInstance( Locale.US ) );
    f.setRoundingMode( RoundingMode.HALF_UP );
    return f;
  }

  /** Whole from 100 up, else up to 2 decimals. */
  static String fmt( double n ) {
    String s = format( Math.abs( n ) >= 100 ? "#,##0" : "#,##0.##" ).format( n );
    return "-0".equals( s ) ? "0" : s;
  }

  /** A percentage's size, to one decimal. */
  static String pct( double n ) {
    double r = Math.round( Math.abs( n ) * 10 ) / 10.0;
    return format( "#,##0.0" ).format( BigDecimal.valueOf( r ) );
  }

  private static String dir( double d ) {
    return d > 0 ? "up" : d < 0 ? "down" : "flat";
  }

  // ------------------------------------------------------------------ facts

  private record Point( int i, double v ) {
  }

  private static Map<String, Object> fact( String kind ) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "kind", kind );
    return m;
  }

  private static double[] quartiles( List<Double> sorted ) {
    double[] out = new double[ 2 ];
    double[] ps = { 0.25, 0.75 };
    for ( int k = 0; k < 2; k++ ) {
      double at = ( sorted.size() - 1 ) * ps[ k ];
      int lo = (int) Math.floor( at );
      double a = sorted.get( lo );
      double b = sorted.get( Math.min( lo + 1, sorted.size() - 1 ) );
      out[ k ] = a + ( b - a ) * ( at - lo );
    }
    return out;
  }

  private static List<Integer> outliers( List<Point> points, Set<Integer> skip, int min ) {
    List<Integer> out = new ArrayList<>();
    if ( points.size() < min ) {
      return out;
    }
    List<Double> sorted = new ArrayList<>();
    points.forEach( p -> sorted.add( p.v ) );
    Collections.sort( sorted );
    double[] q = quartiles( sorted );
    double hi = q[ 1 ] + 1.5 * ( q[ 1 ] - q[ 0 ] );
    for ( Point p : points ) {
      if ( p.v > hi && !skip.contains( p.i ) && out.size() < 3 ) {
        out.add( p.i );
      }
    }
    return out;
  }

  /**
   * The facts behind a caption; unit is the period the rows run over, or null for a breakdown. {@code sum}: the value
   * columns are one measure. {@code adds}: that measure's values may be added up (a sum or a count, every row there);
   * without it there are no shares, and nothing to say about several columns together (CWBA-411).
   */
  static List<Map<String, Object>> facts( Table t, String unit, boolean sum, boolean adds ) {
    List<Map<String, Object>> facts = new ArrayList<>();
    if ( t.values.isEmpty() || sum && !adds && t.values.size() > 1 ) {
      return facts;
    }
    int n = t.labels.size();
    List<Double> main = new ArrayList<>();
    List<String> shown = new ArrayList<>();
    boolean summed = sum && t.values.size() > 1;
    for ( int i = 0; i < n; i++ ) {
      if ( summed ) {
        Double total = null;
        for ( List<Double> col : t.values ) {
          if ( col.get( i ) != null ) {
            total = ( total == null ? 0 : total ) + col.get( i );
          }
        }
        main.add( total );
        shown.add( total == null ? null : fmt( total ) );
      } else {
        main.add( t.values.get( 0 ).get( i ) );
        String f = t.formatted.get( 0 ).get( i );
        shown.add( f != null ? f : main.get( i ) == null ? null : fmt( main.get( i ) ) );
      }
    }
    List<Point> points = new ArrayList<>();
    for ( int i = 0; i < n; i++ ) {
      if ( main.get( i ) != null ) {
        points.add( new Point( i, main.get( i ) ) );
      }
    }
    if ( points.size() < 2 ) {
      return facts;
    }
    if ( unit != null ) {
      Point last = points.get( points.size() - 1 );
      Point prev = points.get( points.size() - 2 );
      double delta = last.v - prev.v;
      Map<String, Object> change = fact( "change" );
      change.put( "latest", t.labels.get( last.i ) );
      change.put( "previous", t.labels.get( prev.i ) );
      change.put( "value", shown.get( last.i ) );
      change.put( "was", shown.get( prev.i ) );
      change.put( "pct", prev.v != 0 ? pct( delta / Math.abs( prev.v ) * 100 ) : null );
      change.put( "dir", dir( delta ) );
      facts.add( change );
      int back = PER_YEAR.getOrDefault( unit, 0 );
      int ago = last.i - back;
      if ( !"year".equals( unit ) && back > 0 && ago >= 0 && main.get( ago ) != null && main.get( ago ) != 0 ) {
        double y = main.get( ago );
        Map<String, Object> f = fact( "yearAgo" );
        f.put( "pct", pct( ( last.v - y ) / Math.abs( y ) * 100 ) );
        f.put( "dir", dir( last.v - y ) );
        facts.add( f );
      }
      if ( summed && delta != 0 ) {
        String name = null;
        double best = 0;
        for ( int s = 0; s < t.values.size(); s++ ) {
          double d = Objects.requireNonNullElse( t.values.get( s ).get( last.i ), 0d ) - Objects.requireNonNullElse( t.values.get( s ).get( prev.i ), 0d );
          if ( Math.signum( d ) == Math.signum( delta ) && Math.abs( d ) > Math.abs( best ) ) {
            best = d;
            name = t.names.get( s );
          }
        }
        if ( name != null ) {
          Map<String, Object> f = fact( "driver" );
          f.put( "series", name );
          f.put( "delta", fmt( Math.abs( best ) ) );
          f.put( "share", best / delta <= 1 ? pct( best / delta * 100 ) : null );
          f.put( "dir", delta > 0 ? "up" : "down" );
          facts.add( f );
        }
      }
      List<Integer> steps = new ArrayList<>();
      for ( int k = 1; k < points.size(); k++ ) {
        steps.add( (int) Math.signum( points.get( k ).v - points.get( k - 1 ).v ) );
      }
      int lastStep = steps.get( steps.size() - 1 );
      int run = 0;
      for ( int k = steps.size() - 2; k >= 0 && lastStep != 0 && steps.get( k ) == -lastStep; k-- ) {
        run++;
      }
      if ( run >= 3 ) {
        Map<String, Object> f = fact( "break" );
        f.put( "dir", lastStep > 0 ? "up" : "down" );
        f.put( "run", run );
        facts.add( f );
      }
      Point peak = points.get( 0 );
      for ( Point p : points ) {
        if ( p.v > peak.v ) {
          peak = p;
        }
      }
      // a peak at the previous point is already in the change
      if ( peak.i != last.i && peak.i != prev.i ) {
        Map<String, Object> f = fact( "peak" );
        f.put( "label", t.labels.get( peak.i ) );
        f.put( "value", shown.get( peak.i ) );
        f.put( "ago", last.i - peak.i );
        facts.add( f );
      }
      List<Integer> odd = outliers( points, new HashSet<>( List.of( peak.i, last.i ) ), 8 );
      if ( !odd.isEmpty() ) {
        facts.add( items( odd, t.labels, shown ) );
      }
      return facts;
    }
    Double total = adds ? 0d : null;
    for ( Point p : points ) {
      total = total == null || p.v < 0 ? null : total + p.v;
    }
    Point top = points.get( 0 );
    Point bottom = points.get( 0 );
    for ( Point p : points ) {
      top = p.v > top.v ? p : top;
      bottom = p.v < bottom.v ? p : bottom;
    }
    facts.add( ranked( "top", top, t.labels, shown, total ) );
    if ( points.size() >= 3 ) {
      facts.add( ranked( "bottom", bottom, t.labels, shown, total ) );
    }
    List<Integer> odd = outliers( points, Set.of( top.i ), 8 );
    if ( !odd.isEmpty() ) {
      facts.add( items( odd, t.labels, shown ) );
    }
    return facts;
  }

  private static Map<String, Object> ranked( String kind, Point p, List<String> labels, List<String> shown, Double total ) {
    Map<String, Object> f = fact( kind );
    f.put( "label", labels.get( p.i ) );
    f.put( "value", shown.get( p.i ) );
    f.put( "share", total != null && total != 0 ? pct( p.v / total * 100 ) : null );
    return f;
  }

  private static Map<String, Object> items( List<Integer> odd, List<String> labels, List<String> shown ) {
    List<Map<String, Object>> list = new ArrayList<>();
    for ( int i : odd ) {
      Map<String, Object> x = new LinkedHashMap<>();
      x.put( "label", labels.get( i ) );
      x.put( "value", shown.get( i ) );
      list.add( x );
    }
    Map<String, Object> f = fact( "outliers" );
    f.put( "items", list );
    return f;
  }

  // ------------------------------------------------------------------ the template

  private static String plural( int n, String w ) {
    return n + " " + w + ( n == 1 ? "" : "s" );
  }

  private static String list( List<String> xs ) {
    if ( xs.size() < 2 ) {
      return String.join( "", xs );
    }
    return String.join( ", ", xs.subList( 0, xs.size() - 1 ) ) + " and " + xs.get( xs.size() - 1 );
  }

  private static String s( Map<String, Object> f, String k ) {
    Object v = f.get( k );
    return v == null ? null : String.valueOf( v );
  }

  /** The facts as plain sentences: the caption when the assistant doesn't word it. */
  @SuppressWarnings( "unchecked" )
  static String phrase( List<Map<String, Object>> facts, String measure, String unit ) {
    String u = unit == null ? "period" : unit;
    List<String> out = new ArrayList<>();
    String change = "";
    boolean hasBottom = facts.stream().anyMatch( f -> "bottom".equals( f.get( "kind" ) ) );
    for ( Map<String, Object> f : facts ) {
      String kind = s( f, "kind" );
      String d = s( f, "dir" );
      switch ( kind ) {
        case "change":
          change = measure + " " + ( "up".equals( d ) ? "rose" : "down".equals( d ) ? "fell" : "held steady" )
            + ( s( f, "pct" ) != null && !"flat".equals( d ) ? " " + s( f, "pct" ) + "%" : "" )
            + " in the latest " + u + " (" + s( f, "latest" ) + ": " + s( f, "value" ) + ", against " + s( f, "was" ) + " in " + s( f, "previous" ) + ")";
          break;
        case "yearAgo":
          change += "flat".equals( d ) ? ", level with a year earlier" : ", " + d + " " + s( f, "pct" ) + "% on a year earlier";
          break;
        case "driver":
          String what = "up".equals( d ) ? "rise" : "fall";
          out.add( s( f, "share" ) != null ? s( f, "series" ) + " made up " + s( f, "share" ) + "% of the " + what + " (" + s( f, "delta" ) + ")."
            : s( f, "series" ) + " led the " + what + " (" + s( f, "delta" ) + ")." );
          break;
        case "break":
          out.add( "That is the first " + ( "up".equals( d ) ? "rise" : "fall" ) + " after " + s( f, "run" ) + " " + ( "up".equals( d ) ? "falls" : "rises" ) + "." );
          break;
        case "peak":
          out.add( "It peaked " + plural( (Integer) f.get( "ago" ), u ) + " ago at " + s( f, "value" ) + " (" + s( f, "label" ) + ")." );
          break;
        case "outliers": {
          List<String> xs = new ArrayList<>();
          List<Map<String, Object>> items = (List<Map<String, Object>>) f.get( "items" );
          items.forEach( x -> xs.add( s( x, "label" ) + " (" + s( x, "value" ) + ")" ) );
          out.add( list( xs ) + " " + ( items.size() == 1 ? "stands" : "stand" ) + " out above the usual range." );
          break;
        }
        case "top":
          out.add( s( f, "label" ) + " leads with " + ( s( f, "share" ) != null ? s( f, "share" ) + "% of " + measure + " (" + s( f, "value" ) + ")" : s( f, "value" ) )
            + ( hasBottom ? "" : "." ) );
          break;
        case "bottom":
          out.set( out.size() - 1, out.get( out.size() - 1 ) + "; " + s( f, "label" ) + " is lowest at "
            + ( s( f, "share" ) != null ? s( f, "share" ) + "% (" + s( f, "value" ) + ")" : s( f, "value" ) ) + "." );
          break;
        default:
          break;
      }
    }
    if ( !change.isEmpty() ) {
      out.add( 0, change + "." );
    }
    return String.join( " ", out );
  }

  // ------------------------------------------------------------------ facts sent by the browser

  /** Each fact kind and its fields: "n" = a displayed number, "l" = a label, "d" = a direction, "i" = a count. */
  private static final Map<String, Map<String, String>> SHAPES = Map.of(
    "change", Map.of( "latest", "l", "previous", "l", "value", "n", "was", "n", "pct", "n?", "dir", "d" ),
    "yearAgo", Map.of( "pct", "n", "dir", "d" ),
    "driver", Map.of( "series", "l", "delta", "n", "share", "n?", "dir", "d" ),
    "break", Map.of( "dir", "d", "run", "i" ),
    "peak", Map.of( "label", "l", "value", "n", "ago", "i" ),
    "outliers", Map.of( "items", "items" ),
    "top", Map.of( "label", "l", "value", "n", "share", "n?" ),
    "bottom", Map.of( "label", "l", "value", "n", "share", "n?" ) );
  /** A displayed number: digits with separators, a sign, and a short currency or unit mark either side ($1,234.5 · 12% · -3). */
  private static final Pattern SHOWN = Pattern.compile( "[-+]?[^\\d\\s]{0,3}\\s?[-+]?\\d[\\d,\\u00a0 ]*(\\.\\d+)?\\s?[^\\d\\s]{0,3}" );
  static final int MAX_FACTS = 12;

  /**
   * The browser's facts in the server's own form, or IllegalArgumentException when they aren't facts: a known kind
   * each, only its fields, displayed numbers that look like numbers, short plain labels, at most MAX_FACTS. So what
   * reaches the language model is facts about a chart, not any text a client chooses.
   */
  static List<Map<String, Object>> parseFacts( com.fasterxml.jackson.databind.JsonNode in ) {
    if ( in == null || !in.isArray() || in.isEmpty() || in.size() > MAX_FACTS ) {
      throw new IllegalArgumentException( "Expected 1 to " + MAX_FACTS + " facts" );
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for ( com.fasterxml.jackson.databind.JsonNode f : in ) {
      String kind = f.path( "kind" ).asText( "" );
      Map<String, String> shape = SHAPES.get( kind );
      if ( shape == null ) {
        throw new IllegalArgumentException( "Unknown fact " + kind );
      }
      Map<String, Object> m = fact( kind );
      java.util.Iterator<String> names = f.fieldNames();
      while ( names.hasNext() ) {
        String k = names.next();
        if ( !"kind".equals( k ) && !shape.containsKey( k ) ) {
          throw new IllegalArgumentException( "Unexpected field " + k + " in " + kind );
        }
      }
      // in the order the browser and Insights.facts write them, so the template reads the same
      for ( Map.Entry<String, String> e : orderedShape( kind ).entrySet() ) {
        m.put( e.getKey(), field( f.path( e.getKey() ), e.getValue(), kind + "." + e.getKey() ) );
      }
      out.add( m );
    }
    return out;
  }

  private static final Map<String, List<String>> ORDER = Map.of(
    "change", List.of( "latest", "previous", "value", "was", "pct", "dir" ),
    "yearAgo", List.of( "pct", "dir" ),
    "driver", List.of( "series", "delta", "share", "dir" ),
    "break", List.of( "dir", "run" ),
    "peak", List.of( "label", "value", "ago" ),
    "outliers", List.of( "items" ),
    "top", List.of( "label", "value", "share" ),
    "bottom", List.of( "label", "value", "share" ) );

  private static Map<String, String> orderedShape( String kind ) {
    Map<String, String> m = new LinkedHashMap<>();
    ORDER.get( kind ).forEach( k -> m.put( k, SHAPES.get( kind ).get( k ) ) );
    return m;
  }

  private static Object field( com.fasterxml.jackson.databind.JsonNode v, String type, String where ) {
    boolean optional = type.endsWith( "?" );
    String t = optional ? type.substring( 0, type.length() - 1 ) : type;
    if ( v.isMissingNode() || v.isNull() ) {
      if ( optional ) {
        return null;
      }
      throw new IllegalArgumentException( "Missing " + where );
    }
    switch ( t ) {
      case "n":
        if ( !v.isTextual() || v.asText().length() > 40 || !SHOWN.matcher( v.asText() ).matches() ) {
          throw new IllegalArgumentException( "Not a number: " + where );
        }
        return v.asText();
      case "l":
        if ( !v.isTextual() || v.asText().length() > 200 || v.asText().chars().anyMatch( c -> c < 0x20 ) ) {
          throw new IllegalArgumentException( "Not a label: " + where );
        }
        return v.asText();
      case "d":
        if ( !List.of( "up", "down", "flat" ).contains( v.asText() ) ) {
          throw new IllegalArgumentException( "Not a direction: " + where );
        }
        return v.asText();
      case "i":
        if ( !v.canConvertToInt() || v.asInt() < 0 || v.asInt() > 100_000 ) {
          throw new IllegalArgumentException( "Not a count: " + where );
        }
        return v.asInt();
      default: {
        if ( !v.isArray() || v.isEmpty() || v.size() > 3 ) {
          throw new IllegalArgumentException( "Expected 1 to 3 items: " + where );
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for ( com.fasterxml.jackson.databind.JsonNode x : v ) {
          if ( x.size() != 2 ) {
            throw new IllegalArgumentException( "An item has a label and a value: " + where );
          }
          Map<String, Object> item = new LinkedHashMap<>();
          item.put( "label", field( x.path( "label" ), "l", where + ".label" ) );
          item.put( "value", field( x.path( "value" ), "n", where + ".value" ) );
          items.add( item );
        }
        return items;
      }
    }
  }

  // ------------------------------------------------------------------ checking a model's wording

  private static final Pattern NUMBERS = Pattern.compile( "\\d[\\d,]*(?:\\.\\d+)?" );

  private static String canon( String s ) {
    String c = s.replace( ",", "" );
    if ( c.contains( "." ) ) {
      c = c.replaceAll( "0+$", "" ).replaceAll( "\\.$", "" );
    }
    return c;
  }

  /** Numbers in a caption that the facts (or the measure's name) don't have; a caption with any is rejected. */
  static List<String> numbersOutside( String text, Object facts, String measure ) {
    Set<String> ok = new LinkedHashSet<>();
    Matcher a = NUMBERS.matcher( Json.MAPPER.valueToTree( facts ).toString() + " " + measure );
    while ( a.find() ) {
      ok.add( canon( a.group() ) );
    }
    List<String> out = new ArrayList<>();
    Matcher m = NUMBERS.matcher( text );
    while ( m.find() ) {
      if ( !ok.contains( canon( m.group() ) ) ) {
        out.add( m.group() );
      }
    }
    return out;
  }
}
