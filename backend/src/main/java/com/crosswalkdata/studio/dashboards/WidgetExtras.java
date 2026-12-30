/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.render.ChartExtras;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A widget's extras in the PDF (CWBA-795), as the dashboard draws them on screen: a chart's forecast, reference lines
 * and events (CWBA-168, chartExtrasFor in chartExtras.ts), and a table's trend per row and data bars (CWBA-793).
 */
final class WidgetExtras {
  private static final Pattern HEX = Pattern.compile( "#[0-9a-fA-F]{6}" );
  private static final Set<String> BARS = Set.of( "bar-red", "bar-green", "bar-blue" );
  private static final int MAX_REFERENCES = 20;
  private static final int MAX_EVENTS = 100;

  private WidgetExtras() {
  }

  /** The chart's extras: its forecast, its references (a parameter's value where one is named), the dashboard's events unless hidden; null for none. */
  static ChartExtras chart( JsonNode w, JsonNode dash, StudioParams params ) {
    JsonNode x = w.path( "chartExtras" );
    ChartExtras out = new ChartExtras();
    int periods = x.path( "forecast" ).path( "periods" ).asInt( 0 );
    if ( periods > 0 ) {
      out.forecastPeriods = Math.min( 36, periods );
      out.season = Math.max( 0, Math.min( 366, x.path( "forecast" ).path( "season" ).asInt( 0 ) ) );
    }
    for ( JsonNode r : x.path( "references" ) ) {
      if ( out.references.size() >= MAX_REFERENCES ) {
        break;
      }
      String parameter = Json.text( r, "parameter", null );
      Double value = parameter != null && !parameter.isEmpty() ? paramNumber( params, parameter )
        : r.path( "value" ).isNumber() ? r.path( "value" ).asDouble() : null;
      if ( value == null || !Double.isFinite( value ) ) {
        continue;
      }
      Double to = r.path( "to" ).isNumber() && Double.isFinite( r.path( "to" ).asDouble() ) ? r.path( "to" ).asDouble() : null;
      out.references.add( new ChartExtras.Reference( Json.text( r, "label", "" ), value, to, color( Json.text( r, "color", null ) ) ) );
    }
    if ( !( x.path( "events" ).isBoolean() && !x.path( "events" ).asBoolean() ) ) {
      for ( JsonNode e : dash.path( "events" ) ) {
        if ( out.events.size() >= MAX_EVENTS ) {
          break;
        }
        String at = Json.text( e, "at", "" );
        if ( !at.isEmpty() ) {
          out.events.add( new ChartExtras.Event( at, Json.text( e, "label", "" ) ) );
        }
      }
    }
    return out.isEmpty() ? null : out;
  }

  /** A parameter's value as a number (paramNumber in chartExtras.ts): its first value's key, else its caption; null when it isn't one. */
  static Double paramNumber( StudioParams params, String name ) {
    List<StudioParams.Value> v = params == null ? null : params.get( name );
    if ( v == null || v.isEmpty() ) {
      return null;
    }
    Double n = number( v.get( 0 ).u.isEmpty() ? v.get( 0 ).c : v.get( 0 ).u );
    return n != null ? n : number( v.get( 0 ).c );
  }

  private static Double number( String s ) {
    try {
      double d = Double.parseDouble( s.trim() );
      return Double.isFinite( d ) ? d : null;
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  private static Color color( String hex ) {
    return hex != null && HEX.matcher( hex ).matches() ? new Color( Integer.parseInt( hex.substring( 1 ), 16 ) ) : null;
  }

  /** The analysis with the widget's data bars on every measure (withBars in widgets.tsx); the same file when it has none. */
  static JsonNode withBars( JsonNode file, JsonNode w ) {
    String bars = Json.text( w.path( "tableExtras" ), "bars", "" );
    if ( !BARS.contains( bars ) || !file.path( "measures" ).isArray() || file.path( "measures" ).isEmpty() ) {
      return file;
    }
    ObjectNode copy = file.deepCopy();
    copy.path( "measures" ).forEach( m -> {
      if ( m instanceof ObjectNode o ) {
        o.put( "conditional", bars );
      }
    } );
    return copy;
  }

  /** The table's trend per row, when the widget asks for one. */
  static void trend( TableData t, JsonNode w ) {
    String trend = Json.text( w.path( "tableExtras" ), "trend", "" );
    if ( t.pivot != null && ( "line".equals( trend ) || "bar".equals( trend ) ) ) {
      t.pivot.trend = trend;
    }
  }
}
