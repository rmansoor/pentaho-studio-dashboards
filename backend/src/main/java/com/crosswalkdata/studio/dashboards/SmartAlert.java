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
import org.pentaho.studio.render.AlertRule;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Smart alerts on a dashboard widget (CWBA-158). A subscriber's own schedule of the dashboard carries one of two job
 * parameters:
 * <ul>
 *   <li>{@value #ANOMALY_PARAM}: {@code {"widget", "measure"?, "sensitivity": low|medium|high, "direction": up|down|both,
 *   "skipCurrent": true}}: tell me when a series' latest period is unusual ({@link AnomalyDetector});</li>
 *   <li>{@value #KPI_PARAM}: {@code {"widget", "op": GT|GTE|LT|LTE|EQ|NEQ, "value"}}: a KPI tile's latest value crosses
 *   a number.</li>
 * </ul>
 * The widget's own definition is run again as the run's user (the subscriber), with the same checks as in a PDF, over
 * the widget's time level with no dashboard period: one series per member of its other level. Nothing in the
 * dashboard's saved snapshot is used.
 */
final class SmartAlert {
  static final String ANOMALY_PARAM = "studioAnomaly";
  static final String KPI_PARAM = "studioKpiAlert";
  static final Set<String> OPS = Set.of( "GT", "GTE", "LT", "LTE", "EQ", "NEQ" );
  /** Periods of history read per series, and series per alert. */
  static final int MAX_PERIODS = 156;
  static final int MAX_SERIES = 200;

  /** What went wrong, in a sentence for the subscriber. */
  static final class Refused extends Exception {
    Refused( String message ) {
      super( message );
    }
  }

  /** The alert a schedule carries. */
  static final class Config {
    final String kind;
    final String widget;
    final String measure;
    final String sensitivity;
    final String direction;
    final boolean skipCurrent;
    final String op;
    final double value;

    private Config( String kind, String widget, String measure, String sensitivity, String direction, boolean skipCurrent, String op, double value ) {
      this.kind = kind;
      this.widget = widget;
      this.measure = measure;
      this.sensitivity = sensitivity;
      this.direction = direction;
      this.skipCurrent = skipCurrent;
      this.op = op;
      this.value = value;
    }

    boolean anomaly() {
      return "anomaly".equals( kind );
    }

    /** The alert as JSON, for the preview's answer. */
    ObjectNode json() {
      ObjectNode o = Json.MAPPER.createObjectNode().put( "kind", kind ).put( "widget", widget );
      if ( anomaly() ) {
        o.put( "sensitivity", sensitivity ).put( "direction", direction ).put( "skipCurrent", skipCurrent );
        if ( measure != null ) {
          o.put( "measure", measure );
        }
      } else {
        o.put( "op", op ).put( "value", value );
      }
      return o;
    }
  }

  private SmartAlert() {
  }

  /** The schedule's alert, or null when it has none. */
  static Config parse( Map<String, Object> jobParams ) throws Refused {
    Object a = jobParams.get( ANOMALY_PARAM );
    Object k = jobParams.get( KPI_PARAM );
    String s = text( a != null ? a : k );
    if ( s == null || s.isBlank() ) {
      return null;
    }
    try {
      return fromJson( a != null ? "anomaly" : "kpi", Json.parse( s ) );
    } catch ( RuntimeException e ) {
      throw new Refused( "The alert's settings couldn't be read." );
    }
  }

  static boolean present( Map<String, Object> jobParams ) {
    return jobParams.get( ANOMALY_PARAM ) != null || jobParams.get( KPI_PARAM ) != null;
  }

  private static String text( Object raw ) {
    if ( raw instanceof String[] ) {
      return ( (String[]) raw ).length > 0 ? ( (String[]) raw )[0] : null;
    }
    return raw == null ? null : String.valueOf( raw );
  }

  static Config fromJson( String kind, JsonNode n ) throws Refused {
    String widget = Json.text( n, "widget", "" );
    if ( widget.isEmpty() || widget.length() > 100 ) {
      throw new Refused( "The alert doesn't name a widget." );
    }
    if ( "anomaly".equals( kind ) ) {
      String sensitivity = Json.text( n, "sensitivity", "medium" );
      String direction = Json.text( n, "direction", "both" );
      if ( !Set.of( "low", "medium", "high" ).contains( sensitivity ) || !Set.of( "up", "down", "both" ).contains( direction ) ) {
        throw new Refused( "The alert's sensitivity or direction isn't one of the choices." );
      }
      String measure = Json.text( n, "measure", "" );
      return new Config( kind, widget, measure.isEmpty() || measure.length() > 100 ? null : measure, sensitivity, direction,
        n.path( "skipCurrent" ).asBoolean( true ), null, 0 );
    }
    String op = Json.text( n, "op", "" );
    if ( !OPS.contains( op ) || !n.path( "value" ).isNumber() || !Double.isFinite( n.path( "value" ).asDouble() ) ) {
      throw new Refused( "The alert needs a comparison and a number." );
    }
    return new Config( kind, widget, null, null, null, false, op, n.path( "value" ).asDouble() );
  }

  // ---- what to run ----

  /** The query an alert runs and how to read its rows. */
  static final class Plan {
    final ObjectNode spec;
    final boolean bySeries;
    final String seriesCaption;
    final String timeCaption;
    final String measureCaption;
    final int season;

    Plan( ObjectNode spec, boolean bySeries, String seriesCaption, String timeCaption, String measureCaption, int season ) {
      this.spec = spec;
      this.bySeries = bySeries;
      this.seriesCaption = seriesCaption;
      this.timeCaption = timeCaption;
      this.measureCaption = measureCaption;
      this.season = season;
    }
  }

  /**
   * The analysis the alert runs: the widget's measure by its other level (the series) and its time level, with the
   * widget's own filters, the latest {@link #MAX_PERIODS} periods, and no totals.
   */
  static Plan plan( Config c, JsonNode widget, JsonNode analysis, CubeModel cube ) throws Refused {
    List<JsonNode> levels = new ArrayList<>();
    analysis.path( "rows" ).forEach( levels::add );
    analysis.path( "columns" ).forEach( levels::add );
    ObjectNode measure;
    CubeModel.Level time = null;
    CubeModel.Level series = null;
    if ( c.anomaly() ) {
      measure = null;
      for ( JsonNode m : analysis.path( "measures" ) ) {
        if ( measure == null && ( c.measure == null || c.measure.equals( Json.text( m, "id", "" ) ) ) ) {
          measure = (ObjectNode) m.deepCopy();
        }
      }
      if ( measure == null ) {
        throw new Refused( "The widget has no such measure." );
      }
      for ( JsonNode l : levels ) {
        CubeModel.Level lv = cube.levels.get( Json.text( l, "level", "" ) );
        if ( lv == null ) {
          continue;
        }
        if ( time == null && isTime( lv ) ) {
          time = lv;
        }
      }
      for ( JsonNode l : levels ) {
        CubeModel.Level lv = cube.levels.get( Json.text( l, "level", "" ) );
        if ( lv != null && series == null && ( time == null || !lv.hierarchy.equals( time.hierarchy ) ) ) {
          series = lv;
        }
      }
      if ( time == null ) {
        throw new Refused( "Alerts on unusual changes need a chart with a time level, such as weeks or months." );
      }
    } else {
      JsonNode kpi = widget.path( "kpi" );
      String base = Json.text( kpi, "measure", "" );
      if ( !"kpi".equals( Json.text( widget, "type", "" ) ) || !cube.measures.contains( base ) ) {
        throw new Refused( "Threshold alerts are for KPI tiles." );
      }
      measure = Json.MAPPER.createObjectNode().put( "id", "kpi" ).put( "kind", "base" ).put( "base", base ).put( "caption", cube.measureCaption( base ) );
      String level = Json.text( kpi, "compareLevel", "" );
      time = level.isEmpty() ? null : cube.levels.get( level );
    }
    ObjectNode spec = (ObjectNode) analysis.deepCopy();
    ArrayNode rows = spec.putArray( "rows" );
    if ( series != null ) {
      rows.addObject().put( "level", series.uniqueName ).put( "hierarchy", series.hierarchy ).put( "caption", series.caption );
    }
    if ( time != null ) {
      rows.addObject().put( "level", time.uniqueName ).put( "hierarchy", time.hierarchy ).put( "caption", time.caption );
    }
    spec.putArray( "columns" );
    measure.remove( List.of( "sort", "totals", "trend", "conditional" ) );
    spec.putArray( "measures" ).add( measure );
    ArrayNode filters = spec.path( "filters" ).isArray() ? (ArrayNode) spec.path( "filters" ) : spec.putArray( "filters" );
    // filters that pick periods or rank rows belong to the widget's view, not to the history an alert needs
    for ( int i = filters.size() - 1; i >= 0; i-- ) {
      String k = Json.text( filters.get( i ), "kind", "" );
      boolean onTime = time != null && time.hierarchy.equals( Json.text( filters.get( i ), "hierarchy", "" ) );
      if ( Set.of( "topN", "lastN", "measure" ).contains( k ) || ( onTime && "relativeDate".equals( k ) ) ) {
        filters.remove( i );
      }
    }
    if ( time != null ) {
      String stored = "base".equals( Json.text( measure, "kind", "" ) ) ? Json.text( measure, "base", "" ) : firstStored( cube );
      filters.addObject().put( "id", "alert-history" ).put( "kind", "lastN" ).put( "from", "last" ).put( "count", MAX_PERIODS + 1 )
        .put( "measure", stored ).put( "level", time.uniqueName ).put( "hierarchy", time.hierarchy );
    }
    ObjectNode options = spec.path( "options" ).isObject() ? (ObjectNode) spec.path( "options" ) : spec.putObject( "options" );
    options.put( "grandTotalRows", false ).put( "grandTotalCols", false ).put( "showEmpty", false );
    spec.put( "view", "table" );
    spec.remove( "exec" );
    return new Plan( spec, series != null, series == null ? "" : series.caption, time == null ? "" : time.caption,
      Json.text( measure, "caption", "" ), time == null ? 0 : AnomalyDetector.season( time.levelType ) );
  }

  private static boolean isTime( CubeModel.Level lv ) {
    return lv.levelType != null && lv.levelType.startsWith( "Time" ) || lv.dateFormat != null;
  }

  private static String firstStored( CubeModel cube ) {
    return cube.measures.stream().filter( m -> !cube.averageOf.containsKey( m ) ).sorted().findFirst().orElse( cube.measures.iterator().next() );
  }

  // ---- running ----

  /** Where an alert's data comes from: the same plugins and checks as a PDF, as the run's user. */
  static final class Sources {
    final DashboardRenderer.TableSource tables;
    final DashboardRenderer.FileReader files;
    final BuilderResource.Cubes cubes;

    Sources( DashboardRenderer.TableSource tables, DashboardRenderer.FileReader files, BuilderResource.Cubes cubes ) {
      this.tables = tables;
      this.files = files;
      this.cubes = cubes;
    }

    static final Sources PLATFORM = new Sources( DashboardRenderer::runInOwningPlugin, DashboardRenderer::readRepositoryJson, BuilderResource.PLUGIN_CUBES );
  }

  /** What one evaluation found. */
  static final class Outcome {
    final Config config;
    final JsonNode widget;
    final Plan plan;
    final List<AnomalyDetector.Flag> flags = new ArrayList<>();
    /** For a KPI alert: the latest value and its period, when there is one. */
    Double kpiValue;
    String kpiPeriod;
    int seriesCount;

    Outcome( Config config, JsonNode widget, Plan plan ) {
      this.config = config;
      this.widget = widget;
      this.plan = plan;
    }

    boolean triggered() {
      return !flags.isEmpty();
    }
  }

  static JsonNode widget( JsonNode dash, String id ) throws Refused {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      if ( id.equals( Json.text( w, "id", "" ) ) ) {
        return w;
      }
    }
    throw new Refused( "The widget this alert watches is no longer on the dashboard." );
  }

  /** Runs the alert's query as the current user and evaluates it. */
  static Outcome evaluate( Config c, JsonNode dash, StudioParams schedule, Sources src, AnomalyDetector.Settings settings, LocalDate today ) throws Refused {
    JsonNode w = widget( dash, c.widget );
    JsonNode analysis;
    String path = Json.text( w, "path", "" );
    if ( !path.isEmpty() ) {
      try {
        analysis = src.files.read( path );
      } catch ( Exception e ) {
        throw new Refused( "The widget's analysis couldn't be read." );
      }
    } else if ( "analysis".equals( Json.text( w.path( "query" ), "kind", "" ) ) ) {
      analysis = w.path( "query" ).path( "spec" );
    } else {
      throw new Refused( "Alerts are for charts and KPI tiles on a cube." );
    }
    if ( !"analysis".equals( Json.text( analysis, "kind", "" ) ) ) {
      throw new Refused( "Alerts are for charts and KPI tiles on a cube." );
    }
    // metrics (CWBA-160) take their current formula, as the run's user can see them
    ObjectNode resolved = (ObjectNode) analysis.deepCopy();
    CubeModel cube;
    try {
      cube = new CubeModel( src.cubes.describe( Json.text( resolved, "catalog", "" ), Json.text( resolved, "cube", "" ) ) );
    } catch ( PluginQueries.Failure e ) {
      throw new Refused( InlineWidgets.noAccess( e ) );
    }
    Plan plan = plan( c, w, resolved, cube );
    // the widget as built in the dashboard, with this query and no dashboard period: the whole history counts
    ObjectNode built = w.deepCopy();
    built.remove( "path" );
    built.putObject( "query" ).put( "kind", "analysis" ).set( "spec", plan.spec );
    built.put( "type", "analysis" );
    ObjectNode board = dash.deepCopy();
    board.remove( "time" );
    ObjectNode file;
    try {
      file = InlineWidgets.cubeChartFile( built, board, src.cubes, today, AnalysisCheck.Limits.SAVED, MetricCatalog::server );
    } catch ( InlineWidgets.Refused e ) {
      throw new Refused( e.getMessage() );
    }
    TableData t;
    try {
      t = src.tables.run( file, DashboardRenderer.effectiveParams( board, schedule ) );
    } catch ( SecurityException e ) {
      throw new Refused( InlineWidgets.NO_ACCESS );
    } catch ( Exception e ) {
      throw new Refused( "The widget's data couldn't be read." );
    }
    Outcome o = new Outcome( c, w, plan );
    List<AnomalyDetector.Series> series = series( t, plan.bySeries, c.anomaly() && c.skipCurrent );
    o.seriesCount = series.size();
    if ( c.anomaly() ) {
      o.flags.addAll( AnomalyDetector.detect( series, plan.season, c.sensitivity, c.direction, settings ) );
    } else if ( !series.isEmpty() ) {
      AnomalyDetector.Series s = series.get( 0 );
      int last = s.values.size() - 1;
      while ( last >= 0 && s.values.get( last ) == null ) {
        last--;
      }
      if ( last >= 0 ) {
        o.kpiValue = s.values.get( last );
        o.kpiPeriod = s.periods.get( last );
        if ( holds( c.op, o.kpiValue, c.value ) ) {
          o.flags.add( new AnomalyDetector.Flag( plan.measureCaption, o.kpiPeriod, o.kpiValue, c.value, 0 ) );
        }
      }
    }
    return o;
  }

  static boolean holds( String op, double v, double limit ) {
    switch ( op ) {
      case "GT":
        return v > limit;
      case "GTE":
        return v >= limit;
      case "LT":
        return v < limit;
      case "LTE":
        return v <= limit;
      case "EQ":
        return v == limit;
      default:
        return v != limit;
    }
  }

  /**
   * The rows as series: with a series level, its first label column names the series and the next the period;
   * without, one series. The latest period is dropped when it's still under way ({@code skipCurrent}). At most
   * {@link #MAX_SERIES} series and {@link #MAX_PERIODS} periods each.
   */
  static List<AnomalyDetector.Series> series( TableData t, boolean bySeries, boolean skipCurrent ) {
    int vc = t.labelColumns;
    Map<String, List<String>> periods = new LinkedHashMap<>();
    Map<String, List<Double>> values = new LinkedHashMap<>();
    for ( TableData.Row r : t.rows ) {
      if ( r.kind != TableData.RowKind.DATA || r.cells.size() <= vc ) {
        continue;
      }
      String name = bySeries && vc >= 2 ? r.cells.get( 0 ) : "";
      String period = vc >= 1 ? r.cells.get( vc - 1 ) : "";
      if ( !values.containsKey( name ) && values.size() >= MAX_SERIES ) {
        continue;
      }
      periods.computeIfAbsent( name, k -> new ArrayList<>() ).add( period );
      Object raw = vc < r.raw.size() ? r.raw.get( vc ) : null;
      values.computeIfAbsent( name, k -> new ArrayList<>() ).add( raw instanceof Number ? ( (Number) raw ).doubleValue() : null );
    }
    List<AnomalyDetector.Series> out = new ArrayList<>();
    for ( Map.Entry<String, List<Double>> e : values.entrySet() ) {
      List<String> ps = periods.get( e.getKey() );
      List<Double> vs = e.getValue();
      int end = skipCurrent && vs.size() > 1 ? vs.size() - 1 : vs.size();
      int start = Math.max( 0, end - MAX_PERIODS );
      out.add( new AnomalyDetector.Series( e.getKey(), new ArrayList<>( ps.subList( start, end ) ), new ArrayList<>( vs.subList( start, end ) ) ) );
    }
    return out;
  }

  // ---- the message ----

  /** The written summary: plain text, one line per flagged series (at most 10). */
  static String summary( Outcome o, String dashboardTitle ) {
    String title = Json.text( o.widget, "title", "" );
    StringBuilder sb = new StringBuilder();
    if ( o.config.anomaly() ) {
      sb.append( o.flags.size() == 1 ? "One unusual value in " : o.flags.size() + " unusual values in " );
    } else {
      sb.append( "Alert in " );
    }
    sb.append( '"' ).append( title.isEmpty() ? o.plan.measureCaption : title ).append( "\" on the dashboard \"" ).append( dashboardTitle ).append( "\":" );
    int n = 0;
    for ( AnomalyDetector.Flag f : o.flags ) {
      if ( n++ == 10 ) {
        sb.append( "\n- and " ).append( o.flags.size() - 10 ).append( " more" );
        break;
      }
      sb.append( "\n- " );
      if ( !f.series.isEmpty() && o.plan.bySeries ) {
        sb.append( f.series ).append( ", " );
      }
      sb.append( f.period.isEmpty() ? "latest" : f.period ).append( ": " ).append( o.plan.measureCaption ).append( ' ' ).append( AlertRule.fmt( f.value ) );
      if ( o.config.anomaly() ) {
        double ratio = f.expected == 0 ? 0 : f.value / f.expected;
        sb.append( f.up() ? ", higher than the usual " : ", lower than the usual " ).append( AlertRule.fmt( round( f.expected ) ) );
        if ( ratio > 0 && ( ratio >= 1.5 || ratio <= 0.67 ) ) {
          sb.append( " (" ).append( AlertRule.fmt( Math.round( ratio * 10 ) / 10.0 ) ).append( "×)" );
        }
      } else {
        sb.append( " is " ).append( words( o.config.op ) ).append( ' ' ).append( AlertRule.fmt( o.config.value ) );
      }
    }
    return sb.toString();
  }

  private static double round( double d ) {
    double a = Math.abs( d );
    return a >= 100 ? Math.round( d ) : Math.round( d * 100 ) / 100.0;
  }

  static String words( String op ) {
    switch ( op ) {
      case "GT":
        return "above";
      case "GTE":
        return "at or above";
      case "LT":
        return "below";
      case "LTE":
        return "at or below";
      case "EQ":
        return "equal to";
      default:
        return "not equal to";
    }
  }
}
