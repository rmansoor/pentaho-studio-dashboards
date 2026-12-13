package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Widgets built in the dashboard, run on the server for PDFs and schedules (CWBA-308). A schedule runs as its owner,
 * so the .xboard's definition is never trusted beyond what that owner could run: every widget is checked exactly as
 * the builder's endpoints check it ({@link InlineTables} for tables, {@link InlineCharts} for cube charts,
 * {@link InlineModelCharts} for charts on a model), against the source as the owner reads it, and capped the same way.
 *
 * <p>Tables and model charts are built and run here. A cube chart runs the MDX snapshot the dashboard saved (as a
 * file widget does), after checking the spec against the cube and that the snapshot reads that cube; the analytics
 * plugin applies the schedule's parameters to it.</p>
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

  private static final java.util.regex.Pattern NUMERIC = java.util.regex.Pattern.compile( "(?i)NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT" );

  /** A table built in the dashboard: checked, built and run here, as {@code POST /builder/table} with its 5,000 rows. */
  static InlineTableData table( JsonNode widget, StudioParams params, BuilderResource.Reports reports ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineTables.source( query );
      Map<String, JsonNode> model = model( reports, src );
      ObjectNode body = InlineTables.body( query, model, filters( widget, params ), InlineTables.TABLE_ROWS );
      JsonNode res = InlineTables.capped( reports.run( body ), InlineTables.rows( query, InlineTables.TABLE_ROWS ), InlineTables.TABLE_ROWS );
      // the columns in the body's order: groups, then columns; each with what it shows (CWBA-351): its data type,
      // number or date format and own style, as the browser shows the table
      JsonNode spec = query.path( "spec" );
      InlineTableData t = new InlineTableData();
      List<String> types = new ArrayList<>();
      List<JsonNode> formats = new ArrayList<>();
      for ( JsonNode g : spec.path( "groups" ) ) {
        String column = Json.text( g, "column", "" );
        String type = Json.text( g, "dataType", Json.text( model.get( column ), "dataType", "" ) );
        t.headers.add( Json.text( g, "caption", column ) );
        t.keys.add( column );
        t.numeric.add( NUMERIC.matcher( type ).matches() );
        t.styles.add( null );
        types.add( type );
        formats.add( null );
      }
      for ( JsonNode c : spec.path( "columns" ) ) {
        String column = Json.text( c, "column", "" );
        String type = Json.text( c, "dataType", Json.text( model.get( column ), "dataType", "" ) );
        t.headers.add( Json.text( c, "caption", column ) );
        t.keys.add( column );
        t.numeric.add( !"NONE".equals( Json.text( c, "aggregation", "NONE" ) ) || NUMERIC.matcher( type ).matches() );
        t.styles.add( c.path( "style" ).isObject() ? c.path( "style" ) : null );
        types.add( type );
        formats.add( c.path( "format" ).isObject() ? c.path( "format" ) : null );
      }
      List<JsonNode> rows = new ArrayList<>();
      res.path( "rows" ).forEach( rows::add );
      for ( JsonNode r : rows ) {
        List<String> cells = new ArrayList<>();
        List<Object> raw = new ArrayList<>();
        for ( int j = 0; j < t.headers.size(); j++ ) {
          JsonNode v = r.path( j );
          raw.add( v.isNumber() ? v.asDouble() : null );
          cells.add( InlineTableStyle.text( v, types.get( j ), formats.get( j ) ) );
        }
        t.addRow( TableData.RowKind.DATA, cells, raw );
      }
      // conditional formatting over every row the table holds, as on screen, though the PDF shows the first ones
      t.effects.putAll( InlineTableStyle.evaluate( spec, rows ) );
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
   * A cube chart's file for the analytics plugin: the inline spec, checked against the cube as the owner reads it,
   * with the dashboard's saved MDX snapshot as its exec once that snapshot is shown to read the spec's cube.
   */
  static ObjectNode cubeChartFile( JsonNode widget, JsonNode snapshot, BuilderResource.Cubes cubes ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineCharts.source( query );
      JsonNode meta;
      try {
        meta = cubes.describe( src[0], src[1] );
      } catch ( PluginQueries.Failure e ) {
        throw new Refused( NO_ACCESS );
      }
      InlineCharts.check( query, new InlineCharts.Cube( meta ) );
      if ( !snapshot.isObject() ) {
        throw new Refused( "Save the dashboard again so this chart can run on the server." );
      }
      InlineCharts.checkMdx( Json.text( snapshot, "mdx", "" ), src[1] );
      String totals = Json.text( snapshot, "totalsMdx", "" );
      if ( !totals.isEmpty() ) {
        InlineCharts.checkMdx( totals, src[1] );
      }
      ObjectNode file = ( (ObjectNode) query.path( "spec" ) ).deepCopy();
      file.set( "exec", snapshot );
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
