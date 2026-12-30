/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.AnalysisCheck;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.mdx.MdxBuilder;
import org.pentaho.studio.util.Json;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The execution snapshot of a cube chart or KPI tile built in the dashboard, made on the server (CWBA-350). It is a
 * Java copy of what the browser's {@code dashboardExec} makes for such a widget ({@code frontend/src/dashboard/exec.ts}
 * with {@code scenario.ts}, {@code time.ts} and {@code kpi.ts}): the MDX, the totals MDX, the parameters, the
 * dashboard period's window and marker, the what-if markers and, for a KPI tile, the KPI query. The snapshot the
 * dashboard saved is never read. {@code InlineCubeGoldenTest} checks it against the browser's own output.
 *
 * <p>The widget's spec must already have passed {@link InlineCharts#check}. What this adds checks the parts that
 * come from the dashboard, not the chart: the bindings, the period, the KPI settings and the parameter values.</p>
 */
final class InlineExec {
  private InlineExec() {
  }

  private static final Pattern NAME = Pattern.compile( "^\\[(?:[^\\]]|\\]\\])*\\](?:\\.\\[(?:[^\\]]|\\]\\])*\\])*$" );
  private static final Pattern PARAM = Pattern.compile( "[\\w-]+" );
  private static final Pattern SCENARIO_NUMBER = Pattern.compile( "^n:(-?\\d+(?:\\.\\d+)?)$" );
  private static final Map<String, Integer> UNIT_RANK = Map.of( "day", 4, "month", 3, "quarter", 2, "year", 1 );
  private static final Map<String, Integer> PER_YEAR = Map.of( "day", 365, "week", 52, "month", 12, "quarter", 4, "year", 1 );
  private static final Set<String> ROLLS_UP = Set.of( "SUM", "COUNT", "MIN", "MAX" );
  private static final Set<String> KPI_COMPARE = Set.of( "none", "previous", "yearAgo", "target" );

  private static String text( JsonNode v, String key ) {
    return Json.text( v, key, "" );
  }

  /**
   * The snapshot for an inline cube widget: the checked analysis with the dashboard's bindings, period and what-if
   * parameters. Throws, with the reason for the PDF, when the widget can't run as it is set up.
   */
  static ObjectNode build( JsonNode widget, JsonNode dash, CubeModel meta, LocalDate today ) throws InvalidSpec {
    JsonNode file = widget.path( "query" ).path( "spec" );
    String cube = text( file, "cube" );
    JsonNode time = dash.path( "time" ).isObject() ? dash.path( "time" ) : null;
    String timeParam = time == null ? "" : text( time, "parameter" );
    if ( time != null && !PARAM.matcher( timeParam ).matches() ) {
      throw new InvalidSpec( "The dashboard's period has an invalid name." );
    }
    JsonNode parameters = dash.path( "parameters" );
    boolean scenarios = false;
    for ( JsonNode p : parameters ) {
      scenarios |= "scenario".equals( text( p, "type" ) );
    }

    // the KPI tile's own settings, kept to the fields a KPI has
    boolean kpiTile = "kpi".equals( text( widget, "type" ) ) && !text( widget.path( "kpi" ), "measure" ).isEmpty();
    ObjectNode kpi = kpiTile ? kpiConfig( widget.path( "kpi" ) ) : null;

    // member parameters bound to levels of this cube
    List<MdxBuilder.Binding> bindings = new ArrayList<>();
    for ( JsonNode b : widget.path( "bindings" ) ) {
      String name = text( b, "parameter" );
      JsonNode target = b.path( "target" );
      if ( !memberParam( parameters, name, timeParam ) || !"olapLevel".equals( text( target, "kind" ) ) ) {
        continue;
      }
      if ( !PARAM.matcher( name ).matches() ) {
        throw new InvalidSpec( "A filter's parameter has an invalid name." );
      }
      AnalysisCheck.level( text( target, "level" ), text( target, "hierarchy" ), meta );
      AnalysisCheck.text( target.path( "caption" ), "A binding's caption" );
      JsonNode defaults = parameter( parameters, name ).path( "defaults" );
      AnalysisCheck.paramValues( defaults.isMissingNode() || defaults.isNull() ? Json.MAPPER.createArrayNode() : defaults, "The filter " + AnalysisCheck.clip( name ) );
      bindings.add( new MdxBuilder.Binding( name, label( parameters, name ), text( target, "level" ), text( target, "hierarchy" ), text( target, "caption" ),
        defaults.isArray() ? (ArrayNode) defaults.deepCopy() : Json.MAPPER.createArrayNode() ) );
    }

    String[] pl = time == null ? null : periodLevel( widget, timeParam, file, meta );
    // what-if references become markers the server fills with the schedule's number
    ObjectNode base = (ObjectNode) file.deepCopy();
    // set below, by the period only: it holds MDX, so a saved dashboard's own is never read
    base.path( "measures" ).forEach( m -> ( (ObjectNode) m ).remove( "window" ) );
    ArrayNode scenarioParams = Json.MAPPER.createArrayNode();
    if ( usesScenario( file ) ) {
      scenarioExec( base, dash, scenarioParams );
    }
    ObjectNode period = null;
    ObjectNode kpiNow = kpi;
    if ( time != null && pl != null ) {
      // no values: the server fills the marker with the window's periods
      bindings.add( new MdxBuilder.Binding( timeParam, label( parameters, timeParam ), pl[0], pl[1], pl[2], Json.MAPPER.createArrayNode() ) );
      base = windowMeasuresOver( base, pl[1], pl[0], "/*@p:" + timeParam + "*/{" + pl[0] + ".Members}/*@/p*/", "p-" + timeParam, meta );
      if ( kpiTile ) {
        kpiNow = periodKpiConfig( kpi );
      }
      boolean onRows = false;
      for ( JsonNode l : file.path( "rows" ) ) {
        onRows |= pl[1].equals( text( l, "hierarchy" ) );
      }
      period = Json.MAPPER.createObjectNode();
      period.put( "param", timeParam ).put( "kind", "olap" ).put( "level", pl[0] ).put( "hierarchy", pl[1] ).put( "dateFormat", pl[3] ).put( "onRows", onRows );
      if ( kpiTile ) {
        period.set( "kpi", kpiNow );
      }
    }

    ObjectNode spec;
    if ( kpiTile ) {
      String problem = kpiProblem( kpiNow, meta );
      if ( problem != null ) {
        throw new InvalidSpec( "This KPI tile can't run: " + problem );
      }
      spec = kpiSpec( base, meta, kpiNow );
    } else if ( base.path( "measures" ).size() > 0 ) {
      spec = base;
    } else {
      throw new InvalidSpec( "Add at least one measure" );
    }
    ObjectNode exec = MdxBuilder.analysisExec( spec, meta, cube, bindings, today );
    ArrayNode params = (ArrayNode) exec.path( "params" );
    scenarioParams.forEach( params::add );
    if ( period != null ) {
      exec.set( "period", period );
    }
    return exec;
  }

  // ------------------------------------------------------------------ the dashboard's parameters

  private static JsonNode parameter( JsonNode parameters, String name ) {
    for ( JsonNode p : parameters ) {
      if ( name.equals( text( p, "name" ) ) ) {
        return p;
      }
    }
    return Json.MAPPER.missingNode();
  }

  private static String label( JsonNode parameters, String name ) {
    String l = text( parameter( parameters, name ), "label" );
    return l.isEmpty() ? name : l;
  }

  /** A member-list parameter other than the dashboard period (the snapshot can't substitute other kinds). */
  private static boolean memberParam( JsonNode parameters, String name, String timeParam ) {
    JsonNode p = parameter( parameters, name );
    return !name.equals( timeParam ) && ( p.path( "type" ).isMissingNode() || p.path( "type" ).isNull() || "members".equals( p.path( "type" ).asText() ) );
  }

  // ------------------------------------------------------------------ what-if parameters (scenario.ts)

  static boolean usesScenario( JsonNode spec ) {
    for ( JsonNode m : spec.path( "measures" ) ) {
      if ( "calc".equals( text( m, "kind" ) ) && !MdxBuilder.scenarioRefs( text( m, "expression" ) ).isEmpty() ) {
        return true;
      }
    }
    return false;
  }

  /** The number a parameter holds ({@code n:5}), or null. */
  static Double scenarioNumber( JsonNode values ) {
    if ( !values.isArray() || values.size() != 1 ) {
      return null;
    }
    Matcher m = SCENARIO_NUMBER.matcher( text( values.get( 0 ), "u" ) );
    return m.matches() ? Double.valueOf( m.group( 1 ) ) : null;
  }

  private static double[] scenarioRange( JsonNode dash, String name ) {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      JsonNode p = w.path( "prompt" );
      if ( name.equals( text( p, "parameter" ) ) && "scenario".equals( text( p, "control" ) ) ) {
        JsonNode r = p.path( "range" );
        double min = finite( r.path( "min" ) ) ? r.path( "min" ).asDouble() : 0;
        double max = finite( r.path( "max" ) ) ? r.path( "max" ).asDouble() : 100;
        if ( min > max ) {
          double t = min;
          min = max;
          max = t;
        }
        return new double[] { min, min == max ? min + 1 : max };
      }
    }
    return null;
  }

  private static boolean finite( JsonNode v ) {
    return v.isNumber() && Double.isFinite( v.asDouble() );
  }

  /** A number as the browser's {@code n.toLocaleString()} writes it in en-US: grouped, at most 3 decimals. */
  static String localeNumber( double n ) {
    DecimalFormat f = new DecimalFormat( "#,##0.###", DecimalFormatSymbols.getInstance( Locale.US ) );
    f.setRoundingMode( RoundingMode.HALF_UP );
    return f.format( new BigDecimal( Double.toString( n ) ) );
  }

  static ObjectNode numberValue( double n ) throws InvalidSpec {
    return Json.MAPPER.createObjectNode().put( "u", "n:" + MdxBuilder.num( n ) ).put( "c", localeNumber( n ) );
  }

  /** A number node that prints as the browser's JSON does: whole numbers without a fraction. */
  static JsonNode numberNode( double n ) {
    return n == Math.rint( n ) && Math.abs( n ) < 1e15 ? Json.MAPPER.getNodeFactory().numberNode( (long) n ) : Json.MAPPER.getNodeFactory().numberNode( n );
  }

  /**
   * The analysis for a scheduled run: each reference to a dashboard what-if parameter becomes a marker holding its
   * default, which the server replaces with the schedule's number; adds the parameters' descriptions to {@code out}.
   */
  private static void scenarioExec( ObjectNode spec, JsonNode dash, ArrayNode out ) throws InvalidSpec {
    for ( JsonNode m : spec.path( "measures" ) ) {
      if ( !"calc".equals( text( m, "kind" ) ) || text( m, "expression" ).isEmpty() ) {
        continue;
      }
      ( (ObjectNode) m ).put( "expression", MdxBuilder.withScenarioRefs( text( m, "expression" ), ( name, fallback ) -> {
        JsonNode p = null;
        for ( JsonNode x : dash.path( "parameters" ) ) {
          if ( name.equals( text( x, "name" ) ) && "scenario".equals( text( x, "type" ) ) ) {
            p = x;
            break;
          }
        }
        if ( p == null ) {
          return MdxBuilder.mdxNumber( fallback );
        }
        double[] range = scenarioRange( dash, name );
        Double d = scenarioNumber( p.path( "defaults" ) );
        double value = d == null ? fallback : d;
        if ( range != null ) {
          value = Math.min( range[1], Math.max( range[0], value ) );
        }
        boolean known = false;
        for ( JsonNode x : out ) {
          known |= name.equals( text( x, "name" ) );
        }
        if ( !known ) {
          ObjectNode e = out.addObject();
          e.put( "name", name ).put( "label", label( dash.path( "parameters" ), name ) ).put( "type", "number" );
          e.putArray( "values" ).add( numberValue( value ) );
          if ( range != null ) {
            e.set( "min", numberNode( range[0] ) );
            e.set( "max", numberNode( range[1] ) );
          }
        }
        return "/*@p:" + name + "*/" + MdxBuilder.mdxNumber( value ) + "/*@/p*/";
      } ) );
    }
  }

  // ------------------------------------------------------------------ the dashboard period (time.ts)

  /** [level, hierarchy, caption, dateFormat] a period goes on in this widget, or null. */
  private static String[] periodLevel( JsonNode widget, String timeParam, JsonNode file, CubeModel meta ) throws InvalidSpec {
    JsonNode own = null;
    for ( JsonNode b : widget.path( "bindings" ) ) {
      if ( timeParam.equals( text( b, "parameter" ) ) ) {
        own = b.path( "target" );
        break;
      }
    }
    String level;
    String hierarchy;
    String caption;
    if ( own != null ) {
      if ( !"olapLevel".equals( text( own, "kind" ) ) ) {
        return null;
      }
      level = text( own, "level" );
      hierarchy = text( own, "hierarchy" );
      caption = text( own, "caption" );
      AnalysisCheck.text( own.path( "caption" ), "A binding's caption" );
      if ( meta.levels.containsKey( level ) ) {
        AnalysisCheck.level( level, hierarchy, meta );
      }
    } else {
      List<String> shown = new ArrayList<>();
      file.path( "rows" ).forEach( l -> shown.add( text( l, "hierarchy" ) ) );
      file.path( "columns" ).forEach( l -> shown.add( text( l, "hierarchy" ) ) );
      CubeModel.Level best = timeLevelOf( meta, shown );
      if ( best == null ) {
        return null;
      }
      level = best.uniqueName;
      hierarchy = best.hierarchy;
      caption = best.hierarchyCaption + " \u203a " + best.caption;
    }
    CubeModel.Level l = meta.levels.get( level );
    return l == null || l.dateFormat == null ? null : new String[] { level, hierarchy, caption, l.dateFormat };
  }

  /** The finest dated level of the cube's time hierarchies, preferring a hierarchy the widget shows (timeLevelOf). */
  static CubeModel.Level timeLevelOf( CubeModel meta, List<String> shown ) {
    CubeModel.Level best = null;
    int bestScore = 0;
    for ( CubeModel.Level l : meta.levelList ) {
      String unit = l.dateFormat == null ? null : Periods.levelUnit( l.dateFormat );
      if ( unit == null || "week".equals( unit ) ) {
        continue;
      }
      int score = UNIT_RANK.get( unit ) + ( shown.contains( l.hierarchy ) ? 10 : 0 );
      if ( best == null || score > bestScore ) {
        best = l;
        bestScore = score;
      }
    }
    return best;
  }

  /**
   * Measures limited to the period's window for a widget that shows its time hierarchy on an axis (windowMeasuresOver):
   * each stored measure that rolls up becomes the aggregate over the window's periods inside the shown one.
   */
  static ObjectNode windowMeasuresOver( ObjectNode spec, String hierarchy, String level, String set, String filter, CubeModel meta ) {
    if ( !NAME.matcher( hierarchy ).matches() || !NAME.matcher( level ).matches() ) {
      return spec;
    }
    boolean shown = false;
    for ( String axis : new String[] { "rows", "columns" } ) {
      for ( JsonNode l : spec.path( axis ) ) {
        shown |= hierarchy.equals( text( l, "hierarchy" ) );
      }
    }
    if ( !shown ) {
      return spec;
    }
    String within = "Intersect(Descendants(" + hierarchy + ".CurrentMember, " + level + "), " + set + ")";
    ObjectNode out = spec.deepCopy();
    for ( JsonNode node : out.path( "measures" ) ) {
      ObjectNode m = (ObjectNode) node;
      if ( !"base".equals( text( m, "kind" ) ) || text( m, "base" ).isEmpty() ) {
        continue;
      }
      if ( !canWindow( meta, text( m, "base" ) ) ) {
        m.put( "caption", text( m, "caption" ) + " (whole periods)" );
      } else {
        m.put( "kind", "calc" ).put( "expression", "Aggregate(" + within + ", " + text( m, "base" ) + ")" );
        m.putObject( "window" ).put( "hierarchy", hierarchy ).put( "filter", filter ).put( "set", set );
      }
    }
    return out;
  }

  /** Whether a measure can be limited to the window: a known aggregator that rolls up (true when unknown). */
  static boolean canWindow( CubeModel meta, String base ) {
    String agg = meta.measureAggregators.get( base );
    return agg == null || agg.isEmpty() || ROLLS_UP.contains( agg.toUpperCase( Locale.ROOT ) );
  }

  /** A KPI tile's settings under the dashboard period: the period's total (no latest period, no sparkline). */
  static ObjectNode periodKpiConfig( ObjectNode kpi ) {
    ObjectNode out = kpi.deepCopy();
    out.remove( "compareLevel" );
    out.put( "sparkline", false );
    out.put( "compare", "target".equals( text( kpi, "compare" ) ) ? "target" : "none" );
    return out;
  }

  // ------------------------------------------------------------------ KPI tiles (kpi.ts)

  /** The KPI settings a tile has, checked. */
  static ObjectNode kpiConfig( JsonNode in ) throws InvalidSpec {
    ObjectNode out = Json.MAPPER.createObjectNode();
    out.put( "measure", text( in, "measure" ) );
    for ( String key : new String[] { "label", "compareLevel" } ) {
      if ( in.path( key ).isTextual() ) {
        AnalysisCheck.text( in.path( key ), "A KPI's " + key );
        out.put( key, in.path( key ).asText() );
      }
    }
    if ( !in.path( "compare" ).isMissingNode() ) {
      AnalysisCheck.oneOf( in.path( "compare" ), KPI_COMPARE, "A KPI's comparison", false );
      if ( in.path( "compare" ).isTextual() ) {
        out.put( "compare", in.path( "compare" ).asText() );
      }
    }
    if ( in.path( "target" ).isNumber() ) {
      out.set( "target", in.path( "target" ).deepCopy() );
    }
    if ( in.path( "sparkline" ).isBoolean() ) {
      out.put( "sparkline", in.path( "sparkline" ).asBoolean() );
    }
    if ( in.path( "higherIsBetter" ).isBoolean() ) {
      out.put( "higherIsBetter", in.path( "higherIsBetter" ).asBoolean() );
    }
    JsonNode t = in.path( "thresholds" );
    if ( t.isObject() && t.path( "good" ).isNumber() && t.path( "warn" ).isNumber() ) {
      out.set( "thresholds", Json.MAPPER.createObjectNode().set( "good", t.path( "good" ).deepCopy() ) );
      ( (ObjectNode) out.path( "thresholds" ) ).set( "warn", t.path( "warn" ).deepCopy() );
    }
    return out;
  }

  /** Levels a KPI can run over: every level below the top, time levels (with a date format) first. */
  static List<CubeModel.Level> timeLevels( CubeModel meta ) {
    List<CubeModel.Level> dated = new ArrayList<>();
    List<CubeModel.Level> plain = new ArrayList<>();
    for ( CubeModel.Level l : meta.levelList ) {
      if ( l.levelType.toLowerCase( Locale.ROOT ).contains( "all" ) || l.depth <= 0 ) {
        continue;
      }
      ( l.dateFormat != null ? dated : plain ).add( l );
    }
    dated.addAll( plain );
    return dated;
  }

  private static CubeModel.Level timeLevel( CubeModel meta, String uniqueName ) {
    for ( CubeModel.Level l : timeLevels( meta ) ) {
      if ( l.uniqueName.equals( uniqueName ) ) {
        return l;
      }
    }
    return null;
  }

  /** Periods back for "same period a year ago" on a level, from its date format; null when it can't be told. */
  static Integer periodsPerYear( CubeModel.Level level ) {
    String unit = level == null || level.dateFormat == null ? null : Periods.levelUnit( level.dateFormat );
    return unit == null ? null : PER_YEAR.get( unit );
  }

  /** Why a KPI configuration can't run as asked, or null. */
  static String kpiProblem( JsonNode kpi, CubeModel meta ) {
    String measure = text( kpi, "measure" );
    if ( measure.isEmpty() ) {
      return "Choose a measure.";
    }
    if ( !meta.measures.contains( measure ) ) {
      return "The measure is not in this cube.";
    }
    String compareLevel = text( kpi, "compareLevel" );
    String compare = text( kpi, "compare" );
    CubeModel.Level t = timeLevel( meta, compareLevel );
    if ( ( "previous".equals( compare ) || "yearAgo".equals( compare ) || kpi.path( "sparkline" ).asBoolean( false ) ) && compareLevel.isEmpty() ) {
      return "Choose a time level for comparisons and sparklines.";
    }
    if ( !compareLevel.isEmpty() && t == null ) {
      return "The time level is not in this cube.";
    }
    if ( "yearAgo".equals( compare ) && periodsPerYear( t ) == null ) {
      return "A year-ago comparison needs a year, quarter, month or day level.";
    }
    if ( "target".equals( compare ) && !finite( kpi.path( "target" ) ) ) {
      return "Enter a target.";
    }
    return null;
  }

  /** The analysis behind a KPI tile, derived from the widget's analysis (catalog, cube, filters). */
  static ObjectNode kpiSpec( ObjectNode file, CubeModel meta, JsonNode kpi ) {
    String measure = text( kpi, "measure" );
    CubeModel.Level t = timeLevel( meta, text( kpi, "compareLevel" ) );
    ObjectNode out = file.deepCopy();
    String label = text( kpi, "label" );
    if ( !label.isEmpty() ) {
      out.put( "title", label );
    }
    ArrayNode rows = out.putArray( "rows" );
    if ( t != null ) {
      rows.addObject().put( "level", t.uniqueName ).put( "hierarchy", t.hierarchy ).put( "caption", t.dimensionCaption + " \u203a " + t.caption );
    }
    out.putArray( "columns" );
    ArrayNode measures = out.putArray( "measures" );
    String known = meta.measureCaptions.get( measure );
    measures.addObject().put( "id", "kpi" ).put( "kind", "base" ).put( "base", measure ).put( "caption", !label.isEmpty() ? label : known != null && !known.isEmpty() ? known : "Value" );
    String compare = text( kpi, "compare" );
    Integer back = "previous".equals( compare ) ? Integer.valueOf( 1 ) : "yearAgo".equals( compare ) ? periodsPerYear( t ) : null;
    if ( t != null && back != null ) {
      ObjectNode m = measures.addObject();
      m.put( "id", "kpi_cmp" ).put( "kind", "trend" ).put( "base", measure ).put( "caption", "Compared with" );
      m.putObject( "trend" ).put( "type", "prev" ).put( "level", t.uniqueName ).put( "hierarchy", t.hierarchy ).put( "periods", back );
    }
    out.put( "view", "table" );
    ObjectNode options = out.has( "options" ) && out.path( "options" ).isObject() ? (ObjectNode) out.path( "options" ) : out.putObject( "options" );
    options.put( "showEmpty", false ).put( "grandTotalRows", false ).put( "grandTotalCols", false );
    out.remove( "exec" );
    return out;
  }
}
