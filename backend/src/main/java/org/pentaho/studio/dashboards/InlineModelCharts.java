package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
  static String[] source( JsonNode query ) throws InlineTables.Invalid {
    if ( !query.isObject() || !"chart".equals( Json.text( query, "kind", "" ) ) ) {
      throw new InlineTables.Invalid( "Only charts on a model can run here." );
    }
    JsonNode spec = query.path( "spec" );
    if ( !"modelChart".equals( Json.text( spec, "kind", "" ) ) ) {
      throw new InlineTables.Invalid( "That isn't a model chart definition." );
    }
    JsonNode src = spec.path( "source" );
    String domain = Json.text( src, "domain", "" );
    String model = Json.text( src, "model", "" );
    if ( domain.isBlank() || model.isBlank() || domain.length() > InlineTables.MAX_NAME || model.length() > InlineTables.MAX_NAME ) {
      throw new InlineTables.Invalid( "The chart's model is missing or too long." );
    }
    return new String[] { domain, model };
  }

  /** What the query returns, in order: the dimensions, then the measures. */
  static final class Plan {
    final ObjectNode body;
    final List<String> dimensions = new ArrayList<>();
    final List<String[]> measures = new ArrayList<>(); // {column, aggregation, caption}
    final int rows;

    Plan( ObjectNode body, int rows ) {
      this.body = body;
      this.rows = rows;
    }
  }

  /** Checks the chart against the model and builds the grouped query, with one more row than it shows. */
  static Plan plan( JsonNode query, Map<String, JsonNode> model, JsonNode dashboardFilters ) throws InlineTables.Invalid {
    String[] src = source( query );
    JsonNode spec = query.path( "spec" );
    JsonNode dims = spec.path( "dimensions" );
    JsonNode measures = spec.path( "measures" );
    if ( !dims.isArray() || dims.size() > MAX_DIMENSIONS ) {
      throw new InlineTables.Invalid( "A chart has at most " + MAX_DIMENSIONS + " dimensions." );
    }
    if ( !measures.isArray() || measures.size() == 0 || measures.size() > MAX_MEASURES ) {
      throw new InlineTables.Invalid( "A chart has one to " + MAX_MEASURES + " measures." );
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
        throw new InlineTables.Invalid( "The dimension " + column + " is listed twice." );
      }
      plan.dimensions.add( column );
      cols.addObject().put( "column", column ).put( "aggregation", "NONE" );
    }
    for ( JsonNode m : measures ) {
      String column = InlineTables.field( m, model, "measure" );
      String agg = Json.text( m, "agg", "" );
      if ( !MEASURE_AGGREGATIONS.contains( agg ) ) {
        throw new InlineTables.Invalid( "A measure needs an aggregation: sum, average, count, count distinct, minimum or maximum." );
      }
      if ( !fields.add( column + "|" + agg ) ) {
        throw new InlineTables.Invalid( "The measure " + column + " (" + agg + ") is listed twice." );
      }
      plan.measures.add( new String[] { column, agg, Json.text( m, "caption", column ) } );
      cols.addObject().put( "column", column ).put( "aggregation", agg );
    }
    ArrayNode filters = body.putArray( "filters" );
    int count = 0;
    for ( JsonNode list : new JsonNode[] { spec.path( "filters" ), dashboardFilters } ) {
      if ( list == null || list.isMissingNode() || list.isNull() ) {
        continue;
      }
      if ( !list.isArray() ) {
        throw new InlineTables.Invalid( "Filters must be a list." );
      }
      for ( JsonNode f : list ) {
        if ( ++count > MAX_FILTERS ) {
          throw new InlineTables.Invalid( "A chart has at most " + MAX_FILTERS + " filters." );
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
        throw new InlineTables.Invalid( "Too many sorts." );
      }
      for ( JsonNode s : sort ) {
        String field = Json.text( s, "field", "" );
        String agg = "NONE";
        if ( !plan.dimensions.contains( field ) ) {
          String[] m = plan.measures.stream().filter( x -> ( x[0] + "|" + x[1] ).equals( field ) || x[0].equals( field ) ).findFirst().orElse( null );
          if ( m == null ) {
            throw new InlineTables.Invalid( "Sort by one of the chart's own dimensions or measures." );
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
   * The reporting plugin's rows as a chart's cell set: rows are the groups (one member per dimension, the value as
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
