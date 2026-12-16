package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Charts and pivots built in the dashboard (CWBA-303). As with tables ({@link InlineTables}), the widget's
 * {@code query} comes from the .xboard, so the server checks it again: an analysis on a cube the user can open,
 * every level, hierarchy and measure one of that cube's own (as the user reads the cube), and sizes bounded. The MDX
 * is built in the browser from the spec, as for a saved .xview, and runs in the user's session, so Mondrian's roles
 * apply; it must read the spec's cube. The server caps what comes back: {@link #CHART_POINTS} for a chart,
 * {@link #PIVOT_CELLS} for a pivot table, cutting rows (and columns, if they alone exceed it) and saying so.
 */
final class InlineCharts {
  private InlineCharts() {
  }

  static final int CHART_POINTS = 1000;
  static final int PIVOT_CELLS = 5000;
  static final int MAX_LEVELS = 10;
  static final int MAX_MEASURES = 20;
  static final int MAX_FILTERS = 30;
  static final int MAX_EXPRESSION = 2000;
  static final int MAX_MDX = 100_000;
  static final int MAX_NAME = 200;
  static final Set<String> MEASURE_KINDS = Set.of( "base", "calc", "pctOf", "rank", "runningSum", "pctRunningSum", "trend" );

  /** The catalog and cube an inline chart reads: checked enough to ask the analytics plugin to describe it. */
  static String[] source( JsonNode query ) throws InlineTables.Invalid {
    if ( !query.isObject() || !"analysis".equals( Json.text( query, "kind", "" ) ) ) {
      throw new InlineTables.Invalid( "Only charts on a cube can run here." );
    }
    JsonNode spec = query.path( "spec" );
    if ( !"analysis".equals( Json.text( spec, "kind", "" ) ) ) {
      throw new InlineTables.Invalid( "That isn't a chart definition." );
    }
    return new String[] { name( spec, "catalog" ), name( spec, "cube" ) };
  }

  private static String name( JsonNode o, String key ) throws InlineTables.Invalid {
    String v = Json.text( o, key, "" );
    if ( v.isBlank() || v.length() > MAX_NAME ) {
      throw new InlineTables.Invalid( "The chart's " + key + " is missing or too long." );
    }
    return v;
  }

  /** One level of the cube, with what the query builder needs to know about it. */
  static final class Level {
    final String uniqueName;
    final String hierarchy;
    final String hierarchyCaption;
    final String dimensionCaption;
    final String caption;
    final int depth;
    final String levelType;
    final String dateFormat;

    Level( String uniqueName, String hierarchy, String hierarchyCaption, String dimensionCaption, String caption, int depth, String levelType, String dateFormat ) {
      this.uniqueName = uniqueName;
      this.hierarchy = hierarchy;
      this.hierarchyCaption = hierarchyCaption;
      this.dimensionCaption = dimensionCaption;
      this.caption = caption;
      this.depth = depth;
      this.levelType = levelType;
      this.dateFormat = dateFormat;
    }
  }

  /** The cube's names as the analytics plugin describes them to this user. */
  static final class Cube {
    final Set<String> measures = new HashSet<>();
    final Map<String, String> measureCaptions = new HashMap<>();
    final Map<String, String> measureAggregators = new HashMap<>();
    final Map<String, String> levelHierarchy = new HashMap<>();
    final Map<String, Level> levels = new HashMap<>();
    /** The levels in the order the cube lists them (dimension, hierarchy, level). */
    final List<Level> levelList = new ArrayList<>();
    final Set<String> hierarchies = new HashSet<>();
    /** Each hierarchy in the cube's order, and whether it has an All member (false only when the cube says so). */
    final Map<String, Boolean> hasAll = new java.util.LinkedHashMap<>();

    Cube( JsonNode meta ) {
      for ( JsonNode m : meta.path( "measures" ) ) {
        String u = Json.text( m, "uniqueName", "" );
        measures.add( u );
        if ( !m.path( "caption" ).isMissingNode() ) {
          measureCaptions.put( u, Json.text( m, "caption", u ) );
        }
        if ( m.path( "aggregator" ).isTextual() ) {
          measureAggregators.put( u, m.path( "aggregator" ).asText() );
        }
      }
      for ( JsonNode d : meta.path( "dimensions" ) ) {
        for ( JsonNode h : d.path( "hierarchies" ) ) {
          String hier = Json.text( h, "uniqueName", "" );
          hierarchies.add( hier );
          hasAll.put( hier, h.path( "hasAll" ).asBoolean( true ) );
          for ( JsonNode l : h.path( "levels" ) ) {
            String u = Json.text( l, "uniqueName", "" );
            levelHierarchy.put( u, hier );
            String df = l.path( "dateFormat" ).isTextual() && !l.path( "dateFormat" ).asText().isEmpty() ? l.path( "dateFormat" ).asText() : null;
            Level lv = new Level( u, hier, Json.text( h, "caption", "" ), Json.text( d, "caption", "" ), Json.text( l, "caption", "" ), l.path( "depth" ).asInt( 0 ),
              Json.text( l, "levelType", "" ), df );
            levels.put( u, lv );
            levelList.add( lv );
          }
        }
      }
      measures.remove( "" );
      levelHierarchy.remove( "" );
      levels.remove( "" );
    }

    /** The measure's caption, or its unique name when the cube gives none. */
    String measureCaption( String uniqueName ) {
      return measureCaptions.getOrDefault( uniqueName, uniqueName );
    }
  }

  static final Pattern ID = Pattern.compile( "[\\w-]{1,64}" );
  private static final Pattern DATE = Pattern.compile( "\\d{4}-\\d{2}-\\d{2}" );
  private static final Pattern NAME_CHAIN = Pattern.compile( "\\[(?:[^\\]]|\\]\\])*\\](?:\\.\\[(?:[^\\]]|\\]\\])*\\])*" );
  static final Set<String> SORTS = Set.of( "ASC", "DESC" );
  static final Set<String> FORMAT_CATEGORIES = Set.of( "default", "number", "currency", "percent" );
  static final Set<String> TREND_TYPES = Set.of( "prev", "delta", "pctChange", "avg", "sum" );
  static final Set<String> FILTER_KINDS = Set.of( "members", "captions", "topN", "measure", "contains", "lastN", "relativeDate" );
  static final Set<String> OPS = Set.of( "GT", "GTE", "LT", "LTE", "EQ", "NEQ", "BETWEEN" );
  static final int MAX_VALUES = 1000;
  static final int MAX_TEXT = 500;
  static final int MAX_COUNT = 100_000;
  /** Largest number written into a query: below it, JavaScript and Java write the same digits. */
  static final double MAX_NUMBER = 1e15;

  /**
   * Checks a chart's fields against the cube; throws with the first thing it doesn't accept. Everything the query
   * builder writes into MDX comes through here: names must be the cube's own, enumerations must be known words,
   * numbers must be numbers in range, and a calculated measure's formula must be a single expression
   * ({@link MdxFormula}). Free text that is quoted into the query (captions, search text) can't hold a comment
   * marker, since the server's parameter markers look like comments.
   */
  static void check( JsonNode query, Cube cube ) throws InlineTables.Invalid {
    JsonNode spec = query.path( "spec" );
    for ( String axis : new String[] { "rows", "columns" } ) {
      JsonNode list = spec.path( axis );
      if ( !list.isArray() || list.size() > MAX_LEVELS ) {
        throw new InlineTables.Invalid( "A chart has at most " + MAX_LEVELS + " levels on its " + axis + "." );
      }
      for ( JsonNode l : list ) {
        level( Json.text( l, "level", "" ), Json.text( l, "hierarchy", "" ), cube );
        oneOf( l.path( "sort" ), SORTS, "A level's sort" );
        text( l.path( "caption" ), "A level's caption" );
      }
    }
    JsonNode measures = spec.path( "measures" );
    if ( !measures.isArray() || measures.size() == 0 || measures.size() > MAX_MEASURES ) {
      throw new InlineTables.Invalid( "A chart has one to " + MAX_MEASURES + " measures." );
    }
    Set<String> ids = new HashSet<>();
    for ( JsonNode m : measures ) {
      measure( m, cube, ids );
    }
    JsonNode filters = spec.path( "filters" );
    if ( !filters.isArray() || filters.size() > MAX_FILTERS ) {
      throw new InlineTables.Invalid( "A chart has at most " + MAX_FILTERS + " filters." );
    }
    ids.clear();
    for ( JsonNode f : filters ) {
      filter( f, cube, ids );
    }
    JsonNode options = spec.path( "options" );
    for ( String flag : new String[] { "showEmpty", "grandTotalRows", "grandTotalCols" } ) {
      if ( !options.path( flag ).isMissingNode() && !options.path( flag ).isNull() && !options.path( flag ).isBoolean() ) {
        throw new InlineTables.Invalid( "The chart's option " + flag + " must be on or off." );
      }
    }
  }

  private static void measure( JsonNode m, Cube cube, Set<String> ids ) throws InlineTables.Invalid {
    String id = Json.text( m, "id", "" );
    if ( !ID.matcher( id ).matches() || !ids.add( id ) ) {
      throw new InlineTables.Invalid( "Each measure needs its own short id of letters, digits, - and _." );
    }
    String kind = Json.text( m, "kind", "" );
    if ( !MEASURE_KINDS.contains( kind ) ) {
      throw new InlineTables.Invalid( "Unknown measure kind " + clip( kind ) + "." );
    }
    text( m.path( "caption" ), "A measure's caption" );
    String base = Json.text( m, "base", "" );
    if ( ( "base".equals( kind ) || !base.isEmpty() ) && !cube.measures.contains( base ) ) {
      throw new InlineTables.Invalid( "The measure " + clip( base ) + " isn't one of this cube's." );
    }
    oneOf( m.path( "sort" ), SORTS, "A measure's sort" );
    if ( "calc".equals( kind ) ) {
      JsonNode e = m.path( "expression" );
      if ( !e.isTextual() ) {
        throw new InlineTables.Invalid( "Calculated measure " + clip( Json.text( m, "caption", id ) ) + " has no formula." );
      }
      MdxFormula.check( e.asText() );
    }
    if ( "trend".equals( kind ) ) {
      JsonNode t = m.path( "trend" );
      if ( !t.isObject() ) {
        throw new InlineTables.Invalid( "Trend measure " + clip( Json.text( m, "caption", id ) ) + " isn't set up." );
      }
      level( Json.text( t, "level", "" ), Json.text( t, "hierarchy", "" ), cube );
      if ( !t.path( "type" ).isTextual() || !TREND_TYPES.contains( t.path( "type" ).asText() ) ) {
        throw new InlineTables.Invalid( "Unknown trend type " + clip( t.path( "type" ).asText( "" ) ) + "." );
      }
      count( t.path( "periods" ), "A trend's periods" );
    }
    JsonNode fmt = m.path( "format" );
    if ( fmt.isObject() ) {
      oneOf( fmt.path( "category" ), FORMAT_CATEGORIES, "A number format's category" );
      if ( !fmt.path( "decimals" ).isMissingNode() && !( fmt.path( "decimals" ).isInt() && fmt.path( "decimals" ).asInt() >= 0 && fmt.path( "decimals" ).asInt() <= 10 ) ) {
        throw new InlineTables.Invalid( "A number format has 0 to 10 decimals." );
      }
      text( fmt.path( "currencySymbol" ), "A currency symbol" );
      if ( fmt.path( "currencySymbol" ).asText( "" ).length() > 8 ) {
        throw new InlineTables.Invalid( "A currency symbol is at most 8 characters." );
      }
    }
  }

  private static void filter( JsonNode f, Cube cube, Set<String> ids ) throws InlineTables.Invalid {
    String id = Json.text( f, "id", "" );
    if ( !ID.matcher( id ).matches() || !ids.add( id ) ) {
      throw new InlineTables.Invalid( "Each filter needs its own short id of letters, digits, - and _." );
    }
    String kind = Json.text( f, "kind", "" );
    if ( !FILTER_KINDS.contains( kind ) ) {
      throw new InlineTables.Invalid( "Unknown filter kind " + clip( kind ) + "." );
    }
    String level = Json.text( f, "level", "" );
    level( level, Json.text( f, "hierarchy", "" ), cube );
    text( f.path( "caption" ), "A filter's caption" );
    switch ( kind ) {
      case "members":
        oneOf( f.path( "mode" ), Set.of( "include", "exclude" ), "A filter's mode", true );
        JsonNode members = f.path( "members" );
        if ( !members.isArray() || members.size() > MAX_VALUES ) {
          throw new InlineTables.Invalid( "A filter lists at most " + MAX_VALUES + " members." );
        }
        for ( JsonNode v : members ) {
          if ( !v.path( "u" ).isTextual() && !v.path( "c" ).isTextual() ) {
            throw new InlineTables.Invalid( "A filter member needs a name." );
          }
          text( v.path( "u" ), "A filter member" );
          text( v.path( "c" ), "A filter member" );
        }
        break;
      case "captions":
        oneOf( f.path( "mode" ), Set.of( "include", "exclude" ), "A filter's mode", true );
        JsonNode caps = f.path( "captions" );
        if ( !caps.isArray() || caps.size() > MAX_VALUES ) {
          throw new InlineTables.Invalid( "A filter lists at most " + MAX_VALUES + " captions." );
        }
        for ( JsonNode c : caps ) {
          if ( !c.isTextual() ) {
            throw new InlineTables.Invalid( "A filter caption must be text." );
          }
          text( c, "A filter caption" );
        }
        break;
      case "contains":
        if ( !f.path( "text" ).isTextual() ) {
          throw new InlineTables.Invalid( "A text filter needs its text." );
        }
        text( f.path( "text" ), "A filter's text" );
        if ( !f.path( "negate" ).isMissingNode() && !f.path( "negate" ).isNull() && !f.path( "negate" ).isBoolean() ) {
          throw new InlineTables.Invalid( "A text filter's negate must be on or off." );
        }
        break;
      case "topN":
        oneOf( f.path( "mode" ), Set.of( "top", "bottom" ), "A top/bottom filter's mode", true );
        count( f.path( "count" ), "A filter's count" );
        filterMeasure( f, cube );
        break;
      case "lastN":
        oneOf( f.path( "from" ), Set.of( "last", "first" ), "A first/last filter's direction", true );
        count( f.path( "count" ), "A filter's count" );
        filterMeasure( f, cube );
        break;
      case "measure":
        filterMeasure( f, cube );
        oneOf( f.path( "op" ), OPS, "A measure filter's comparison", true );
        JsonNode values = f.path( "values" );
        int need = "BETWEEN".equals( f.path( "op" ).asText() ) ? 2 : 1;
        if ( !values.isArray() || values.size() < need || values.size() > 2 ) {
          throw new InlineTables.Invalid( "A measure filter needs " + need + " number" + ( need == 1 ? "" : "s" ) + "." );
        }
        for ( JsonNode v : values ) {
          number( v, "A filter value" );
        }
        break;
      default: // relativeDate
        count( f.path( "count" ), "A date filter's count" );
        if ( !f.path( "includeCurrent" ).isBoolean() ) {
          throw new InlineTables.Invalid( "A date filter says whether it includes the current period." );
        }
        Level lv = cube.levels.get( level );
        String df = Json.text( f, "dateFormat", "" );
        if ( lv == null || lv.dateFormat == null || !lv.dateFormat.equals( df ) ) {
          throw new InlineTables.Invalid( "The level " + clip( level ) + " has no such date format." );
        }
        for ( LocalDate d : new LocalDate[] { LocalDate.of( 2000, 1, 1 ), LocalDate.of( 2000, 12, 31 ) } ) {
          if ( !NAME_CHAIN.matcher( Periods.format( df, d ) ).matches() ) {
            throw new InlineTables.Invalid( "The level " + clip( level ) + "'s date format doesn't name members." );
          }
        }
        JsonNode asOf = f.path( "asOf" );
        if ( !asOf.isMissingNode() && !asOf.isNull() && !asOf.isTextual() ) {
          throw new InlineTables.Invalid( "A date filter's as-of date is written yyyy-mm-dd." );
        }
        if ( asOf.isTextual() && !asOf.asText().isEmpty() ) {
          try {
            if ( !DATE.matcher( asOf.asText() ).matches() ) {
              throw new java.time.format.DateTimeParseException( "format", asOf.asText(), 0 );
            }
            LocalDate.parse( asOf.asText() );
          } catch ( java.time.format.DateTimeParseException e ) {
            throw new InlineTables.Invalid( "A date filter's as-of date is written yyyy-mm-dd." );
          }
        }
        break;
    }
  }

  private static void filterMeasure( JsonNode f, Cube cube ) throws InlineTables.Invalid {
    String measure = Json.text( f, "measure", "" );
    if ( !cube.measures.contains( measure ) ) {
      throw new InlineTables.Invalid( "The filter's measure " + clip( measure ) + " isn't one of this cube's." );
    }
  }

  private static void oneOf( JsonNode v, Set<String> allowed, String what ) throws InlineTables.Invalid {
    oneOf( v, allowed, what, false );
  }

  /** A word from a fixed list; an absent value is fine unless {@code required}. */
  static void oneOf( JsonNode v, Set<String> allowed, String what, boolean required ) throws InlineTables.Invalid {
    if ( v.isMissingNode() || v.isNull() ) {
      if ( required ) {
        throw new InlineTables.Invalid( what + " is missing." );
      }
      return;
    }
    if ( !v.isTextual() || !allowed.contains( v.asText() ) ) {
      throw new InlineTables.Invalid( what + " must be one of " + String.join( ", ", new java.util.TreeSet<>( allowed ) ) + "." );
    }
  }

  /** Free text the query quotes: short, and with nothing that looks like a parameter marker. */
  static void text( JsonNode v, String what ) throws InlineTables.Invalid {
    if ( v.isMissingNode() || v.isNull() ) {
      return;
    }
    if ( !v.isTextual() ) {
      throw new InlineTables.Invalid( what + " must be text." );
    }
    String s = v.asText();
    if ( s.length() > MAX_TEXT ) {
      throw new InlineTables.Invalid( what + " is too long." );
    }
    if ( s.contains( "/*" ) || s.contains( "*/" ) ) {
      throw new InlineTables.Invalid( what + " can't hold /* or */." );
    }
  }

  static void count( JsonNode v, String what ) throws InlineTables.Invalid {
    if ( !v.isNumber() || !Double.isFinite( v.asDouble() ) || v.asDouble() < 1 || v.asDouble() > MAX_COUNT ) {
      throw new InlineTables.Invalid( what + " is a number from 1 to " + MAX_COUNT + "." );
    }
  }

  static void number( JsonNode v, String what ) throws InlineTables.Invalid {
    if ( !v.isNumber() || !Double.isFinite( v.asDouble() ) || Math.abs( v.asDouble() ) > MAX_NUMBER || v.asDouble() != 0 && Math.abs( v.asDouble() ) < 1e-6 ) {
      throw new InlineTables.Invalid( what + " must be a number between -1e15 and 1e15." );
    }
  }

  /** A list of dashboard parameter values ({u, c}), as the query would quote them. */
  static void paramValues( JsonNode values, String what ) throws InlineTables.Invalid {
    if ( !values.isArray() || values.size() > MAX_VALUES ) {
      throw new InlineTables.Invalid( what + " lists at most " + MAX_VALUES + " values." );
    }
    for ( JsonNode v : values ) {
      if ( !v.path( "u" ).isTextual() ) {
        throw new InlineTables.Invalid( what + " has a value without a name." );
      }
      text( v.path( "u" ), what );
      text( v.path( "c" ), what );
    }
  }

  static void level( String level, String hierarchy, Cube cube ) throws InlineTables.Invalid {
    String of = cube.levelHierarchy.get( level );
    if ( of == null ) {
      throw new InlineTables.Invalid( "The level " + clip( level ) + " isn't one of this cube's." );
    }
    if ( !of.equals( hierarchy ) ) {
      throw new InlineTables.Invalid( "The level " + clip( level ) + " isn't in " + clip( hierarchy ) + "." );
    }
  }

  /** The MDX must read the spec's cube (the browser builds it from the spec, as for a saved .xview). */
  static void checkMdx( String mdx, String cube ) throws InlineTables.Invalid {
    if ( mdx == null || mdx.isBlank() || mdx.length() > MAX_MDX ) {
      throw new InlineTables.Invalid( "The chart's query is missing or too long." );
    }
    Pattern from = Pattern.compile( "\\bFROM\\s*\\[" + Pattern.quote( cube.replace( "]", "]]" ) ) + "\\]", Pattern.CASE_INSENSITIVE );
    if ( !from.matcher( mdx ).find() ) {
      throw new InlineTables.Invalid( "The chart's query doesn't read its cube." );
    }
  }

  /** The most cells a view gets: a pivot table more than a chart. Decided here, never by the client. */
  static int cap( JsonNode query ) {
    return "table".equals( Json.text( query.path( "spec" ), "view", "" ) ) ? PIVOT_CELLS : CHART_POINTS;
  }

  /**
   * The cell set cut to {@code cap} cells: columns first if they alone are more, then rows. Adds {@code truncated}
   * and {@code cap}.
   */
  static ObjectNode capped( JsonNode cs, int cap ) {
    ObjectNode out = cs.isObject() ? ( (ObjectNode) cs ).deepCopy() : Json.MAPPER.createObjectNode();
    JsonNode columns = out.path( "columns" );
    JsonNode rows = out.path( "rows" );
    JsonNode cells = out.path( "cells" );
    int cols = Math.max( 1, columns.size() );
    int keepCols = Math.min( cols, cap );
    int keepRows = Math.max( 1, cap / keepCols );
    boolean cut = cols > keepCols || rows.size() > keepRows;
    if ( cut ) {
      if ( columns.isArray() && columns.size() > keepCols ) {
        ArrayNode c = Json.MAPPER.createArrayNode();
        for ( int i = 0; i < keepCols; i++ ) {
          c.add( columns.get( i ) );
        }
        out.set( "columns", c );
      }
      if ( rows.isArray() && rows.size() > keepRows ) {
        ArrayNode r = Json.MAPPER.createArrayNode();
        for ( int i = 0; i < keepRows; i++ ) {
          r.add( rows.get( i ) );
        }
        out.set( "rows", r );
      }
      if ( cells.isArray() ) {
        ArrayNode kept = Json.MAPPER.createArrayNode();
        int n = rows.size() == 0 ? cells.size() : Math.min( cells.size(), keepRows );
        for ( int i = 0; i < n; i++ ) {
          JsonNode row = cells.get( i );
          ArrayNode k = Json.MAPPER.createArrayNode();
          for ( int j = 0; j < row.size() && j < keepCols; j++ ) {
            k.add( row.get( j ) );
          }
          kept.add( k );
        }
        out.set( "cells", kept );
      }
    }
    out.put( "truncated", cut );
    out.put( "cap", cap );
    return out;
  }

  static String clip( String s ) {
    return s.length() > 60 ? s.substring( 0, 60 ) + "…" : s;
  }
}
