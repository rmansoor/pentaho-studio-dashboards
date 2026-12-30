/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A built table's total rows in the PDF (CWBA-797), as layoutReport in reportModel.ts makes them on screen: a footer
 * under each group that asks for one and a grand total, each column showing its summary or, for a column with a small
 * chart (CWBA-99), that chart of the group's rows. Averages and distinct counts whose summary is the same aggregation
 * are the database's own figure (CWBA-522), from extra queries run like the table's own: as the caller, through the
 * reporting plugin, with the same filters, so they never count rows the caller can't see.
 */
final class InlineTotals {
  /** At most this many groups at one level get an exact total (TOTALS_GROUP_LIMIT). */
  static final int GROUP_LIMIT = 5000;
  private static final Set<String> EXACT = Set.of( "AVERAGE", "COUNT_DISTINCT" );
  /** The report templates' first chart colour (CHART_COLORS in reportCharts.ts). */
  private static final Map<String, Color> SPARK = Map.of( "corporate", new Color( 0x1F2A44 ) );
  private static final Color SPARK_DEFAULT = new Color( 0x3D4ED8 );

  private InlineTotals() {
  }

  /** summaryAllowed: sums and averages only of plain values, sums and counts; the least, the most and counts of anything. */
  static boolean allowed( String aggregation, String summary ) {
    if ( summary.equals( aggregation ) && EXACT.contains( aggregation ) ) {
      return true;
    }
    if ( !"SUM".equals( summary ) && !"AVERAGE".equals( summary ) ) {
      return true;
    }
    return aggregation.isEmpty() || "NONE".equals( aggregation ) || "SUM".equals( aggregation ) || "COUNT".equals( aggregation );
  }

  static String shown( JsonNode c ) {
    String summary = Json.text( c, "summary", "NONE" );
    return allowed( Json.text( c, "aggregation", "NONE" ), summary ) ? summary : "NONE";
  }

  static boolean exact( JsonNode c ) {
    return !c.hasNonNull( "calc" ) && EXACT.contains( Json.text( c, "aggregation", "NONE" ) )
      && Json.text( c, "summary", "NONE" ).equals( Json.text( c, "aggregation", "NONE" ) );
  }

  static String sparkType( JsonNode c ) {
    String type = Json.text( c.path( "sparkline" ), "type", "" );
    return "line".equals( type ) || "bar".equals( type ) ? type : null;
  }

  /** Whether the table has any total row to show. */
  static boolean wanted( JsonNode spec ) {
    for ( JsonNode c : spec.path( "columns" ) ) {
      if ( !"NONE".equals( shown( c ) ) || sparkType( c ) != null ) {
        return true;
      }
    }
    return false;
  }

  /** The exact totals by level (-1 for the grand total) and group path; a level cut short is left out. */
  static Map<Integer, Map<String, List<JsonNode>>> exactTotals( JsonNode spec, ObjectNode body, BuilderResource.Reports reports )
    throws PluginQueries.Failure {
    Map<Integer, Map<String, List<JsonNode>>> out = new HashMap<>();
    List<ObjectNode> exact = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for ( JsonNode c : spec.path( "columns" ) ) {
      String key = Json.text( c, "column", "" ) + "|" + Json.text( c, "aggregation", "" );
      if ( exact( c ) && seen.add( key ) ) {
        exact.add( Json.MAPPER.createObjectNode().put( "column", Json.text( c, "column", "" ) ).put( "aggregation", Json.text( c, "aggregation", "" ) ) );
      }
    }
    if ( exact.isEmpty() ) {
      return out;
    }
    for ( JsonNode f : spec.path( "filters" ) ) {
      String agg = f.path( "aggregation" ).isNull() ? "" : Json.text( f, "aggregation", "" );
      if ( !agg.isEmpty() && !"NONE".equals( agg ) ) {
        return out; // a coarser grouping would choose other rows
      }
    }
    JsonNode groups = spec.path( "groups" );
    List<Integer> levels = new ArrayList<>();
    for ( int d = 0; d < groups.size(); d++ ) {
      if ( groups.get( d ).path( "showSummary" ).asBoolean( false ) ) {
        levels.add( d );
      }
    }
    if ( spec.path( "options" ).path( "showGrandTotal" ).asBoolean( false ) ) {
      levels.add( -1 );
    }
    for ( int depth : levels ) {
      // the table's own query, as the table ran it (same source, same filters), grouped coarser
      ObjectNode q = body.deepCopy();
      q.put( "distinct", false ).put( "limit", GROUP_LIMIT );
      ArrayNode cols = q.putArray( "columns" );
      for ( int d = 0; d <= depth; d++ ) {
        cols.add( body.path( "columns" ).get( d ).deepCopy() );
      }
      exact.forEach( e -> cols.add( e.deepCopy() ) );
      q.putArray( "sorts" );
      JsonNode res = reports.run( q );
      JsonNode rows = res.path( "rows" );
      if ( res.path( "truncated" ).asBoolean( false ) || rows.size() >= GROUP_LIMIT ) {
        continue;
      }
      Map<String, List<JsonNode>> byPath = new HashMap<>();
      for ( JsonNode r : rows ) {
        List<String> path = new ArrayList<>();
        for ( int d = 0; d <= depth; d++ ) {
          path.add( key( r.path( d ) ) );
        }
        List<JsonNode> values = new ArrayList<>();
        for ( int i = depth + 1; i < r.size(); i++ ) {
          values.add( r.get( i ) );
        }
        byPath.put( String.join( "\u0000", path ), values );
      }
      out.put( depth, byPath );
    }
    return out;
  }

  private static String key( JsonNode v ) {
    return v == null || v.isNull() || v.isMissingNode() ? "(empty)" : v.asText();
  }

  /** summarize in reportModel.ts. */
  static Double summarize( List<JsonNode> values, String type ) {
    switch ( type ) {
      case "COUNT":
        return (double) values.stream().filter( v -> v != null && !v.isNull() && !v.isMissingNode() && !"".equals( v.asText( null ) ) ).count();
      case "COUNT_DISTINCT": {
        Set<String> distinct = new HashSet<>();
        values.stream().filter( v -> v != null && !v.isNull() && !v.isMissingNode() ).forEach( v -> distinct.add( v.toString() ) );
        return (double) distinct.size();
      }
      default:
        break;
    }
    List<Double> nums = new ArrayList<>();
    values.stream().filter( v -> v != null && v.isNumber() ).forEach( v -> nums.add( v.asDouble() ) );
    if ( nums.isEmpty() ) {
      return null;
    }
    return switch ( type ) {
      case "SUM" -> nums.stream().mapToDouble( Double::doubleValue ).sum();
      case "AVERAGE" -> nums.stream().mapToDouble( Double::doubleValue ).average().orElse( 0 );
      case "MINIMUM" -> nums.stream().mapToDouble( Double::doubleValue ).min().orElse( 0 );
      case "MAXIMUM" -> nums.stream().mapToDouble( Double::doubleValue ).max().orElse( 0 );
      default -> null;
    };
  }

  /** sparkPoints in ReportView.tsx: one per row, or summed over each run of rows with the same {@code by} value. */
  static List<Double> points( List<JsonNode> rows, int col, int by ) {
    List<Double> out = new ArrayList<>();
    JsonNode prev = null;
    boolean first = true;
    for ( JsonNode r : rows ) {
      JsonNode v = r.path( col );
      double n = v.isNumber() ? v.asDouble() : 0;
      JsonNode b = by >= 0 ? r.path( by ) : null;
      if ( by >= 0 && !first && Objects.equals( b, prev ) ) {
        out.set( out.size() - 1, out.get( out.size() - 1 ) + n );
      } else {
        out.add( n );
      }
      prev = b;
      first = false;
    }
    return out;
  }

  /**
   * Puts the total rows among the table's data rows ({@code rows}, the query's rows for its first data rows, groups
   * first). Cut-short tables total the rows they hold and get no exact totals, as on screen.
   */
  static void apply( InlineTableData t, JsonNode spec, List<JsonNode> rows, List<String> types, List<JsonNode> formats,
                     Map<Integer, Map<String, List<JsonNode>>> exact ) {
    if ( !wanted( spec ) ) {
      return;
    }
    JsonNode groups = spec.path( "groups" );
    int g = groups.size();
    List<JsonNode> cols = new ArrayList<>();
    spec.path( "columns" ).forEach( cols::add );
    t.sparkColor = SPARK.getOrDefault( Json.text( spec.path( "options" ), "template", "" ), SPARK_DEFAULT );
    for ( int i = 0; i < cols.size(); i++ ) {
      String type = sparkType( cols.get( i ) );
      if ( type != null ) {
        t.sparkTypes.put( g + i, type );
      }
    }
    List<TableData.Row> data = new ArrayList<>( t.rows );
    t.rows.clear();
    List<String[]> open = new ArrayList<>(); // {key, index of its first data row}
    int shown = data.size();
    for ( int r = 0; r <= shown; r++ ) {
      List<String> keys = new ArrayList<>();
      int level = 0;
      if ( r < shown ) {
        for ( int d = 0; d < g; d++ ) {
          keys.add( key( rows.get( r ).path( d ) ) );
        }
        while ( level < open.size() && open.get( level )[ 0 ].equals( keys.get( level ) ) ) {
          level++;
        }
      }
      while ( open.size() > level ) {
        String[] grp = open.remove( open.size() - 1 );
        int depth = open.size();
        if ( groups.get( depth ).path( "showSummary" ).asBoolean( false ) ) {
          List<String> path = new ArrayList<>();
          open.forEach( o -> path.add( o[ 0 ] ) );
          path.add( grp[ 0 ] );
          String label = footer( groups.get( depth ), grp[ 0 ] );
          foot( t, TableData.RowKind.GROUP, label, rows.subList( Integer.parseInt( grp[ 1 ] ), r ), g, cols, types, formats,
            exact.get( depth ) == null ? null : exact.get( depth ).get( String.join( "\u0000", path ) ), depth );
        }
      }
      if ( r == shown ) {
        break;
      }
      for ( int d = level; d < g; d++ ) {
        open.add( new String[] { keys.get( d ), String.valueOf( r ) } );
      }
      t.rows.add( data.get( r ) );
    }
    if ( spec.path( "options" ).path( "showGrandTotal" ).asBoolean( false ) && !rows.isEmpty() ) {
      Map<String, List<JsonNode>> grand = exact.get( -1 );
      foot( t, TableData.RowKind.TOTAL, "Grand total", rows.subList( 0, shown ), g, cols, types, formats, grand == null ? null : grand.get( "" ), -1 );
    }
  }

  /** footerText: the group's own label with {value}, else "<value> total". */
  static String footer( JsonNode group, String value ) {
    String own = Json.text( group, "footerLabel", "" ).trim();
    return own.isEmpty() ? value + " total" : own.replace( "{value}", value );
  }

  private static void foot( InlineTableData t, TableData.RowKind kind, String label, List<JsonNode> rows, int g, List<JsonNode> cols,
                            List<String> types, List<JsonNode> formats, List<JsonNode> exactValues, int depth ) {
    int width = g + cols.size();
    List<String> cells = new ArrayList<>();
    List<Object> raw = new ArrayList<>();
    for ( int j = 0; j < width; j++ ) {
      cells.add( "" );
      raw.add( null );
    }
    Map<Integer, List<Double>> sparks = new LinkedHashMap<>();
    Set<String> exactSeen = new HashSet<>();
    List<String> exactKeys = new ArrayList<>();
    for ( JsonNode c : cols ) {
      String k = Json.text( c, "column", "" ) + "|" + Json.text( c, "aggregation", "" );
      if ( exact( c ) && exactSeen.add( k ) ) {
        exactKeys.add( k );
      }
    }
    for ( int i = 0; i < cols.size(); i++ ) {
      JsonNode c = cols.get( i );
      int j = g + i;
      if ( sparkType( c ) != null ) {
        String by = Json.text( c.path( "sparkline" ), "by", "" );
        int bi = -1;
        for ( int k = 0; k < cols.size() && !by.isEmpty(); k++ ) {
          if ( by.equals( Json.text( cols.get( k ), "column", "" ) ) ) {
            bi = g + k;
            break;
          }
        }
        sparks.put( j, points( rows, j, bi ) );
        continue;
      }
      Double v;
      if ( exact( c ) ) {
        int at = exactKeys.indexOf( Json.text( c, "column", "" ) + "|" + Json.text( c, "aggregation", "" ) );
        JsonNode e = exactValues == null || at < 0 || at >= exactValues.size() ? null : exactValues.get( at );
        v = e != null && e.isNumber() ? e.asDouble() : null;
      } else {
        List<JsonNode> values = new ArrayList<>();
        rows.forEach( r -> values.add( r.path( j ) ) );
        v = summarize( values, shown( c ) );
      }
      if ( v != null ) {
        raw.set( j, v );
        cells.set( j, InlineTableStyle.text( DoubleNode.valueOf( v ), "NUMERIC", formats.get( j ) ) );
      }
    }
    // the label in the first column, unless it holds a value (as ci === 0 on screen)
    if ( cells.get( 0 ).isEmpty() ) {
      cells.set( 0, label );
    }
    t.addRow( kind, cells, raw );
    if ( !sparks.isEmpty() ) {
      t.sparks.put( t.rows.size() - 1, sparks );
    }
  }
}
