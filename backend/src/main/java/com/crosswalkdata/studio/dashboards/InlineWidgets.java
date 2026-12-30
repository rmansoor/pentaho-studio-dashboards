/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.mdx.AnalysisCheck;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.mdx.SavedAnalysis;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

  /** What to say when a source is refused: the plugin's own sentence, which names the data model and who can help (CWBA-472). */
  static String noAccess( PluginQueries.Failure e ) {
    return e.status == 403 && e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : NO_ACCESS;
  }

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
      if ( InlineTotals.wanted( spec ) ) {
        // group and grand totals with their small charts (CWBA-797); exact ones only for a table that isn't cut short
        Map<Integer, Map<String, List<JsonNode>>> exact = Map.of();
        if ( !t.truncated ) {
          try {
            exact = InlineTotals.exactTotals( spec, body, reports );
          } catch ( PluginQueries.Failure e ) {
            exact = Map.of(); // those totals stay empty, as on screen while they can't load
          }
        }
        InlineTotals.apply( t, spec, rows, types, formats, exact );
      }
      t.view = "table";
      return t;
    } catch ( InvalidSpec e ) {
      throw new Refused( e.getMessage() );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( e.status == 403 ? noAccess( e ) : "The table couldn't be run." );
    }
  }

  static final String NO_FORMULAS = "This chart uses a metric on a model, which needs Studio Reporting. Ask an administrator.";

  /**
   * The query with each metric measure's current definition from the catalog (CWBA-804), or the query itself when it
   * uses no metric. Whatever formula or inputs a request carries are replaced, so only the catalog's run.
   */
  static JsonNode withModelMetrics( JsonNode query, java.util.function.Supplier<MetricCatalog> metrics ) throws InvalidSpec {
    boolean any = false;
    for ( JsonNode m : query.path( "spec" ).path( "measures" ) ) {
      any |= !Json.text( m, "metric", "" ).isEmpty();
    }
    if ( !any ) {
      return query;
    }
    ObjectNode q = query.deepCopy();
    for ( JsonNode m : q.path( "spec" ).path( "measures" ) ) {
      if ( m.isObject() && !Json.text( m, "metric", "" ).isEmpty() ) {
        ( (ObjectNode) m ).remove( java.util.List.of( "formula", "inputs" ) );
      }
    }
    metrics.get().resolveModel( (ObjectNode) q.path( "spec" ) );
    return q;
  }

  /** A chart on a model: checked, built and run here, as {@code POST /builder/model-chart}, at most 1,000 points. */
  static TableData modelChart( JsonNode widget, StudioParams params, BuilderResource.Reports reports ) throws Refused {
    return modelChart( widget, params, reports, MetricCatalog::server, InlineModelCharts.PLUGIN_FORMULAS );
  }

  static TableData modelChart( JsonNode widget, StudioParams params, BuilderResource.Reports reports, java.util.function.Supplier<MetricCatalog> metrics,
                               InlineModelCharts.Formulas formulas ) throws Refused {
    JsonNode query = widget.path( "query" );
    try {
      String[] src = InlineModelCharts.source( query );
      query = withModelMetrics( query, metrics );
      InlineModelCharts.Plan plan = InlineModelCharts.plan( query, model( reports, src ), filters( widget, params ) );
      // the inputs of the chart's metrics are dropped here: the table has the chart's own columns only
      JsonNode res = InlineModelCharts.measured( reports.run( plan.body ), plan, formulas );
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
    } catch ( InvalidSpec e ) {
      throw new Refused( e.getMessage() );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( e.status == 403 ? noAccess( e ) : e.status == 501 ? NO_FORMULAS : "The chart couldn't be run." );
    }
  }

  /**
   * A cube chart's or KPI tile's file for the analytics plugin: the inline spec, checked against the cube as the owner
   * reads it, with a snapshot ({@code exec}) the server builds from that spec and the dashboard's parameters
   * ({@link InlineExec}). The snapshot the dashboard saved in {@code exec.widgets[id]} is never read, so what it holds
   * can't change what runs. A widget that can't be built is refused with the reason, which the PDF prints.
   */
  static ObjectNode cubeChartFile( JsonNode widget, JsonNode dash, BuilderResource.Cubes cubes, LocalDate today ) throws Refused {
    return cubeChartFile( widget, dash, cubes, today, AnalysisCheck.Limits.CHART );
  }

  private static ObjectNode cubeChartFile( JsonNode widget, JsonNode dash, BuilderResource.Cubes cubes, LocalDate today, AnalysisCheck.Limits max ) throws Refused {
    return cubeChartFile( widget, dash, cubes, today, max, MetricCatalog::server );
  }

  /**
   * As above, with the metrics catalog to take metric formulas from (CWBA-160): each measure that names a metric gets
   * the metric's current formula before the spec is checked, so the run is always on today's definition. A metric that
   * is gone or on another cube refuses the widget ("A metric this widget uses isn't available.").
   */
  static ObjectNode cubeChartFile( JsonNode widget, JsonNode dash, BuilderResource.Cubes cubes, LocalDate today, AnalysisCheck.Limits max,
                                   java.util.function.Supplier<MetricCatalog> metrics ) throws Refused {
    JsonNode query = widget.path( "query" );
    if ( query.path( "spec" ).isObject() ) {
      boolean usesMetrics = false;
      for ( JsonNode m : query.path( "spec" ).path( "measures" ) ) {
        usesMetrics |= !Json.text( m, "metric", "" ).isEmpty();
      }
      if ( usesMetrics ) {
        ObjectNode w = widget.deepCopy();
        try {
          // as the user the run is for (a schedule's owner): a metric on a cube they can't read isn't available
          metrics.get().resolve( (ObjectNode) w.path( "query" ).path( "spec" ), ( cat, cube ) -> {
            try {
              cubes.describe( cat, cube );
              return true;
            } catch ( PluginQueries.Failure e ) {
              return false;
            }
          } );
        } catch ( InvalidSpec e ) {
          throw new Refused( e.getMessage() );
        }
        widget = w;
        query = w.path( "query" );
      }
    }
    try {
      String[] src = InlineCharts.source( query );
      CubeModel cube;
      try {
        cube = new CubeModel( cubes.describe( src[0], src[1] ) );
      } catch ( PluginQueries.Failure e ) {
        throw new Refused( noAccess( e ) );
      }
      AnalysisCheck.check( query.path( "spec" ), cube, max );
      ObjectNode file = ( (ObjectNode) query.path( "spec" ) ).deepCopy();
      file.set( "exec", InlineExec.build( widget, dash, cube, today ) );
      return file;
    } catch ( InvalidSpec e ) {
      throw new Refused( e.getMessage() );
    }
  }

  /**
   * The snapshot of a widget that shows a saved analysis, built now from the analysis and the widget's own filters and
   * period (CWBA-427), as the browser would show it. The query in the file and the snapshot in the dashboard aren't read.
   */
  static JsonNode savedAnalysis( JsonNode widget, JsonNode file, JsonNode dash, BuilderResource.Cubes cubes, LocalDate today ) throws Refused {
    try {
      SavedAnalysis.check( file, new CubeModel( cubes.describe( Json.text( file, "catalog", "" ), Json.text( file, "cube", "" ) ) ) );
    } catch ( InvalidSpec e ) {
      throw new Refused( e.getMessage() );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( noAccess( e ) );
    }
    ObjectNode built = widget.deepCopy();
    built.putObject( "query" ).put( "kind", "analysis" ).set( "spec", file );
    return cubeChartFile( built, dash, cubes, today, AnalysisCheck.Limits.SAVED ).path( "exec" );
  }

  /** What a reader is told when a copy saved with the dashboard ran and {@link #oldRows} gives it. */
  static final String OLD_COPY = "These rows may not match the screen, because they come from an older copy of the analysis. To fix it, save the analysis again, and then this dashboard.";

  /**
   * What to tell the reader about a widget whose query couldn't be built now (CWBA-446), or null when the rows of the
   * stored one are those of the screen. {@code snap} is the copy saved with the dashboard, if it has one; it says which
   * query the analysis held then ({@code from}, textHash in exec.ts).
   */
  static String oldRows( JsonNode widget, JsonNode file, JsonNode snap ) {
    JsonNode saved = file.path( "exec" );
    if ( !snap.isObject() ) {
      // it runs without the dashboard's filters or the tile's settings
      boolean plain = widget.path( "bindings" ).size() == 0 && Json.text( widget.path( "kpi" ), "measure", "" ).isEmpty();
      return !plain ? OLD_COPY : SavedAnalysis.mayDiffer( file, saved, List.of() ) ? SavedAnalysis.MAY_DIFFER : null;
    }
    if ( !snap.path( "from" ).isInt() || snap.path( "from" ).asInt() != Json.text( saved, "mdx", "" ).hashCode() ) {
      return OLD_COPY; // the analysis was changed since
    }
    // a filter of the dashboard takes the place of the analysis's own on the same level
    Set<String> levels = new HashSet<>();
    List<String> bound = new ArrayList<>();
    for ( JsonNode p : snap.path( "params" ) ) {
      if ( p.path( "allowAll" ).asBoolean( false ) ) {
        levels.add( Json.text( p, "level", "" ) );
        bound.add( Json.text( p, "hierarchy", "" ) );
      }
    }
    ObjectNode left = file.deepCopy();
    ArrayNode filters = left.putArray( "filters" );
    for ( JsonNode f : file.path( "filters" ) ) {
      boolean replaced = levels.contains( Json.text( f, "level", "" ) ) && Set.of( "members", "captions" ).contains( Json.text( f, "kind", "" ) );
      if ( !replaced ) {
        filters.add( f );
      }
    }
    return SavedAnalysis.mayDiffer( left, snap, bound ) ? OLD_COPY : null;
  }

  /** A cube chart's table cut at the endpoint's cap: 1,000 points for a chart, 5,000 cells for a pivot table. */
  static TableData capCube( TableData t, JsonNode widget ) {
    int cap = InlineCharts.cap( widget.path( "query" ) );
    int values = Math.max( 1, t.headers.size() - t.labelColumns );
    int keep = Math.max( 1, cap / values );
    if ( t.rows.size() > keep ) {
      t.rows.subList( keep, t.rows.size() ).clear();
      t.truncated = true;
      t.pivot = null; // it has every row, and totals over all of them
    }
    return t;
  }

  private static Map<String, JsonNode> model( BuilderResource.Reports reports, String[] src ) throws Refused {
    try {
      return InlineTables.columns( reports.describe( src[0], src[1] ) );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( noAccess( e ) );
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
