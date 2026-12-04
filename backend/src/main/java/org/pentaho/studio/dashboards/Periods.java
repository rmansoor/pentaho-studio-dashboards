package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.util.Json;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The dashboard period when a schedule runs (CWBA-196): the window "quarter to date" or "last 30 days" covers,
 * counted back from the dashboard's {@code time.asOf} or the run date, and the window it is compared with. Mirrors
 * time.ts and dates.ts in the frontend, so the PDF shows what the browser shows.
 */
final class Periods {
  private Periods() {
  }

  /** From and to, inclusive. */
  static final class Window {
    final LocalDate from;
    final LocalDate to;

    Window( LocalDate from, LocalDate to ) {
      this.from = from;
      this.to = to;
    }

    @Override
    public boolean equals( Object o ) {
      return o instanceof Window && ( (Window) o ).from.equals( from ) && ( (Window) o ).to.equals( to );
    }

    @Override
    public int hashCode() {
      return from.hashCode() * 31 + to.hashCode();
    }

    @Override
    public String toString() {
      return from + ".." + to;
    }
  }

  /** The period and comparison windows for one run, with the texts the PDF header shows. */
  static final class Context {
    final String param;
    final Window current;
    final Window compare; // null without a comparison
    final String compareKind; // "previous" or "yearAgo", null without one
    final String periodText;

    Context( String param, Window current, Window compare, String compareKind, String periodText ) {
      this.param = param;
      this.current = current;
      this.compare = compare;
      this.compareKind = compareKind;
      this.periodText = periodText;
    }

    String compareLabel() {
      return "yearAgo".equals( compareKind ) ? "same period last year" : "previous period";
    }

    String compareShort() {
      return "yearAgo".equals( compareKind ) ? "last year" : "prev.";
    }
  }

  private static final Pattern TO_DATE = Pattern.compile( "td:(month|quarter|year)" );
  private static final Pattern RELATIVE = Pattern.compile( "rel:(\\d+):(day|week|month|quarter|year):([01])" );
  private static final Pattern DATE = Pattern.compile( "d:(\\d{4}-\\d{2}-\\d{2})?" );

  /** The dashboard's period for this run, or null when it has none (or the value isn't a period). */
  static Context context( JsonNode dash, StudioParams params, LocalDate today ) {
    JsonNode time = dash.path( "time" );
    String param = Json.text( time, "parameter", "" );
    if ( !time.isObject() || param.isEmpty() ) {
      return null;
    }
    List<StudioParams.Value> vals = params.get( param );
    if ( vals == null || vals.isEmpty() ) {
      vals = List.of( new StudioParams.Value( "td:quarter", "Quarter to date" ) );
    }
    LocalDate anchor = anchor( Json.text( time, "asOf", null ), today );
    Window current = window( vals, anchor );
    if ( current == null ) {
      return null;
    }
    String compare = Json.text( time, "compare", null );
    boolean comparing = "previous".equals( compare ) || "yearAgo".equals( compare );
    Window other = comparing ? compare( vals, current, compare ) : null;
    String what = caption( vals );
    String text = ( what.isEmpty() ? "" : what + " (" ) + text( current ) + ( what.isEmpty() ? "" : ")" )
      + ( other == null ? "" : "  vs " + ( "yearAgo".equals( compare ) ? "same period last year" : "previous period" ) + " (" + text( other ) + ")" );
    return new Context( param, current, other, comparing ? compare : null, text );
  }

  static LocalDate anchor( String asOf, LocalDate today ) {
    if ( asOf != null ) {
      try {
        return LocalDate.parse( asOf );
      } catch ( DateTimeParseException e ) {
        // a bad date: count from today
      }
    }
    return today;
  }

  /** The dates a period value covers, counted back from {@code anchor}; null when it isn't a period. */
  static Window window( List<StudioParams.Value> vals, LocalDate anchor ) {
    String first = vals.get( 0 ).u == null ? "" : vals.get( 0 ).u;
    Matcher td = TO_DATE.matcher( first );
    if ( td.matches() ) {
      return new Window( start( anchor, td.group( 1 ) ), anchor );
    }
    Matcher rel = RELATIVE.matcher( first );
    if ( rel.matches() ) {
      int n = Math.max( 1, Integer.parseInt( rel.group( 1 ) ) );
      String unit = rel.group( 2 );
      LocalDate cur = start( anchor, unit );
      LocalDate endStart = "1".equals( rel.group( 3 ) ) ? cur : shift( cur, unit, -1 );
      return new Window( shift( endStart, unit, -( n - 1 ) ), shift( endStart, unit, 1 ).minusDays( 1 ) );
    }
    LocalDate from = date( first );
    LocalDate to = vals.size() > 1 ? date( vals.get( 1 ).u ) : from;
    if ( from == null || to == null ) {
      return null;
    }
    return from.isAfter( to ) ? new Window( to, from ) : new Window( from, to );
  }

  private static LocalDate date( String u ) {
    Matcher m = u == null ? null : DATE.matcher( u );
    return m != null && m.matches() && m.group( 1 ) != null ? LocalDate.parse( m.group( 1 ) ) : null;
  }

  /**
   * The window a period is compared with: a year earlier, or the period just before (the previous month, quarter or
   * year to the same day for "to date", the previous N units for "last N", as many days just before a custom range).
   */
  static Window compare( List<StudioParams.Value> vals, Window win, String compare ) {
    if ( "yearAgo".equals( compare ) ) {
      return new Window( win.from.minusYears( 1 ), win.to.minusYears( 1 ) );
    }
    String first = vals.get( 0 ).u == null ? "" : vals.get( 0 ).u;
    Matcher td = TO_DATE.matcher( first );
    if ( td.matches() ) {
      return new Window( shift( win.from, td.group( 1 ), -1 ), shift( win.to, td.group( 1 ), -1 ) );
    }
    Matcher rel = RELATIVE.matcher( first );
    if ( rel.matches() ) {
      int n = Integer.parseInt( rel.group( 1 ) );
      return new Window( shift( win.from, rel.group( 2 ), -n ), shift( win.to, rel.group( 2 ), -n ) );
    }
    long days = ChronoUnit.DAYS.between( win.from, win.to ) + 1;
    return new Window( win.from.minusDays( days ), win.to.minusDays( days ) );
  }

  /** Start of the period holding {@code d}; weeks start on Monday. */
  static LocalDate start( LocalDate d, String unit ) {
    switch ( unit ) {
      case "week":
        return d.with( TemporalAdjusters.previousOrSame( DayOfWeek.MONDAY ) );
      case "month":
        return d.withDayOfMonth( 1 );
      case "quarter":
        return LocalDate.of( d.getYear(), ( d.getMonthValue() - 1 ) / 3 * 3 + 1, 1 );
      case "year":
        return d.withDayOfYear( 1 );
      default:
        return d;
    }
  }

  /** {@code d} moved by {@code n} units; month ends are clamped (May 31 a quarter back is Feb 28). */
  static LocalDate shift( LocalDate d, String unit, int n ) {
    switch ( unit ) {
      case "week":
        return d.plusWeeks( n );
      case "month":
        return d.plusMonths( n );
      case "quarter":
        return d.plusMonths( 3L * n );
      case "year":
        return d.plusYears( n );
      default:
        return d.plusDays( n );
    }
  }

  private static String caption( List<StudioParams.Value> vals ) {
    String first = vals.get( 0 ).u == null ? "" : vals.get( 0 ).u;
    return first.startsWith( "d:" ) ? "" : vals.get( 0 ).c == null ? "" : vals.get( 0 ).c;
  }

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern( "MMM d", Locale.ENGLISH );
  private static final DateTimeFormatter DAY_YEAR = DateTimeFormatter.ofPattern( "MMM d, yyyy", Locale.ENGLISH );

  /** "Apr 1 – May 31, 2005". */
  static String text( Window w ) {
    if ( w.from.equals( w.to ) ) {
      return DAY_YEAR.format( w.from );
    }
    return ( w.from.getYear() == w.to.getYear() ? DAY : DAY_YEAR ).format( w.from ) + " – " + DAY_YEAR.format( w.to );
  }

  // ------------------------------------------------------------------ periods as cube members

  /** The period a time level holds, from its AnalyzerDateFormat (the finest token wins); null if none. */
  static String levelUnit( String dateFormat ) {
    String bare = dateFormat.replaceAll( "'[^']*'", "" );
    if ( bare.contains( "d" ) ) {
      return "day";
    }
    if ( bare.contains( "M" ) ) {
      return "month";
    }
    if ( bare.contains( "q" ) ) {
      return "quarter";
    }
    return bare.contains( "y" ) ? "year" : null;
  }

  private static final String[] MONTHS = { "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec" };
  private static final String[] MONTHS_LONG = { "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December" };
  private static final String[] TOKENS = { "yyyy", "MMMM", "MMM", "yy", "MM", "dd", "q", "M", "d" };

  /** A date written with an AnalyzerDateFormat, as formatDatePattern in mdx.ts: [yyyy].['QTR'q].[MMM]. */
  static String format( String pattern, LocalDate d ) {
    StringBuilder out = new StringBuilder();
    int i = 0;
    while ( i < pattern.length() ) {
      if ( pattern.charAt( i ) == '\'' ) {
        int j = pattern.indexOf( '\'', i + 1 );
        out.append( j < 0 ? pattern.substring( i + 1 ) : pattern.substring( i + 1, j ) );
        i = j < 0 ? pattern.length() : j + 1;
        continue;
      }
      String tok = null;
      for ( String t : TOKENS ) {
        if ( pattern.startsWith( t, i ) ) {
          tok = t;
          break;
        }
      }
      if ( tok == null ) {
        out.append( pattern.charAt( i++ ) );
        continue;
      }
      int m = d.getMonthValue() - 1;
      switch ( tok ) {
        case "yyyy": out.append( d.getYear() ); break;
        case "yy": out.append( String.format( "%02d", d.getYear() % 100 ) ); break;
        case "q": out.append( m / 3 + 1 ); break;
        case "MMMM": out.append( MONTHS_LONG[ m ] ); break;
        case "MMM": out.append( MONTHS[ m ] ); break;
        case "MM": out.append( String.format( "%02d", m + 1 ) ); break;
        case "M": out.append( m + 1 ); break;
        case "dd": out.append( String.format( "%02d", d.getDayOfMonth() ) ); break;
        default: out.append( d.getDayOfMonth() ); break;
      }
      i += tok.length();
    }
    return out.toString();
  }

  /** Most periods named one by one; a longer run is cut to its latest periods. */
  static final int MAX_PERIODS = 2000;

  /** The unique names of the periods of a time level that a window touches, oldest first. */
  static List<String> members( String hierarchy, String dateFormat, Window w ) {
    String unit = levelUnit( dateFormat );
    List<String> out = new ArrayList<>();
    if ( unit == null || "week".equals( unit ) ) {
      return out;
    }
    LocalDate d = start( w.from, unit );
    LocalDate end = start( w.to, unit );
    while ( !d.isAfter( end ) ) {
      out.add( hierarchy + "." + format( dateFormat, d ) );
      d = shift( d, unit, 1 );
    }
    return out.size() > MAX_PERIODS ? out.subList( out.size() - MAX_PERIODS, out.size() ) : out;
  }

  /**
   * The periods as an MDX set that can't name a missing member: the level's members whose unique name is one of
   * them. A window reaching past the data (or before it) then just finds fewer periods; naming a period the cube
   * lacks makes Mondrian fail in a slicer. An empty window is an empty set.
   */
  static String memberSet( String level, String hierarchy, List<String> names ) {
    if ( names.isEmpty() ) {
      return "{}";
    }
    StringBuilder sb = new StringBuilder( "Filter(" ).append( level ).append( ".Members, " );
    for ( int i = 0; i < names.size(); i++ ) {
      sb.append( i > 0 ? " OR " : "" ).append( hierarchy ).append( ".CurrentMember.UniqueName = \"" ).append( names.get( i ).replace( "\"", "\"\"" ) ).append( '"' );
    }
    return sb.append( ')' ).toString();
  }
}
