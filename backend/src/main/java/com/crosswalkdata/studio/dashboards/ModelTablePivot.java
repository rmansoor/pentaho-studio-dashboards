/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.render.CellFormats;
import org.pentaho.studio.render.PivotLayout;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A model chart shown as a table, laid out as the screen lays it out (CWBA-798; reshape and drawingSpec in
 * modelChart.ts): the x dimension and the others on rows, the colour dimension's members across, each with every
 * measure. The PDF needs that layout to draw the widget's trend per row and data bars (CWBA-793) as the screen does.
 */
final class ModelTablePivot {
  private static final Set<String> BARS = Set.of( "bar-red", "bar-green", "bar-blue" );

  private ModelTablePivot() {
  }

  /** Whether the widget asks for a trend or data bars on its table. */
  static boolean wanted( JsonNode widget ) {
    JsonNode x = widget.path( "tableExtras" );
    String trend = Json.text( x, "trend", "" );
    return "line".equals( trend ) || "bar".equals( trend ) || BARS.contains( Json.text( x, "bars", "" ) );
  }

  /**
   * The layout of {@code t}, the model chart's flat rows (its dimensions in the spec's order, then its measures), with
   * the widget's data bars on every measure and its trend set.
   */
  static PivotLayout layout( TableData t, JsonNode spec, JsonNode widget ) {
    List<String> dims = new ArrayList<>();
    spec.path( "dimensions" ).forEach( d -> dims.add( Json.text( d, "column", "" ) ) );
    int nDims = t.labelColumns;
    int nMeasures = t.headers.size() - nDims;
    String xCol = Json.text( spec.path( "encoding" ), "x", "" );
    int x = Math.max( 0, dims.indexOf( xCol ) );
    String colorCol = Json.text( spec.path( "encoding" ), "color", "" );
    int color = colorCol.isEmpty() ? -1 : dims.indexOf( colorCol );
    if ( color == x || color >= nDims ) {
      color = -1;
    }
    List<Integer> rowDims = new ArrayList<>( List.of( x ) );
    for ( int i = 0; i < nDims; i++ ) {
      if ( i != x && i != color ) {
        rowDims.add( i );
      }
    }

    // rows and series in the order they first appear, as reshape does
    Map<String, List<String>> rowLabels = new LinkedHashMap<>();
    List<String> series = new ArrayList<>();
    Map<String, TableData.Row> at = new LinkedHashMap<>();
    for ( TableData.Row r : t.rows ) {
      if ( r.kind != TableData.RowKind.DATA ) {
        continue;
      }
      List<String> labels = new ArrayList<>();
      rowDims.forEach( i -> labels.add( i < r.cells.size() ? r.cells.get( i ) : "" ) );
      String rk = String.join( "\u0001", labels );
      rowLabels.putIfAbsent( rk, labels );
      String s = color < 0 ? "" : r.cells.get( color );
      if ( !series.contains( s ) ) {
        series.add( s );
      }
      at.putIfAbsent( rk + "\u0002" + s, r );
    }

    PivotLayout p = new PivotLayout();
    rowDims.forEach( i -> p.labels.add( t.headers.get( i ) ) );
    List<String> measureNames = t.headers.subList( nDims, t.headers.size() );
    if ( color >= 0 ) {
      List<PivotLayout.Head> heads = new ArrayList<>();
      series.forEach( s -> heads.add( new PivotLayout.Head( s, nMeasures ) ) );
      p.heads.add( heads );
    }
    if ( color < 0 || nMeasures > 1 ) {
      p.measures = new ArrayList<>();
      for ( String s : series ) {
        p.measures.addAll( measureNames );
      }
    }
    for ( String s : series ) {
      for ( String m : measureNames ) {
        p.names.add( color < 0 ? m : s + " / " + m );
      }
    }
    p.totalColumns = new ArrayList<>(); // the screen's model tables have no totals

    int width = series.size() * nMeasures;
    double[] min = new double[ width ];
    double[] max = new double[ width ];
    java.util.Arrays.fill( min, Double.POSITIVE_INFINITY );
    java.util.Arrays.fill( max, Double.NEGATIVE_INFINITY );
    List<List<PivotLayout.Cell>> grid = new ArrayList<>();
    for ( String rk : rowLabels.keySet() ) {
      List<PivotLayout.Cell> cells = new ArrayList<>();
      for ( int si = 0; si < series.size(); si++ ) {
        TableData.Row r = at.get( rk + "\u0002" + series.get( si ) );
        for ( int mi = 0; mi < nMeasures; mi++ ) {
          PivotLayout.Cell c = new PivotLayout.Cell();
          int j = nDims + mi;
          Object v = r == null || j >= r.raw.size() ? null : r.raw.get( j );
          if ( v instanceof Number n && Double.isFinite( n.doubleValue() ) ) {
            c.value = n.doubleValue();
            int col = si * nMeasures + mi;
            min[ col ] = Math.min( min[ col ], c.value );
            max[ col ] = Math.max( max[ col ], c.value );
          }
          c.text = r == null || j >= r.cells.size() || r.cells.get( j ) == null ? "" : r.cells.get( j );
          cells.add( c );
        }
      }
      grid.add( cells );
    }
    String bars = Json.text( widget.path( "tableExtras" ), "bars", "" );
    int g = 0;
    for ( Map.Entry<String, List<String>> e : rowLabels.entrySet() ) {
      PivotLayout.Row row = new PivotLayout.Row();
      row.kind = "data";
      row.labels.addAll( e.getValue() );
      row.cells.addAll( grid.get( g++ ) );
      if ( BARS.contains( bars ) ) {
        for ( int col = 0; col < row.cells.size(); col++ ) {
          PivotLayout.Cell c = row.cells.get( col );
          if ( c.value != null ) {
            CellFormats.style( c, bars, min[ col ], max[ col ] );
          }
        }
      }
      p.rows.add( row );
    }
    String trend = Json.text( widget.path( "tableExtras" ), "trend", "" );
    p.trend = "line".equals( trend ) || "bar".equals( trend ) ? trend : null;
    return p;
  }
}
