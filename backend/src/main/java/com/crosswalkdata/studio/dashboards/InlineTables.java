/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Tables built in the dashboard (CWBA-300). A widget's {@code query} comes from the .xboard, which anyone who can edit
 * the dashboard can write, so the server checks it again here rather than trusting the browser: it must be a report
 * on a metadata model (never its own SQL or OLAP source), every field must be one of the model's own columns as the
 * user reads the model, and the operators, aggregations and sizes come from fixed lists. The query sent to the
 * reporting plugin is built here from the checked spec, never taken from the request, and the row cap is the
 * server's: a preview gets {@link #PREVIEW_ROWS}, a table {@link #TABLE_ROWS}.
 */
final class InlineTables {
  private InlineTables() {
  }

  /** Rows a builder preview shows. */
  static final int PREVIEW_ROWS = 500;
  /** Rows a dashboard table shows. */
  static final int TABLE_ROWS = 5000;
  static final int MAX_COLUMNS = 50;
  static final int MAX_GROUPS = 5;
  static final int MAX_FILTERS = 30;
  static final int MAX_VALUES = 500;
  static final int MAX_VALUE = 1000;
  static final int MAX_NAME = 200;

  static final Set<String> AGGREGATIONS = Set.of( "NONE", "SUM", "AVERAGE", "COUNT", "COUNT_DISTINCT", "MINIMUM", "MAXIMUM" );
  static final Set<String> OPS = Set.of( "EQUAL", "NOT_EQUAL", "IN", "NOT_IN", "GT", "GTE", "LT", "LTE", "BETWEEN", "CONTAINS", "NOT_CONTAINS",
    "BEGINS_WITH", "ENDS_WITH", "IS_NULL", "NOT_NULL" );
  private static final Set<String> NULL_OPS = Set.of( "IS_NULL", "NOT_NULL" );

  /** The domain and model an inline table reads: checked enough to ask the reporting plugin to describe it. */
  static String[] source( JsonNode query ) throws InvalidSpec {
    if ( !query.isObject() || !"report".equals( Json.text( query, "kind", "" ) ) ) {
      throw new InvalidSpec( "Only tables on a model can run here." );
    }
    JsonNode spec = query.path( "spec" );
    if ( !"report".equals( Json.text( spec, "kind", "" ) ) ) {
      throw new InvalidSpec( "That isn't a table definition." );
    }
    if ( spec.has( "source" ) && !spec.path( "source" ).isNull() ) {
      throw new InvalidSpec( "A table built in a dashboard reads a model; it can't name its own SQL or OLAP query." );
    }
    String domain = name( spec, "domain" );
    String model = name( spec, "model" );
    return new String[] { domain, model };
  }

  private static String name( JsonNode o, String key ) throws InvalidSpec {
    String v = Json.text( o, key, "" );
    if ( v.isBlank() || v.length() > MAX_NAME ) {
      throw new InvalidSpec( "The table's " + key + " is missing or too long." );
    }
    return v;
  }

  /** The model's columns by id, from what the reporting plugin describes to this user. */
  static Map<String, JsonNode> columns( JsonNode model ) {
    Map<String, JsonNode> out = new HashMap<>();
    for ( JsonNode cat : model.path( "categories" ) ) {
      for ( JsonNode c : cat.path( "columns" ) ) {
        ObjectNode col = c.deepCopy();
        if ( !col.has( "category" ) ) {
          col.put( "category", Json.text( cat, "id", "" ) );
        }
        out.put( Json.text( c, "id", "" ), col );
      }
    }
    out.remove( "" );
    return out;
  }

  /**
   * The query body for the reporting plugin, built from a checked inline table: its columns, groups, filters (the
   * table's own and the dashboard's) and sorts, with {@code limit} one past the cap so a cut can be seen.
   */
  static ObjectNode body( JsonNode query, Map<String, JsonNode> model, JsonNode dashboardFilters, int cap ) throws InvalidSpec {
    String[] src = source( query );
    JsonNode spec = query.path( "spec" );
    JsonNode options = spec.path( "options" );
    if ( "crosstab".equals( Json.text( options, "layout", "table" ) ) ) {
      throw new InvalidSpec( "Crosstabs aren't available in dashboard tables yet." );
    }
    JsonNode cols = spec.path( "columns" );
    JsonNode groups = spec.path( "groups" );
    if ( !cols.isArray() || cols.size() == 0 ) {
      throw new InvalidSpec( "Add at least one column." );
    }
    if ( cols.size() > MAX_COLUMNS ) {
      throw new InvalidSpec( "A table has at most " + MAX_COLUMNS + " columns." );
    }
    if ( groups.isMissingNode() || groups.isNull() ) {
      groups = Json.MAPPER.createArrayNode();
    }
    if ( !groups.isArray() || groups.size() > MAX_GROUPS ) {
      throw new InvalidSpec( "A table has at most " + MAX_GROUPS + " groups." );
    }
    ObjectNode body = Json.MAPPER.createObjectNode();
    body.put( "domain", src[0] ).put( "model", src[1] );
    body.put( "distinct", options.path( "distinct" ).asBoolean( false ) );
    // one more than the rows to show, so the answer can say it was cut; the cap is the server's, never the client's
    body.put( "limit", rows( query, cap ) + 1 );
    ArrayNode outCols = body.putArray( "columns" );
    ArrayNode sorts = Json.MAPPER.createArrayNode();
    for ( JsonNode g : groups ) {
      String column = field( g, model, "group" );
      outCols.addObject().put( "column", column ).put( "aggregation", "NONE" );
      sorts.addObject().put( "column", column ).put( "aggregation", "NONE" ).put( "dir", dir( Json.text( g, "sort", "ASC" ), false ) );
    }
    for ( JsonNode c : cols ) {
      if ( c.has( "calc" ) && !c.path( "calc" ).isNull() ) {
        throw new InvalidSpec( "Calculated columns aren't available in dashboard tables yet." );
      }
      String column = field( c, model, "column" );
      String agg = aggregation( Json.text( c, "aggregation", "NONE" ) );
      outCols.addObject().put( "column", column ).put( "aggregation", agg );
      String sort = c.path( "sort" ).isNull() ? "" : Json.text( c, "sort", "" );
      if ( !sort.isEmpty() ) {
        sorts.addObject().put( "column", column ).put( "aggregation", agg ).put( "dir", dir( sort, true ) );
      }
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
          throw new InvalidSpec( "A table has at most " + MAX_FILTERS + " filters." );
        }
        ObjectNode one = filter( f, model );
        if ( one != null ) {
          filters.add( one );
        }
      }
    }
    body.set( "sorts", sorts );
    return body;
  }

  /** The rows a table shows: its own row limit, never more than the cap. */
  static int rows( JsonNode query, int cap ) {
    JsonNode limit = query.path( "spec" ).path( "options" ).path( "rowLimit" );
    return Math.max( 1, Math.min( limit.isInt() && limit.asInt() > 0 ? limit.asInt() : cap, cap ) );
  }

  /**
   * A field of the spec, by column id: one of the model's own columns as the current user sees them, or the request is
   * refused. A hidden and a removed column get the same answer, which doesn't name it (CWBA-530).
   */
  static String field( JsonNode f, Map<String, JsonNode> model, String what ) throws InvalidSpec {
    String column = Json.text( f, "column", "" );
    if ( !model.containsKey( column ) ) {
      throw new InvalidSpec( NO_FIELD );
    }
    return column;
  }

  static final String NO_FIELD = "This uses a field you can't see, or that was removed from its data model. Ask an administrator.";

  /** One of the fixed list. A filter may name NONE too: each row's value, which Studio Reporting stores (CWBA-529). */
  static String aggregation( String agg ) throws InvalidSpec {
    if ( !AGGREGATIONS.contains( agg ) ) {
      throw new InvalidSpec( "Unknown aggregation " + clip( agg ) + "." );
    }
    return agg;
  }

  private static String dir( String d, boolean column ) throws InvalidSpec {
    if ( !"ASC".equals( d ) && !"DESC".equals( d ) ) {
      throw new InvalidSpec( "Sort " + ( column ? "a column" : "a group" ) + " ASC or DESC." );
    }
    return d;
  }

  /** A checked filter, or null when it has no values yet (as the browser leaves those out). */
  static ObjectNode filter( JsonNode f, Map<String, JsonNode> model ) throws InvalidSpec {
    String column = field( f, model, "filter" );
    String op = Json.text( f, "op", "" );
    if ( !OPS.contains( op ) ) {
      throw new InvalidSpec( "Unknown filter operator " + clip( op ) + "." );
    }
    JsonNode values = f.path( "values" );
    if ( !values.isMissingNode() && !values.isArray() ) {
      throw new InvalidSpec( "A filter's values must be a list." );
    }
    if ( values.size() > MAX_VALUES ) {
      throw new InvalidSpec( "A filter has at most " + MAX_VALUES + " values." );
    }
    ArrayNode vals = Json.MAPPER.createArrayNode();
    for ( JsonNode v : values ) {
      if ( !v.isValueNode() || v.asText().length() > MAX_VALUE ) {
        throw new InvalidSpec( "A filter value is too long or isn't text." );
      }
      vals.add( v.asText() );
    }
    if ( vals.isEmpty() && !NULL_OPS.contains( op ) ) {
      return null;
    }
    String combine = Json.text( f, "combine", "AND" );
    if ( !"AND".equals( combine ) && !"OR".equals( combine ) ) {
      throw new InvalidSpec( "Combine filters with AND or OR." );
    }
    ObjectNode out = Json.MAPPER.createObjectNode().put( "column", column ).put( "op", op ).put( "combine", combine );
    out.set( "values", vals );
    String agg = f.path( "aggregation" ).isNull() ? "" : Json.text( f, "aggregation", "" );
    if ( !agg.isEmpty() ) {
      out.put( "aggregation", aggregation( agg ) );
    }
    return out;
  }

  /**
   * The plugin's answer, cut to {@code shown} rows (the table's limit within the cap): {@code {columns, rows, truncated,
   * shown, cap}}. {@code truncated} says more rows exist than are shown.
   */
  static ObjectNode capped( JsonNode result, int shown, int cap ) {
    ObjectNode out = Json.MAPPER.createObjectNode();
    out.set( "columns", result.path( "columns" ).isArray() ? result.path( "columns" ) : Json.MAPPER.createArrayNode() );
    ArrayNode rows = out.putArray( "rows" );
    JsonNode in = result.path( "rows" );
    for ( int i = 0; i < in.size() && i < shown; i++ ) {
      rows.add( in.get( i ) );
    }
    out.put( "truncated", in.size() > shown || result.path( "truncated" ).asBoolean( false ) );
    out.put( "shown", shown );
    out.put( "cap", cap );
    return out;
  }

  private static String clip( String s ) {
    return s.length() > 60 ? s.substring( 0, 60 ) + "…" : s;
  }
}
