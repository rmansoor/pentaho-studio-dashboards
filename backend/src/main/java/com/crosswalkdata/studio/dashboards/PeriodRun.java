/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The dashboard period on one widget of a scheduled PDF (CWBA-196). The browser saves each time-aware widget's
 * snapshot with an empty period marker (cube widgets) or a period filter without values (reports), and says where
 * in {@code exec.period}; here the marker or filter gets a window's dates, and a comparison window's result is put
 * beside the widget's own, as compare.ts does in the browser.
 */
final class PeriodRun {
  private PeriodRun() {
  }

  /** A bracketed MDX unique name, at least two parts: [Time].[Years]. */
  private static final Pattern UNIQUE_NAME = Pattern.compile( "^\\[(?:[^\\]]|\\]\\])*\\](?:\\.\\[(?:[^\\]]|\\]\\])*\\])+$" );
  private static final Pattern ONE_PART = Pattern.compile( "^\\[(?:[^\\]]|\\]\\])*\\]$" );

  /**
   * A copy of the snapshot with the period set to {@code w}. Cube widgets: the period marker in each MDX statement
   * becomes the window's periods of the bound level; reports: the period filter becomes BETWEEN the window's dates.
   * The period parameter's own definition is dropped, so the schedule's value can't overwrite the window.
   */
  static ObjectNode apply( JsonNode snap, Periods.Window w ) {
    ObjectNode out = snap.deepCopy();
    JsonNode period = snap.path( "period" );
    String param = Json.text( period, "param", "" );
    if ( !param.matches( "[\\w-]+" ) ) {
      throw new Json.BadRequest( "Invalid dashboard period" );
    }
    if ( "olap".equals( Json.text( period, "kind", "" ) ) ) {
      String level = Json.text( period, "level", "" );
      String hierarchy = Json.text( period, "hierarchy", "" );
      if ( !UNIQUE_NAME.matcher( level ).matches() || !( UNIQUE_NAME.matcher( hierarchy ).matches() || ONE_PART.matcher( hierarchy ).matches() )
        || !level.startsWith( hierarchy + "." ) ) {
        throw new Json.BadRequest( "Invalid dashboard period level" );
      }
      String set = Periods.memberSet( level, hierarchy, Periods.members( hierarchy, Json.text( period, "dateFormat", "" ), w ) );
      Pattern marker = Pattern.compile( "/\\*@p:" + Pattern.quote( param ) + "\\*/.*?/\\*@/p\\*/", Pattern.DOTALL );
      List<ObjectNode> queries = new ArrayList<>( List.of( out ) );
      out.path( "totals" ).forEach( q -> queries.add( (ObjectNode) q ) );
      for ( ObjectNode q : queries ) {
        for ( String key : new String[] { "mdx", "totalsMdx" } ) {
          if ( q.path( key ).isTextual() ) {
            q.put( key, marker.matcher( q.path( key ).asText() ).replaceAll( Matcher.quoteReplacement( set ) ) );
          }
        }
      }
    } else {
      for ( JsonNode f : out.path( "query" ).path( "filters" ) ) {
        if ( param.equals( Json.text( f, "param", null ) ) ) {
          ObjectNode filter = (ObjectNode) f;
          filter.remove( "param" );
          ArrayNode vals = filter.putArray( "values" );
          if ( w.from.equals( w.to ) ) {
            filter.put( "op", "EQUAL" );
            vals.add( w.from.toString() );
          } else {
            filter.put( "op", "BETWEEN" );
            vals.add( w.from.toString() ).add( w.to.toString() );
          }
        }
      }
    }
    if ( out.path( "params" ).isArray() ) {
      ArrayNode kept = out.putArray( "params" );
      snap.path( "params" ).forEach( p -> {
        if ( !param.equals( Json.text( p, "name", "" ) ) ) {
          kept.add( p );
        }
      } );
    }
    return out;
  }

  /**
   * The table with the comparison's numbers beside its own: one more column per numeric column, captioned
   * "Sales · last year", and with {@code delta} a change column per numeric column ("Sales change %"). Rows are matched
   * by their labels, or data rows by position when they are periods ({@code byPosition}: 2005 Q2 meets 2004 Q2);
   * totals meet totals. Columns are matched by caption, else by position (periods across the columns).
   */
  static TableData merge( TableData cur, TableData cmp, String label, boolean byPosition, boolean delta ) {
    List<Integer> cols = new ArrayList<>();
    for ( int i = cur.labelColumns; i < cur.headers.size(); i++ ) {
      if ( i < cur.numeric.size() && Boolean.TRUE.equals( cur.numeric.get( i ) ) ) {
        cols.add( i );
      }
    }
    List<Integer> cmpCols = new ArrayList<>();
    for ( int i = cmp.labelColumns; i < cmp.headers.size(); i++ ) {
      if ( i < cmp.numeric.size() && Boolean.TRUE.equals( cmp.numeric.get( i ) ) ) {
        cmpCols.add( i );
      }
    }
    int[] at = new int[ cols.size() ];
    for ( int k = 0; k < cols.size(); k++ ) {
      int j = cmp.headers.indexOf( cur.headers.get( cols.get( k ) ) );
      at[ k ] = j >= cmp.labelColumns ? j : k < cmpCols.size() ? cmpCols.get( k ) : -1;
    }

    TableData out = new TableData();
    out.title = cur.title;
    out.subtitle = cur.subtitle;
    out.labelColumns = cur.labelColumns;
    out.view = cur.view;
    out.truncated = cur.truncated;
    out.headers.addAll( cur.headers );
    out.numeric.addAll( cur.numeric );
    out.keys.addAll( cur.keys );
    while ( out.keys.size() < out.headers.size() ) {
      out.keys.add( null );
    }
    for ( int k = 0; k < cols.size(); k++ ) {
      int c = cols.get( k );
      // periods across the columns are the comparison's own (2004 beside 2005)
      String head = at[ k ] >= 0 && !cmp.headers.get( at[ k ] ).equals( cur.headers.get( c ) ) ? cmp.headers.get( at[ k ] ) : cur.headers.get( c );
      out.headers.add( head + " · " + label );
      out.numeric.add( true );
      out.keys.add( "cmp:" + cur.keys.get( c ) );
    }
    if ( delta ) {
      for ( int c : cols ) {
        // the PDF's built-in Helvetica has no Δ (the browser's "Sales Δ %")
        out.headers.add( cur.headers.get( c ) + " change %" );
        out.numeric.add( true );
        out.keys.add( "delta:" + cur.keys.get( c ) );
      }
    }

    Map<String, TableData.Row> byLabel = new HashMap<>();
    List<TableData.Row> cmpData = new ArrayList<>();
    TableData.Row cmpTotal = null;
    for ( TableData.Row r : cmp.rows ) {
      byLabel.putIfAbsent( r.kind + "|" + labelKey( r, cmp.labelColumns ), r );
      if ( r.kind == TableData.RowKind.DATA ) {
        cmpData.add( r );
      } else if ( r.kind == TableData.RowKind.TOTAL && cmpTotal == null ) {
        cmpTotal = r;
      }
    }
    int dataIndex = 0;
    for ( TableData.Row r : cur.rows ) {
      TableData.Row other;
      if ( r.kind == TableData.RowKind.DATA && byPosition ) {
        other = dataIndex < cmpData.size() ? cmpData.get( dataIndex ) : null;
        dataIndex++;
      } else if ( r.kind == TableData.RowKind.TOTAL ) {
        other = cmpTotal;
      } else {
        other = byLabel.get( r.kind + "|" + labelKey( r, cur.labelColumns ) );
      }
      List<String> cells = new ArrayList<>( r.cells );
      List<Object> raw = new ArrayList<>( r.raw );
      while ( cells.size() < cur.headers.size() ) {
        cells.add( "" );
      }
      while ( raw.size() < cur.headers.size() ) {
        raw.add( null );
      }
      List<Double> was = new ArrayList<>();
      for ( int k = 0; k < cols.size(); k++ ) {
        int j = at[ k ];
        Double v = other == null || j < 0 ? null : number( other, j );
        was.add( v );
        cells.add( v == null ? "" : j < other.cells.size() && !other.cells.get( j ).isEmpty() ? other.cells.get( j ) : fmt( v ) );
        raw.add( v );
      }
      if ( delta ) {
        for ( int k = 0; k < cols.size(); k++ ) {
          Double now = number( r, cols.get( k ) );
          Double before = was.get( k );
          Double change = now == null || before == null || before == 0 ? null : ( now - before ) / Math.abs( before );
          cells.add( change == null ? "" : pct( change ) );
          raw.add( change );
        }
      }
      out.addRow( r.kind, cells, raw );
    }
    return out;
  }

  /** One line per summed, counted or plain numeric report column: its total in both windows, with the change. */
  static List<String> reportTotals( JsonNode report, TableData cur, TableData cmp, String label ) {
    List<String> out = new ArrayList<>();
    for ( JsonNode c : report.path( "columns" ) ) {
      String agg = Json.text( c, "aggregation", "NONE" );
      if ( !"NUMERIC".equals( Json.text( c, "dataType", "" ) ) || !( "SUM".equals( agg ) || "COUNT".equals( agg ) || "NONE".equals( agg ) ) ) {
        continue;
      }
      String caption = Json.text( c, "caption", "" );
      int i = cur.headers.indexOf( caption );
      int j = cmp.headers.indexOf( caption );
      if ( i < 0 || j < 0 ) {
        continue;
      }
      double now = total( cur, i );
      double before = total( cmp, j );
      out.add( caption + ": " + fmt( now ) + " vs " + fmt( before ) + " " + label
        + ( before == 0 ? "" : " (" + pct( ( now - before ) / Math.abs( before ) ) + ")" ) );
    }
    return out;
  }

  private static double total( TableData t, int col ) {
    double sum = 0;
    for ( TableData.Row r : t.rows ) {
      Double v = r.kind == TableData.RowKind.DATA ? number( r, col ) : null;
      sum += v == null ? 0 : v;
    }
    return sum;
  }

  private static String labelKey( TableData.Row r, int labelColumns ) {
    return String.join( "\u0001", r.cells.subList( 0, Math.min( labelColumns, r.cells.size() ) ) );
  }

  private static Double number( TableData.Row row, int col ) {
    Object v = col < row.raw.size() ? row.raw.get( col ) : null;
    return v instanceof Number && Double.isFinite( ( (Number) v ).doubleValue() ) ? ( (Number) v ).doubleValue() : null;
  }

  private static String fmt( double v ) {
    return new DecimalFormat( Math.abs( v ) >= 100 ? "#,##0" : "#,##0.##" ).format( v );
  }

  /** "+12.3%", "-4%". */
  static String pct( double change ) {
    return ( change > 0 ? "+" : "" ) + new DecimalFormat( "#,##0.#" ).format( change * 100 ) + "%";
  }
}
