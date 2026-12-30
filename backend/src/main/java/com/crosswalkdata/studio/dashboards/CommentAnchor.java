/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where a comment is pinned (CWBA-162): a widget, and optionally a measure and the point's members (a cube) or column
 * values (a model), the period included. Filters aren't part of it, so a comment stays on its point when an unrelated
 * filter changes. No measured value is ever part of an anchor: a reader's browser shows the value from their own data.
 *
 * <p>{@link #visible} checks an anchor as the caller: a one-row query, run in the caller's session through the plugin
 * that owns the widget's data, must find the point. A hidden member or column, a query that fails, a widget that is gone
 * or a source that can't be checked all mean "not visible", and the comment is withheld.</p>
 */
final class CommentAnchor {
  private static final Log LOG = LogFactory.getLog( CommentAnchor.class );

  static final int MAX_PARTS = 8;
  static final int MAX_NAME = 500;
  private static final Pattern WIDGET = Pattern.compile( "[A-Za-z0-9_.:-]{1,100}" );
  /** A unique name: bracketed segments ({@code ]]} escapes a bracket), optionally {@code &[key]}, joined by dots. */
  private static final String SEGMENT = "&?\\[(?:[^\\]]|\\]\\])+\\]";
  private static final Pattern MEMBER = Pattern.compile( SEGMENT + "(?:\\." + SEGMENT + ")*" );
  private static final Pattern MEASURE = Pattern.compile( "\\[Measures\\]\\." + SEGMENT );

  private CommentAnchor() {
  }

  /** The anchor as stored, with members and cells in a fixed order; throws with the reason for a bad one. */
  static ObjectNode parse( JsonNode in ) throws InvalidSpec {
    if ( in == null || !in.isObject() ) {
      throw new InvalidSpec( "A comment needs an anchor." );
    }
    String widget = Json.text( in, "widget", "" );
    if ( !WIDGET.matcher( widget ).matches() ) {
      throw new InvalidSpec( "The comment's widget is missing or invalid." );
    }
    ObjectNode out = Json.MAPPER.createObjectNode().put( "widget", widget );
    String measure = Json.text( in, "measure", "" );
    if ( !measure.isEmpty() ) {
      if ( measure.length() > MAX_NAME || hasControl( measure ) ) {
        throw new InvalidSpec( "The comment's measure is invalid." );
      }
      out.put( "measure", measure );
    }
    JsonNode members = in.path( "members" );
    JsonNode cells = in.path( "cells" );
    boolean hasMembers = members.isArray() && members.size() > 0;
    boolean hasCells = cells.isArray() && cells.size() > 0;
    if ( hasMembers && hasCells ) {
      throw new InvalidSpec( "An anchor names members or cells, not both." );
    }
    if ( hasMembers ) {
      if ( members.size() > MAX_PARTS ) {
        throw new InvalidSpec( "An anchor names at most " + MAX_PARTS + " members." );
      }
      List<String> list = new ArrayList<>();
      for ( JsonNode m : members ) {
        String u = m.isTextual() ? m.asText() : "";
        if ( u.length() > MAX_NAME || !MEMBER.matcher( u ).matches() ) {
          throw new InvalidSpec( "An anchor's member isn't a unique name." );
        }
        if ( !list.contains( u ) ) {
          list.add( u );
        }
      }
      list.sort( Comparator.naturalOrder() );
      ArrayNode a = out.putArray( "members" );
      list.forEach( a::add );
    }
    if ( hasCells ) {
      if ( cells.size() > MAX_PARTS ) {
        throw new InvalidSpec( "An anchor names at most " + MAX_PARTS + " columns." );
      }
      List<ObjectNode> list = new ArrayList<>();
      for ( JsonNode c : cells ) {
        String column = Json.text( c, "column", "" );
        JsonNode v = c.path( "value" );
        if ( column.isEmpty() || column.length() > MAX_NAME || hasControl( column ) || !v.isValueNode() || v.isNull()
          || v.asText().length() > MAX_NAME || hasControl( v.asText() ) ) {
          throw new InvalidSpec( "An anchor's column or value is invalid." );
        }
        if ( list.stream().anyMatch( o -> o.path( "column" ).asText().equals( column ) ) ) {
          throw new InvalidSpec( "An anchor names each column once." );
        }
        list.add( Json.MAPPER.createObjectNode().put( "column", column ).put( "value", v.asText() ) );
      }
      list.sort( Comparator.comparing( o -> o.path( "column" ).asText() ) );
      ArrayNode a = out.putArray( "cells" );
      list.forEach( a::add );
    }
    return out;
  }

  /** The same text for the same point, whatever order the browser sent the parts in. */
  static String key( JsonNode anchor ) {
    return anchor.toString();
  }

  static boolean hasControl( String s ) {
    for ( int i = 0; i < s.length(); i++ ) {
      char c = s.charAt( i );
      if ( Character.isISOControl( c ) || isBidiControl( c ) ) {
        return true;
      }
    }
    return false;
  }

  /** Characters that reorder the text around them, used to make text read differently from what it is. */
  static boolean isBidiControl( char c ) {
    return ( c >= '\u202A' && c <= '\u202E' ) || ( c >= '\u2066' && c <= '\u2069' ) || c == '\u200E' || c == '\u200F' || c == '\u061C';
  }

  // ---------- the check, as the caller ----------

  /** Reads a Studio document as the caller (a saved analysis a widget shows). */
  interface Files {
    JsonNode read( String path ) throws Exception;
  }

  /**
   * Whether the caller can see the anchored point in the dashboard as saved: the widget is in it, and a one-row query on
   * the widget's own source (never one the browser names), run as the caller, finds the point.
   */
  static boolean visible( JsonNode dash, JsonNode anchor, BuilderResource.Reports reports, BuilderResource.Cubes cubes, Files files ) {
    try {
      JsonNode widget = widget( dash, Json.text( anchor, "widget", "" ) );
      if ( widget == null ) {
        return false;
      }
      boolean point = anchor.has( "members" ) || anchor.has( "cells" ) || anchor.has( "measure" );
      JsonNode query = widget.path( "query" );
      String kind = query.isObject() ? Json.text( query, "kind", "" ) : "";
      if ( "analysis".equals( kind ) ) {
        String[] src = InlineCharts.source( query );
        return cubePoint( src[0], src[1], anchor, cubes );
      }
      if ( "chart".equals( kind ) ) {
        return modelPoint( InlineModelCharts.source( query ), anchor, reports );
      }
      if ( "report".equals( kind ) ) {
        return modelPoint( InlineTables.source( query ), anchor, reports );
      }
      String path = Json.text( widget, "path", "" );
      if ( !path.isEmpty() ) {
        JsonNode file = files.read( path ); // as the caller: a file they can't read fails here
        if ( file == null ) {
          return false;
        }
        if ( "analysis".equals( Json.text( file, "kind", "" ) ) ) {
          return cubePoint( Json.text( file, "catalog", "" ), Json.text( file, "cube", "" ), anchor, cubes );
        }
        return !point; // reports and other documents: comments on the whole widget only
      }
      return !point; // text, images and the like have no points
    } catch ( InvalidSpec | PluginQueries.Failure e ) {
      return false;
    } catch ( Exception e ) {
      LOG.debug( "Studio Dashboards comments: an anchor couldn't be checked, so its comments are withheld", e );
      return false;
    }
  }

  static JsonNode widget( JsonNode dash, String id ) {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      if ( id.equals( Json.text( w, "id", "" ) ) ) {
        return w;
      }
    }
    return null;
  }

  /** On a cube: the members (and measure) must resolve for the caller's role, and the tuple must come back. */
  static boolean cubePoint( String catalog, String cube, JsonNode anchor, BuilderResource.Cubes cubes ) throws PluginQueries.Failure {
    if ( anchor.has( "cells" ) || catalog.isBlank() || cube.isBlank() ) {
      return false;
    }
    if ( !anchor.has( "members" ) && !anchor.has( "measure" ) ) {
      return cubes.describe( catalog, cube ) != null; // the whole widget: the caller must still be able to open the cube
    }
    String mdx = cubeMdx( cube, anchor );
    if ( mdx == null ) {
      return false;
    }
    JsonNode res = cubes.run( catalog, mdx ); // a member or measure the caller's role hides fails here
    if ( res == null || res.has( "error" ) ) {
      return false;
    }
    return !anchor.has( "members" ) || res.path( "rows" ).size() >= 1;
  }

  /** The check's MDX, or null when the anchor can't be checked on a cube. Every name in it was checked by {@link #parse}. */
  static String cubeMdx( String cube, JsonNode anchor ) {
    String measure = Json.text( anchor, "measure", "" );
    if ( !measure.isEmpty() && !MEASURE.matcher( measure ).matches() ) {
      return null;
    }
    List<String> members = new ArrayList<>();
    anchor.path( "members" ).forEach( m -> members.add( m.asText() ) );
    for ( String m : members ) {
      if ( !MEMBER.matcher( m ).matches() ) {
        return null;
      }
    }
    String columns = measure.isEmpty() ? "{[Measures].DefaultMember}" : "{" + measure + "}";
    if ( members.isEmpty() ) {
      return "SELECT " + columns + " ON COLUMNS FROM " + bracket( cube );
    }
    return "SELECT " + columns + " ON COLUMNS, {(" + String.join( ", ", members ) + ")} ON ROWS FROM " + bracket( cube );
  }

  static String bracket( String name ) {
    return "[" + name.replace( "]", "]]" ) + "]";
  }

  /** On a model: each column (and the measure's) must be one the caller sees, and a row with those values must exist. */
  static boolean modelPoint( String[] src, JsonNode anchor, BuilderResource.Reports reports ) throws InvalidSpec, PluginQueries.Failure {
    if ( anchor.has( "members" ) ) {
      return false;
    }
    ObjectNode body = modelBody( src, anchor, InlineTables.columns( reports.describe( src[0], src[1] ) ) );
    JsonNode res = reports.run( body );
    return res != null && res.path( "rows" ).size() >= 1;
  }

  static ObjectNode modelBody( String[] src, JsonNode anchor, Map<String, JsonNode> model ) throws InvalidSpec {
    ObjectNode body = Json.MAPPER.createObjectNode();
    body.put( "domain", src[0] ).put( "model", src[1] ).put( "distinct", true ).put( "limit", 1 );
    ArrayNode columns = body.putArray( "columns" );
    ArrayNode filters = body.putArray( "filters" );
    String measure = Json.text( anchor, "measure", "" );
    if ( !measure.isEmpty() ) {
      columns.addObject().put( "column", InlineTables.field( Json.MAPPER.createObjectNode().put( "column", measure ), model, "measure" ) ).put( "aggregation", "NONE" );
    }
    for ( JsonNode c : anchor.path( "cells" ) ) {
      ObjectNode f = Json.MAPPER.createObjectNode().put( "column", Json.text( c, "column", "" ) ).put( "op", "EQUAL" );
      f.putArray( "values" ).add( Json.text( c, "value", "" ) );
      filters.add( InlineTables.filter( f, model ) );
      if ( columns.isEmpty() ) {
        columns.addObject().put( "column", Json.text( c, "column", "" ) ).put( "aggregation", "NONE" );
      }
    }
    if ( columns.isEmpty() ) {
      // the whole widget: the caller must still be able to query the model
      String first = model.keySet().stream().findFirst().orElseThrow( () -> new InvalidSpec( InlineTables.NO_FIELD ) );
      columns.addObject().put( "column", first ).put( "aggregation", "NONE" );
    }
    body.putArray( "sorts" );
    return body;
  }
}
