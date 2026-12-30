/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Charts on a metadata model (CWBA-304): a grouped, aggregated query built on the server from a checked
 * {@code ModelChartSpec} (dimensions, measures with an aggregation, filters, sort, limit) and answered in the shape a
 * chart draws, a cell set: one column per measure, one row per group.
 *
 * <p>The query runs through the reporting plugin's metadata query in the user's session, so the model's row-level
 * security is part of the SQL it generates: a restricted user gets the aggregates of their own rows, never the
 * totals of rows they can't see. Sort and limit are in the query too, so a top-N is the real top N. The cap is
 * {@link #POINTS} points (groups × measures), decided here.</p>
 *
 * <p>A measure may be a certified metric on the model (CWBA-804), resolved first by
 * {@link MetricCatalog#resolveModel}: its inputs become extra aggregated columns of the same query (checked against
 * the model as the user reads it, like any measure, so a column the user can't see can't be an input), and its
 * formula is worked out per row by Studio Reporting ({@link Formulas}). {@link #measured} keeps only the dimensions
 * and the chart's own measures: the inputs never leave the server.</p>
 */
final class InlineModelCharts {
  private InlineModelCharts() {
  }

  static final int POINTS = 1000;
  static final int MAX_DIMENSIONS = 3;
  static final int MAX_MEASURES = 10;
  static final int MAX_FILTERS = 30;
  static final Set<String> MEASURE_AGGREGATIONS = Set.of( "SUM", "AVERAGE", "COUNT", "COUNT_DISTINCT", "MINIMUM", "MAXIMUM" );

  /** The domain and model a chart reads: checked enough to ask the reporting plugin to describe it. */
  static String[] source( JsonNode query ) throws InvalidSpec {
    if ( !query.isObject() || !"chart".equals( Json.text( query, "kind", "" ) ) ) {
      throw new InvalidSpec( "Only charts on a model can run here." );
    }
    JsonNode spec = query.path( "spec" );
    if ( !"modelChart".equals( Json.text( spec, "kind", "" ) ) ) {
      throw new InvalidSpec( "That isn't a model chart definition." );
    }
    JsonNode src = spec.path( "source" );
    String domain = Json.text( src, "domain", "" );
    String model = Json.text( src, "model", "" );
    if ( domain.isBlank() || model.isBlank() || domain.length() > InlineTables.MAX_NAME || model.length() > InlineTables.MAX_NAME ) {
      throw new InvalidSpec( "The chart's model is missing or too long." );
    }
    return new String[] { domain, model };
  }

  /** Works out a metric's formula on rows of its input values (Studio Reporting's {@code xtable.formula}). */
  interface Formulas {
    List<Double> evaluate( String formula, List<String> inputs, List<List<Object>> rows ) throws PluginQueries.Failure;
  }

  /** The reporting plugin's formula bean, in the caller's session (it reads no data; the values are given). */
  static final Formulas PLUGIN_FORMULAS = ( formula, inputs, rows ) -> {
    ObjectNode req = Json.MAPPER.createObjectNode();
    ObjectNode e = req.putObject( "evaluate" ).put( "formula", formula );
    ArrayNode in = e.putArray( "inputs" );
    inputs.forEach( in::add );
    ArrayNode rs = e.putArray( "rows" );
    for ( List<Object> r : rows ) {
      ArrayNode a = rs.addArray();
      r.forEach( v -> {
        if ( v instanceof Number ) {
          a.add( ( (Number) v ).doubleValue() );
        } else {
          a.addNull();
        }
      } );
    }
    JsonNode out = Json.parse( PluginQueries.run( "xtable.formula", req.toString() ) );
    List<Double> values = new ArrayList<>();
    out.path( "values" ).forEach( v -> values.add( v.isNumber() ? v.asDouble() : null ) );
    return values;
  };

  /** A metric measure's formula and where its inputs are in the query's result. */
  static final class MetricPlan {
    final String id;
    final String formula;
    final List<String> names = new ArrayList<>();
    final List<Integer> at = new ArrayList<>();

    MetricPlan( String id, String formula ) {
      this.id = id;
      this.formula = formula;
    }
  }

  /** What the query returns, in order: the dimensions, then the measures. */
  static final class Plan {
    final ObjectNode body;
    final List<String> dimensions = new ArrayList<>();
    final List<String[]> measures = new ArrayList<>(); // {column, aggregation, caption}; a metric: {metric:<id>, METRIC, caption}
    /** Per measure: where its value is in a result row, or -1 for a metric (see {@link #metrics}). */
    final List<Integer> at = new ArrayList<>();
    /** Per measure: its metric, or null. */
    final List<MetricPlan> metrics = new ArrayList<>();
    final int rows;

    Plan( ObjectNode body, int rows ) {
      this.body = body;
      this.rows = rows;
    }
  }

  /** Checks the chart against the model and builds the grouped query, with one more row than it shows. */
  static Plan plan( JsonNode query, Map<String, JsonNode> model, JsonNode dashboardFilters ) throws InvalidSpec {
    String[] src = source( query );
    JsonNode spec = query.path( "spec" );
    JsonNode dims = spec.path( "dimensions" );
    JsonNode measures = spec.path( "measures" );
    if ( !dims.isArray() || dims.size() > MAX_DIMENSIONS ) {
      throw new InvalidSpec( "A chart has at most " + MAX_DIMENSIONS + " dimensions." );
    }
    if ( !measures.isArray() || measures.size() == 0 || measures.size() > MAX_MEASURES ) {
      throw new InvalidSpec( "A chart has one to " + MAX_MEASURES + " measures." );
    }
    // groups × measures within the cap; a chart's own lower limit is kept
    int rowsCap = Math.max( 1, POINTS / measures.size() );
    JsonNode asked = spec.path( "limit" );
    int rows = Math.max( 1, Math.min( asked.isInt() && asked.asInt() > 0 ? asked.asInt() : rowsCap, rowsCap ) );
    ObjectNode body = Json.MAPPER.createObjectNode();
    body.put( "domain", src[0] ).put( "model", src[1] ).put( "distinct", false ).put( "limit", rows + 1 );
    Plan plan = new Plan( body, rows );
    ArrayNode cols = body.putArray( "columns" );
    Set<String> fields = new LinkedHashSet<>();
    for ( JsonNode d : dims ) {
      String column = InlineTables.field( d, model, "dimension" );
      if ( !fields.add( column ) ) {
        throw new InvalidSpec( "The dimension " + column + " is listed twice." );
      }
      plan.dimensions.add( column );
      cols.addObject().put( "column", column ).put( "aggregation", "NONE" );
    }
    // the query's columns after the dimensions: the chart's own measures, then the inputs of its metrics (an input
    // that is also one of the chart's measures is read once)
    Map<String, Integer> at = new java.util.HashMap<>();
    for ( JsonNode m : measures ) {
      if ( !Json.text( m, "metric", "" ).isEmpty() ) {
        continue;
      }
      String column = InlineTables.field( m, model, "measure" );
      String agg = Json.text( m, "agg", "" );
      if ( !MEASURE_AGGREGATIONS.contains( agg ) ) {
        throw new InvalidSpec( "A measure needs an aggregation: sum, average, count, count distinct, minimum or maximum." );
      }
      if ( !fields.add( column + "|" + agg ) ) {
        throw new InvalidSpec( "The measure " + column + " (" + agg + ") is listed twice." );
      }
      at.put( column + "|" + agg, cols.size() );
      cols.addObject().put( "column", column ).put( "aggregation", agg );
    }
    Set<String> metricIds = new java.util.HashSet<>();
    for ( JsonNode m : measures ) {
      String id = Json.text( m, "metric", "" );
      if ( id.isEmpty() ) {
        String key = InlineTables.field( m, model, "measure" ) + "|" + Json.text( m, "agg", "" );
        plan.measures.add( new String[] { key.substring( 0, key.lastIndexOf( '|' ) ), Json.text( m, "agg", "" ), Json.text( m, "caption", key.substring( 0, key.lastIndexOf( '|' ) ) ) } );
        plan.at.add( at.get( key ) );
        plan.metrics.add( null );
        continue;
      }
      if ( !metricIds.add( id ) ) {
        throw new InvalidSpec( "The metric " + Json.text( m, "caption", id ) + " is listed twice." );
      }
      String formula = Json.text( m, "formula", "" );
      JsonNode inputs = m.path( "inputs" );
      if ( formula.isEmpty() || !inputs.isArray() || inputs.isEmpty() ) {
        // not resolved from the catalog: never run a copy the widget carries
        throw new InvalidSpec( "A metric this widget uses isn't available." );
      }
      MetricPlan mp = new MetricPlan( id, formula );
      for ( JsonNode i : inputs ) {
        // as any measure: a column the user can't see in the model isn't there for them
        String column = InlineTables.field( i, model, "measure" );
        String agg = Json.text( i, "agg", "" );
        if ( !MEASURE_AGGREGATIONS.contains( agg ) ) {
          throw new InvalidSpec( "A metric's input needs an aggregation." );
        }
        Integer pos = at.get( column + "|" + agg );
        if ( pos == null ) {
          pos = cols.size();
          at.put( column + "|" + agg, pos );
          cols.addObject().put( "column", column ).put( "aggregation", agg );
        }
        mp.names.add( Json.text( i, "name", "" ) );
        mp.at.add( pos );
      }
      plan.measures.add( new String[] { "metric:" + id, "METRIC", Json.text( m, "caption", id ) } );
      plan.at.add( -1 );
      plan.metrics.add( mp );
    }
    ArrayNode filters = body.putArray( "filters" );
    int count = 0;
    for ( JsonNode list : new JsonNode[] { spec.path( "filters" ), dashboardFilters } ) {
      if ( list == null || list.isMissingNode() || list.isNull() ) {
        continue;
      }
      if ( !list.isArray() ) {
        throw new InvalidSpec( "Filters must be a list." );
      }
      for ( JsonNode f : list ) {
        if ( ++count > MAX_FILTERS ) {
          throw new InvalidSpec( "A chart has at most " + MAX_FILTERS + " filters." );
        }
        ObjectNode one = InlineTables.filter( f, model );
        if ( one != null ) {
          filters.add( one );
        }
      }
    }
    // sorts: what the chart asks (each a dimension or measure of this chart), else the dimensions in order
    ArrayNode sorts = body.putArray( "sorts" );
    JsonNode sort = spec.path( "sort" );
    if ( sort.isArray() && sort.size() > 0 ) {
      if ( sort.size() > MAX_DIMENSIONS + MAX_MEASURES ) {
        throw new InvalidSpec( "Too many sorts." );
      }
      for ( JsonNode s : sort ) {
        String field = Json.text( s, "field", "" );
        String agg = "NONE";
        if ( !plan.dimensions.contains( field ) ) {
          String[] m = plan.measures.stream().filter( x -> ( x[0] + "|" + x[1] ).equals( field ) || x[0].equals( field ) ).findFirst().orElse( null );
          if ( m == null ) {
            throw new InvalidSpec( "Sort by one of the chart's own dimensions or measures." );
          }
          if ( "METRIC".equals( m[1] ) ) {
            throw new InvalidSpec( "A chart can't be sorted by a metric yet: sort it by a dimension or another measure." );
          }
          agg = m[1];
          sorts.addObject().put( "column", m[0] ).put( "aggregation", agg ).put( "dir", s.path( "descending" ).asBoolean( false ) ? "DESC" : "ASC" );
          continue;
        }
        sorts.addObject().put( "column", field ).put( "aggregation", agg ).put( "dir", s.path( "descending" ).asBoolean( false ) ? "DESC" : "ASC" );
      }
    } else {
      plan.dimensions.forEach( d -> sorts.addObject().put( "column", d ).put( "aggregation", "NONE" ).put( "dir", "ASC" ) );
    }
    return plan;
  }

  /**
   * The reporting plugin's answer with each row cut to the dimensions and the chart's measures, in order, metrics
   * worked out: what {@link #cellSet} and a PDF read. The metrics' inputs are dropped here, so nothing that leaves the
   * server (a cell set, a PDF, an export) carries them.
   */
  static ObjectNode measured( JsonNode result, Plan plan, Formulas formulas ) throws PluginQueries.Failure {
    JsonNode in = result.path( "rows" );
    int dims = plan.dimensions.size();
    List<List<Double>> metricValues = new ArrayList<>();
    for ( MetricPlan mp : plan.metrics ) {
      if ( mp == null ) {
        metricValues.add( null );
        continue;
      }
      List<List<Object>> rows = new ArrayList<>( in.size() );
      for ( JsonNode r : in ) {
        List<Object> row = new ArrayList<>( mp.at.size() );
        for ( int pos : mp.at ) {
          JsonNode v = r.path( pos );
          row.add( v.isNumber() ? (Object) v.asDouble() : null );
        }
        rows.add( row );
      }
      metricValues.add( rows.isEmpty() ? List.of() : formulas.evaluate( mp.formula, mp.names, rows ) );
    }
    ObjectNode out = Json.MAPPER.createObjectNode();
    ArrayNode rows = out.putArray( "rows" );
    for ( int i = 0; i < in.size(); i++ ) {
      JsonNode r = in.get( i );
      ArrayNode row = rows.addArray();
      for ( int d = 0; d < dims; d++ ) {
        row.add( r.path( d ).deepCopy() );
      }
      for ( int m = 0; m < plan.measures.size(); m++ ) {
        if ( plan.metrics.get( m ) == null ) {
          row.add( r.path( plan.at.get( m ) ).deepCopy() );
        } else {
          List<Double> vs = metricValues.get( m );
          Double v = i < vs.size() ? vs.get( i ) : null;
          if ( v == null ) {
            row.addNull();
          } else {
            row.add( v );
          }
        }
      }
    }
    out.put( "truncated", result.path( "truncated" ).asBoolean( false ) );
    return out;
  }

  /**
   * The reporting plugin's rows ({@link #measured}) as a chart's cell set: rows are the groups (one member per dimension, the value as
   * both key and caption), columns the measures, cells the aggregated values. Cut to the plan's rows, with
   * {@code truncated} and {@code cap}.
   */
  static ObjectNode cellSet( JsonNode result, Plan plan ) {
    ObjectNode cs = Json.MAPPER.createObjectNode();
    ArrayNode columns = cs.putArray( "columns" );
    for ( String[] m : plan.measures ) {
      columns.addArray().addObject().put( "u", "m:" + m[0] + ":" + m[1] ).put( "c", m[2] ).put( "l", "" ).put( "h", "" ).put( "d", 0 );
    }
    ArrayNode rows = cs.putArray( "rows" );
    ArrayNode cells = cs.putArray( "cells" );
    JsonNode in = result.path( "rows" );
    int dims = plan.dimensions.size();
    for ( int i = 0; i < in.size() && i < plan.rows; i++ ) {
      JsonNode r = in.get( i );
      ArrayNode tuple = rows.addArray();
      for ( int d = 0; d < dims; d++ ) {
        String v = r.path( d ).isNull() ? "" : r.path( d ).asText( "" );
        tuple.addObject().put( "u", plan.dimensions.get( d ) + "=" + v ).put( "c", v.isEmpty() ? "(empty)" : v ).put( "l", plan.dimensions.get( d ) ).put( "h", "" ).put( "d", 0 );
      }
      ArrayNode row = cells.addArray();
      for ( int m = 0; m < plan.measures.size(); m++ ) {
        JsonNode v = r.path( dims + m );
        ArrayNode cell = row.addArray();
        if ( v.isNumber() ) {
          cell.add( v.asDouble() ).add( v.asText() );
        } else {
          cell.addNull().addNull();
        }
      }
    }
    if ( dims == 0 && in.size() == 0 ) {
      cells.addArray();
    }
    cs.put( "truncated", in.size() > plan.rows || result.path( "truncated" ).asBoolean( false ) );
    cs.put( "cap", POINTS );
    return cs;
  }
}
