package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

import java.util.HashMap;
import java.util.HashSet;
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

  /** The cube's names as the analytics plugin describes them to this user. */
  static final class Cube {
    final Set<String> measures = new HashSet<>();
    final Map<String, String> levelHierarchy = new HashMap<>();
    final Set<String> hierarchies = new HashSet<>();

    Cube( JsonNode meta ) {
      meta.path( "measures" ).forEach( m -> measures.add( Json.text( m, "uniqueName", "" ) ) );
      for ( JsonNode d : meta.path( "dimensions" ) ) {
        for ( JsonNode h : d.path( "hierarchies" ) ) {
          String hier = Json.text( h, "uniqueName", "" );
          hierarchies.add( hier );
          h.path( "levels" ).forEach( l -> levelHierarchy.put( Json.text( l, "uniqueName", "" ), hier ) );
        }
      }
      measures.remove( "" );
      levelHierarchy.remove( "" );
    }
  }

  /** Checks a chart's fields against the cube; throws with the first field it doesn't have. */
  static void check( JsonNode query, Cube cube ) throws InlineTables.Invalid {
    JsonNode spec = query.path( "spec" );
    for ( String axis : new String[] { "rows", "columns" } ) {
      JsonNode list = spec.path( axis );
      if ( !list.isArray() || list.size() > MAX_LEVELS ) {
        throw new InlineTables.Invalid( "A chart has at most " + MAX_LEVELS + " levels on its " + axis + "." );
      }
      for ( JsonNode l : list ) {
        level( Json.text( l, "level", "" ), Json.text( l, "hierarchy", "" ), cube );
      }
    }
    JsonNode measures = spec.path( "measures" );
    if ( !measures.isArray() || measures.size() == 0 || measures.size() > MAX_MEASURES ) {
      throw new InlineTables.Invalid( "A chart has one to " + MAX_MEASURES + " measures." );
    }
    for ( JsonNode m : measures ) {
      String kind = Json.text( m, "kind", "" );
      if ( !MEASURE_KINDS.contains( kind ) ) {
        throw new InlineTables.Invalid( "Unknown measure kind " + clip( kind ) + "." );
      }
      String base = Json.text( m, "base", "" );
      if ( ( "base".equals( kind ) || !base.isEmpty() ) && !cube.measures.contains( base ) ) {
        throw new InlineTables.Invalid( "The measure " + clip( base ) + " isn't one of this cube's." );
      }
      if ( Json.text( m, "expression", "" ).length() > MAX_EXPRESSION ) {
        throw new InlineTables.Invalid( "A calculated measure's expression is too long." );
      }
      JsonNode trend = m.path( "trend" );
      if ( trend.isObject() ) {
        level( Json.text( trend, "level", "" ), Json.text( trend, "hierarchy", "" ), cube );
      }
    }
    JsonNode filters = spec.path( "filters" );
    if ( !filters.isArray() || filters.size() > MAX_FILTERS ) {
      throw new InlineTables.Invalid( "A chart has at most " + MAX_FILTERS + " filters." );
    }
    for ( JsonNode f : filters ) {
      String lvl = Json.text( f, "level", "" );
      if ( !lvl.isEmpty() ) {
        level( lvl, Json.text( f, "hierarchy", "" ), cube );
      }
      String measure = Json.text( f, "measure", "" );
      if ( !measure.isEmpty() && !cube.measures.contains( measure ) ) {
        throw new InlineTables.Invalid( "The filter's measure " + clip( measure ) + " isn't one of this cube's." );
      }
    }
  }

  private static void level( String level, String hierarchy, Cube cube ) throws InlineTables.Invalid {
    String of = cube.levelHierarchy.get( level );
    if ( of == null ) {
      throw new InlineTables.Invalid( "The level " + clip( level ) + " isn't one of this cube's." );
    }
    if ( !hierarchy.isEmpty() && !of.equals( hierarchy ) ) {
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

  private static String clip( String s ) {
    return s.length() > 60 ? s.substring( 0, 60 ) + "…" : s;
  }
}
