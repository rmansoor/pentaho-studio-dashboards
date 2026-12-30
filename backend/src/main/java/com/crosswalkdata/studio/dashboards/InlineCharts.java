/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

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
  static final int MAX_MDX = 100_000;
  static final int MAX_NAME = 200;

  /** The catalog and cube an inline chart reads: checked enough to ask the analytics plugin to describe it. */
  static String[] source( JsonNode query ) throws InvalidSpec {
    if ( !query.isObject() || !"analysis".equals( Json.text( query, "kind", "" ) ) ) {
      throw new InvalidSpec( "Only charts on a cube can run here." );
    }
    JsonNode spec = query.path( "spec" );
    if ( !"analysis".equals( Json.text( spec, "kind", "" ) ) ) {
      throw new InvalidSpec( "That isn't a chart definition." );
    }
    return new String[] { name( spec, "catalog" ), name( spec, "cube" ) };
  }

  private static String name( JsonNode o, String key ) throws InvalidSpec {
    String v = Json.text( o, key, "" );
    if ( v.isBlank() || v.length() > MAX_NAME ) {
      throw new InvalidSpec( "The chart's " + key + " is missing or too long." );
    }
    return v;
  }

  /** The MDX must read the spec's cube (the browser builds it from the spec, as for a saved .xview). */
  static void checkMdx( String mdx, String cube ) throws InvalidSpec {
    if ( mdx == null || mdx.isBlank() || mdx.length() > MAX_MDX ) {
      throw new InvalidSpec( "The chart's query is missing or too long." );
    }
    Pattern from = Pattern.compile( "\\bFROM\\s*\\[" + Pattern.quote( cube.replace( "]", "]]" ) ) + "\\]", Pattern.CASE_INSENSITIVE );
    if ( !from.matcher( mdx ).find() ) {
      throw new InvalidSpec( "The chart's query doesn't read its cube." );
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
}
