package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Widgets built in the dashboard, run on the server for PDFs and schedules (CWBA-308). A schedule runs as its owner,
 * so the .xboard's definition is never trusted beyond what that owner could run: every widget is checked exactly as
 * the builder's endpoints check it ({@link InlineTables} for tables, {@link InlineCharts} for cube charts,
 * {@link InlineModelCharts} for charts on a model), against the source as the owner reads it, and capped the same way.
 *
 * <p>Tables and model charts are built and run here. A cube chart is run from a snapshot the server builds itself
 * from the checked spec (CWBA-350, {@link InlineExec}); the analytics plugin applies the schedule's parameters to it.
 * The MDX the dashboard saved for the widget is not used.</p>
 */
final class InlineWidgets {
  private InlineWidgets() {
  }

  /** A widget that can't run, with a line for the PDF. */
  static final class Refused extends Exception {
    Refused( String message ) {
      super( message );
    }
  }

  static final String NO_ACCESS = "You don't have access to this data.";

  /**
   * The dashboard's member filters on a table or model chart: each binding to a model column with values in this run
   * becomes an IN filter (by the member's key when the binding matches keys, else by caption), as the browser does.
   */
  static ArrayNode filters( JsonNode widget, StudioParams params ) {
    ArrayNode out = Json.MAPPER.createArrayNode();
    for ( JsonNode b : widget.path( "bindings" ) ) {
      JsonNode t = b.path( "target" );
      if ( !"metaColumn".equals( Json.text( t, "kind", "" ) ) ) {
        continue;
      }
      List<StudioParams.Value> vals = params.get( Json.text( b, "parameter", "" ) );
      if ( vals == null || vals.isEmpty() ) {
        continue;
      }
      boolean byKey = "key".equals( Json.text( b, "match", "" ) );
      ObjectNode f = out.addObject().put( "column", Json.text( t, "column", "" ) ).put( "op", "IN" );
      ArrayNode v = f.putArray( "values" );
      for ( StudioParams.Value x : vals ) {
        v.add( byKey && x.u != null && x.u.endsWith( "]" ) ? x.u.substring( x.u.lastIndexOf( '[' ) + 1, x.u.length() - 1 ) : x.c != null ? x.c : x.u );
      }
    }
    return out;
  }

  /** A table built in the dashboard: checked, built and run here, as {@code POST /builder/table} with its 5,000 rows. */
  static TableData table( JsonNode widget, StudioParams params, BuilderResource.Reports reports ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineTables.source( query );
      Map<String, JsonNode> model = model( reports, src );
      ObjectNode body = InlineTables.body( query, model, filters( widget, params ), InlineTables.TABLE_ROWS );
      JsonNode res = InlineTables.capped( reports.run( body ), InlineTables.rows( query, InlineTables.TABLE_ROWS ), InlineTables.TABLE_ROWS );
      // the columns in the body's order: groups, then columns
      JsonNode spec = query.path( "spec" );
      List<String[]> cols = new ArrayList<>();
      spec.path( "groups" ).forEach( g -> cols.add( new String[] { Json.text( g, "caption", Json.text( g, "column", "" ) ), Json.text( g, "column", "" ), "NONE",
        Json.text( model.get( Json.text( g, "column", "" ) ), "dataType", "" ) } ) );
      spec.path( "columns" ).forEach( c -> cols.add( new String[] { Json.text( c, "caption", Json.text( c, "column", "" ) ), Json.text( c, "column", "" ),
        Json.text( c, "aggregation", "NONE" ), Json.text( model.get( Json.text( c, "column", "" ) ), "dataType", "" ) } ) );
      TableData t = new TableData();
      for ( String[] c : cols ) {
        t.headers.add( c[0] );
        t.keys.add( c[1] );
        t.numeric.add( !"NONE".equals( c[2] ) || c[3].matches( "(?i)NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT" ) );
      }
      rows( t, res.path( "rows" ), cols.size() );
      t.truncated = res.path( "truncated" ).asBoolean( false );
      t.view = "table";
      return t;
    } catch ( InlineTables.Invalid e ) {
      throw new Refused( e.getMessage() );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( e.status == 403 ? NO_ACCESS : "The table couldn't be run." );
    }
  }

  /** A chart on a model: checked, built and run here, as {@code POST /builder/model-chart}, at most 1,000 points. */
  static TableData modelChart( JsonNode widget, StudioParams params, BuilderResource.Reports reports ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineModelCharts.source( query );
      InlineModelCharts.Plan plan = InlineModelCharts.plan( query, model( reports, src ), filters( widget, params ) );
      JsonNode res = reports.run( plan.body );
      JsonNode spec = query.path( "spec" );
      TableData t = new TableData();
      spec.path( "dimensions" ).forEach( d -> {
        t.headers.add( Json.text( d, "caption", Json.text( d, "column", "" ) ) );
        t.keys.add( null );
        t.numeric.add( false );
      } );
      for ( String[] m : plan.measures ) {
        t.headers.add( m[2] );
        t.keys.add( m[0] + "|" + m[1] );
        t.numeric.add( true );
      }
      t.labelColumns = plan.dimensions.size();
      JsonNode in = res.path( "rows" );
      rows( t, in, t.headers.size(), plan.rows );
      t.truncated = in.size() > plan.rows;
      t.view = Json.text( widget, "viewOverride", Json.text( spec, "view", "column" ) );
      return t;
    } catch ( InlineTables.Invalid e ) {
      throw new Refused( e.getMessage() );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( e.status == 403 ? NO_ACCESS : "The chart couldn't be run." );
    }
  }

  /**
   * A cube chart's or KPI tile's file for the analytics plugin: the inline spec, checked against the cube as the owner
   * reads it, with a snapshot ({@code exec}) the server builds from that spec and the dashboard's parameters
   * ({@link InlineExec}). The snapshot the dashboard saved in {@code exec.widgets[id]} is never read, so what it holds
   * can't change what runs. A widget that can't be built is refused with the reason, which the PDF prints.
   */
  static ObjectNode cubeChartFile( JsonNode widget, JsonNode dash, BuilderResource.Cubes cubes, LocalDate today ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineCharts.source( query );
      InlineCharts.Cube cube;
      try {
        cube = new InlineCharts.Cube( cubes.describe( src[0], src[1] ) );
      } catch ( PluginQueries.Failure e ) {
        throw new Refused( NO_ACCESS );
      }
      InlineCharts.check( query, cube );
      ObjectNode file = ( (ObjectNode) query.path( "spec" ) ).deepCopy();
      file.set( "exec", InlineExec.build( widget, dash, cube, today ) );
      return file;
    } catch ( InlineTables.Invalid e ) {
      throw new Refused( e.getMessage() );
    }
  }

  /** A cube chart's table cut at the endpoint's cap: 1,000 points for a chart, 5,000 cells for a pivot table. */
  static TableData capCube( TableData t, JsonNode widget ) {
    int cap = InlineCharts.cap( widget.path( "query" ) );
    int values = Math.max( 1, t.headers.size() - t.labelColumns );
    int keep = Math.max( 1, cap / values );
    if ( t.rows.size() > keep ) {
      t.rows.subList( keep, t.rows.size() ).clear();
      t.truncated = true;
    }
    return t;
  }

  private static Map<String, JsonNode> model( BuilderResource.Reports reports, String[] src ) throws Refused {
    try {
      return InlineTables.columns( reports.describe( src[0], src[1] ) );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( NO_ACCESS );
    }
  }

  private static void rows( TableData t, JsonNode in, int width ) {
    rows( t, in, width, Integer.MAX_VALUE );
  }

  private static void rows( TableData t, JsonNode in, int width, int max ) {
    for ( int i = 0; i < in.size() && i < max; i++ ) {
      JsonNode r = in.get( i );
      List<String> cells = new ArrayList<>();
      List<Object> raw = new ArrayList<>();
      for ( int j = 0; j < width; j++ ) {
        JsonNode v = r.path( j );
        if ( v.isNumber() ) {
          double d = v.asDouble();
          raw.add( d );
          cells.add( d == Math.rint( d ) && Math.abs( d ) < 1e15 ? String.format( "%,d", (long) d ) : String.format( "%,.2f", d ) );
        } else {
          raw.add( null );
          cells.add( v.isNull() || v.isMissingNode() ? "" : v.asText() );
        }
      }
      t.addRow( TableData.RowKind.DATA, cells, raw );
    }
  }
}
