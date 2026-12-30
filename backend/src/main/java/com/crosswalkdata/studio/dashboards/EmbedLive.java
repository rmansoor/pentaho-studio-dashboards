/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * CWBA-820: the interactive embedded view of one saved dashboard, worked out on the server as the token's user (the
 * caller runs it inside runAsUser). The browser sends only widget ids, parameter values and drill captions; every
 * query, path, model and level comes from the dashboard.
 *
 * <p>Parameter values: a name the dashboard declares, a value of that parameter's own source (a member of the bound
 * cube level, or a value of the bound model column, as the user sees them), a well-formed date or a finite number, at
 * most {@link #MAX_VALUES}. Free-text prompts keep their saved value. A value is checked on the source itself, so a
 * long list is no way around it.</p>
 */
final class EmbedLive {
  static final int MAX_VALUES = 50;
  static final int LIST_LIMIT = 500;
  static final Set<String> DATA = Set.of( "analysis", "kpi", "report" );

  /** A request the embedding may not make; the reason goes to the audit log only. */
  static final class Refused extends Exception {
    Refused( String reason ) {
      super( reason );
    }
  }

  private final JsonNode dash;
  private final BuilderResource.Cubes cubes;
  private final BuilderResource.Reports reports;
  private final DashboardRenderer.FileReader files;
  private final Supplier<DashboardRenderer> renderer;
  private final Map<String, JsonNode> read = new HashMap<>();
  private final Map<String, CubeModel> described = new HashMap<>();

  EmbedLive( JsonNode dash, BuilderResource.Cubes cubes, BuilderResource.Reports reports, DashboardRenderer.FileReader files,
             Supplier<DashboardRenderer> renderer ) {
    this.dash = dash;
    this.cubes = cubes;
    this.reports = reports;
    this.files = files;
    this.renderer = renderer;
  }

  // ---- what the page may know

  /** The dashboard as the embedded page draws it: no queries, paths, models, bindings, comments or annotations. */
  ObjectNode layout() {
    ObjectNode out = Json.MAPPER.createObjectNode();
    out.put( "title", Json.text( dash, "title", "Dashboard" ) );
    out.put( "applyFilters", "button".equals( Json.text( dash, "applyFilters", "" ) ) ? "button" : "auto" );
    ArrayNode params = out.putArray( "parameters" );
    for ( JsonNode p : dash.path( "parameters" ) ) {
      String type = Json.text( p, "type", "members" );
      ObjectNode o = params.addObject().put( "name", Json.text( p, "name", "" ) ).put( "label", Json.text( p, "label", "" ) ).put( "type", type );
      o.set( "defaults", values( p.path( "defaults" ) ) );
      o.put( "fixed", fixed( p ) );
      ArrayNode deps = o.putArray( "dependsOn" );
      for ( String d : parents( p ) ) {
        deps.add( d );
      }
      JsonNode range = prompt( Json.text( p, "name", "" ) ).path( "range" );
      if ( range.path( "min" ).isNumber() && range.path( "max" ).isNumber() ) {
        o.putObject( "range" ).put( "min", range.path( "min" ).asDouble() ).put( "max", range.path( "max" ).asDouble() );
      }
    }
    ArrayNode pages = out.putArray( "pages" );
    for ( DashboardLayout.Page page : DashboardLayout.pages( dash ) ) {
      ObjectNode po = pages.addObject().put( "title", page.title );
      ArrayNode ws = po.putArray( "widgets" );
      for ( DashboardLayout.Placed placed : page.widgets ) {
        add( ws, placed.widget );
      }
    }
    return out;
  }

  private void add( ArrayNode ws, JsonNode w ) {
    String type = Json.text( w, "type", "" );
    if ( "container".equals( type ) ) {
      for ( DashboardLayout.Tab tab : DashboardLayout.tabs( dash, w ) ) {
        for ( DashboardLayout.Placed inner : tab.widgets ) {
          add( ws, inner.widget );
        }
      }
      return;
    }
    if ( !DATA.contains( type ) && !"text".equals( type ) && !"section".equals( type ) ) {
      return; // prompts are the page's own filter bar; embeds and images aren't shown
    }
    ObjectNode o = ws.addObject().put( "id", Json.text( w, "id", "" ) ).put( "type", type )
      .put( "title", w.path( "showTitle" ).asBoolean( true ) ? Json.text( w, "title", "" ) : "" );
    if ( "text".equals( type ) ) {
      o.put( "text", Json.text( w, "text", "" ) );
    }
    if ( "analysis".equals( type ) ) {
      o.put( "drill", true );
    }
  }

  /** Whether the embedding keeps the parameter at its saved value: free text, or a list with no source to check. */
  boolean fixed( JsonNode p ) {
    String type = Json.text( p, "type", "members" );
    if ( "text".equals( type ) ) {
      return true;
    }
    return "members".equals( type ) && source( Json.text( p, "name", "" ) ) == null;
  }

  // ---- parameter values

  /** The values a list parameter offers, as the user sees them; at most {@link #LIST_LIMIT}, filtered in memory. */
  List<StudioParams.Value> values( String name, String search ) throws Refused {
    return values( name, search, null );
  }

  /**
   * CWBA-837: the values a list parameter offers, narrowed by the values of the parameters it depends on (cascading
   * filters), as the browser narrows them (cascade.ts): a parent narrows a child only when both read the same cube
   * (another level) or the same model (another column). Each parent value is checked on the parent's own source
   * first, as for a widget; a parent the parameter doesn't depend on is refused.
   */
  List<StudioParams.Value> values( String name, String search, JsonNode parentValues ) throws Refused {
    JsonNode p = parameter( name );
    if ( p == null || !"members".equals( Json.text( p, "type", "members" ) ) ) {
      throw new Refused( "values: not a list parameter of the dashboard" );
    }
    Source src = source( name );
    if ( src == null ) {
      throw new Refused( "values: the parameter has no source" );
    }
    List<StudioParams.Value> all = src.list( LIST_LIMIT, null, narrowing( p, src, parentValues ) );
    if ( search == null || search.isBlank() ) {
      return all;
    }
    String q = search.trim().toLowerCase( java.util.Locale.ROOT );
    List<StudioParams.Value> out = new ArrayList<>();
    for ( StudioParams.Value v : all ) {
      if ( v.c.toLowerCase( java.util.Locale.ROOT ).contains( q ) ) {
        out.add( v );
      }
    }
    return out;
  }

  /**
   * The parameter values asked for, each checked against the dashboard: only declared names, and only values of the
   * parameter's own source, with the source's caption. Parameters not asked for keep their saved defaults.
   */
  StudioParams checked( JsonNode asked ) throws Refused {
    if ( asked == null || asked.isMissingNode() || asked.isNull() ) {
      return StudioParams.none();
    }
    if ( !asked.isObject() ) {
      throw new Refused( "params: not an object" );
    }
    ObjectNode out = Json.MAPPER.createObjectNode();
    for ( java.util.Iterator<Map.Entry<String, JsonNode>> it = asked.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      JsonNode p = parameter( e.getKey() );
      if ( p == null ) {
        throw new Refused( "params: not a parameter of the dashboard" );
      }
      JsonNode vals = e.getValue();
      if ( !vals.isArray() || vals.size() > MAX_VALUES ) {
        throw new Refused( "params: not a list of at most " + MAX_VALUES + " values" );
      }
      out.set( e.getKey(), check( p, vals ) );
    }
    return StudioParams.fromJson( out );
  }

  private ArrayNode check( JsonNode p, JsonNode vals ) throws Refused {
    String name = Json.text( p, "name", "" );
    String type = Json.text( p, "type", "members" );
    ArrayNode out = Json.MAPPER.createArrayNode();
    if ( fixed( p ) ) {
      if ( !values( vals ).equals( values( p.path( "defaults" ) ) ) ) {
        throw new Refused( "params: " + name + " can't be changed in an embedding" );
      }
      return values( vals );
    }
    switch ( type ) {
      case "members": {
        Source src = source( name );
        for ( JsonNode v : vals ) {
          StudioParams.Value found = src.find( Json.text( v, "u", "" ), Json.text( v, "c", "" ) );
          if ( found == null ) {
            throw new Refused( "params: a value " + name + " doesn't offer" );
          }
          out.addObject().put( "u", found.u ).put( "c", found.c );
        }
        return out;
      }
      case "date":
      case "dateRange": {
        if ( vals.size() > ( "date".equals( type ) ? 1 : 2 ) ) {
          throw new Refused( "params: too many dates" );
        }
        for ( JsonNode v : vals ) {
          String d = Json.text( v, "u", "" );
          LocalDate at;
          try {
            at = LocalDate.parse( d );
          } catch ( RuntimeException x ) {
            throw new Refused( "params: not a date" );
          }
          if ( at.getYear() < 1900 || at.getYear() > 2100 ) {
            throw new Refused( "params: a date out of range" );
          }
          out.addObject().put( "u", at.toString() ).put( "c", at.toString() );
        }
        return out;
      }
      case "number":
      case "scenario": {
        if ( vals.size() > 2 ) {
          throw new Refused( "params: too many numbers" );
        }
        for ( JsonNode v : vals ) {
          String raw = Json.text( v, "u", "" );
          String digits = raw.startsWith( "n:" ) ? raw.substring( 2 ) : raw;
          double d;
          try {
            d = Double.parseDouble( digits );
          } catch ( RuntimeException x ) {
            throw new Refused( "params: not a number" );
          }
          if ( !Double.isFinite( d ) || Math.abs( d ) > 1e15 || !digits.matches( "-?[0-9]+(\\.[0-9]+)?" ) ) {
            throw new Refused( "params: a number out of range" );
          }
          JsonNode range = prompt( name ).path( "range" );
          if ( range.path( "min" ).isNumber() && d < range.path( "min" ).asDouble()
            || range.path( "max" ).isNumber() && d > range.path( "max" ).asDouble() ) {
            throw new Refused( "params: a number outside the filter's range" );
          }
          out.addObject().put( "u", raw ).put( "c", digits );
        }
        return out;
      }
      default:
        throw new Refused( "params: a kind of parameter the embedding doesn't change" );
    }
  }

  private static ArrayNode values( JsonNode vals ) {
    ArrayNode out = Json.MAPPER.createArrayNode();
    for ( JsonNode v : vals ) {
      out.addObject().put( "u", Json.text( v, "u", "" ) ).put( "c", Json.text( v, "c", Json.text( v, "u", "" ) ) );
    }
    return out;
  }

  private JsonNode parameter( String name ) {
    for ( JsonNode p : dash.path( "parameters" ) ) {
      if ( name.equals( Json.text( p, "name", "" ) ) ) {
        return p;
      }
    }
    return null;
  }

  /** A cascading filter's narrowing: members of parent hierarchies (a cube), or IN filters on parent columns (a model). */
  static final class Narrow {
    final Map<String, List<String>> members = new LinkedHashMap<>();
    final Map<String, List<String>> columns = new LinkedHashMap<>();

    boolean none() {
      return members.isEmpty() && columns.isEmpty();
    }

    /** A canonical text, for cache keys. */
    String key() {
      return members + "|" + columns;
    }
  }

  /** The parameters this one depends on, declared on the dashboard and not itself. */
  List<String> parents( JsonNode p ) {
    List<String> out = new ArrayList<>();
    String name = Json.text( p, "name", "" );
    for ( JsonNode d : p.path( "dependsOn" ) ) {
      String n = d.asText( "" );
      if ( !n.equals( name ) && parameter( n ) != null && !out.contains( n ) ) {
        out.add( n );
      }
    }
    return out;
  }

  /** The narrowing the parents' values give; each value is checked on its parent's source as the user. */
  Narrow narrowing( JsonNode p, Source child, JsonNode parentValues ) throws Refused {
    Narrow n = new Narrow();
    if ( parentValues == null || parentValues.isMissingNode() || parentValues.isNull() ) {
      return n;
    }
    if ( !parentValues.isObject() ) {
      throw new Refused( "values: parents not an object" );
    }
    List<String> allowed = parents( p );
    for ( java.util.Iterator<Map.Entry<String, JsonNode>> it = parentValues.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      if ( !allowed.contains( e.getKey() ) ) {
        throw new Refused( "values: not a parent of the parameter" );
      }
      JsonNode vals = e.getValue();
      if ( !vals.isArray() || vals.size() > MAX_VALUES ) {
        throw new Refused( "values: not a list of at most " + MAX_VALUES + " values" );
      }
      if ( vals.size() == 0 ) {
        continue; // "All": no narrowing from this parent
      }
      ArrayNode ok = check( parameter( e.getKey() ), vals ); // every value asked is checked, whether it narrows or not
      Source parent = source( e.getKey() );
      if ( parent == null || !parent.kind().equals( child.kind() ) || "static".equals( child.kind() ) || !parent.where().equals( child.where() )
        || parent.field().equals( child.field() ) ) {
        continue; // a pairing that can't narrow (narrowingProblem in cascade.ts): ignored, as in the browser
      }
      List<String> picked = new ArrayList<>();
      for ( JsonNode v : ok ) {
        picked.add( "olap".equals( parent.kind() ) ? Json.text( v, "u", "" ) : Json.text( v, "c", "" ) );
      }
      if ( "olap".equals( parent.kind() ) ) {
        n.members.computeIfAbsent( parent.hierarchy(), k -> new ArrayList<>() ).addAll( picked );
      } else {
        n.columns.computeIfAbsent( parent.field(), k -> new ArrayList<>() ).addAll( picked );
      }
    }
    return n;
  }

  /** Where a list parameter's values come from: its filter widget's source, else its first binding. */
  interface Source {
    /** olap, meta or static. */
    String kind();

    /** The cube (catalog and cube) or model (domain and model) it reads; "" for a fixed list. */
    String where();

    /** The level or column. */
    String field();

    /** The level's hierarchy; "" for a column. */
    String hierarchy();

    List<StudioParams.Value> list( int limit, String only, Narrow narrow ) throws Refused;

    /** The source's own value for what was asked, or null when it has none. */
    StudioParams.Value find( String u, String c ) throws Refused;
  }

  /** The filter widget that sets the parameter, or a missing node. */
  JsonNode prompt( String param ) {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      if ( "prompt".equals( Json.text( w, "type", "" ) ) && param.equals( Json.text( w.path( "prompt" ), "parameter", "" ) ) ) {
        return w.path( "prompt" );
      }
    }
    return Json.MAPPER.missingNode();
  }

  Source source( String param ) {
    JsonNode src = prompt( param ).path( "source" );
    switch ( Json.text( src, "type", "" ) ) {
      case "olap":
        return new LevelSource( Json.text( src, "catalog", "" ), Json.text( src, "cube", "" ), Json.text( src, "level", "" ) );
      case "meta":
        return new ColumnSource( Json.text( src, "domain", "" ), Json.text( src, "model", "" ), Json.text( src, "column", "" ), false );
      case "static": {
        List<String> fixed = new ArrayList<>();
        src.path( "values" ).forEach( v -> fixed.add( v.asText( "" ) ) );
        return new StaticSource( fixed );
      }
      default:
        break;
    }
    for ( JsonNode w : dash.path( "widgets" ) ) {
      for ( JsonNode b : w.path( "bindings" ) ) {
        if ( !param.equals( Json.text( b, "parameter", "" ) ) ) {
          continue;
        }
        JsonNode t = b.path( "target" );
        String kind = Json.text( t, "kind", "" );
        try {
          if ( "olapLevel".equals( kind ) ) {
            JsonNode a = analysis( w );
            return new LevelSource( Json.text( a, "catalog", "" ), Json.text( a, "cube", "" ), Json.text( t, "level", "" ) );
          }
          if ( "metaColumn".equals( kind ) ) {
            JsonNode spec = w.path( "query" ).path( "spec" ).isObject() ? w.path( "query" ).path( "spec" ) : document( w );
            return new ColumnSource( Json.text( spec, "domain", "" ), Json.text( spec, "model", "" ), Json.text( t, "column", "" ),
              "key".equals( Json.text( b, "match", "" ) ) );
          }
        } catch ( Refused e ) {
          return null; // a widget the user can't read gives no list
        }
      }
    }
    return null;
  }

  /** The analysis document a widget reads: its own built query, or the saved analysis. */
  private JsonNode analysis( JsonNode w ) throws Refused {
    JsonNode spec = w.path( "query" ).path( "spec" );
    if ( spec.isObject() && "analysis".equals( Json.text( w.path( "query" ), "kind", "" ) ) ) {
      return spec;
    }
    JsonNode f = document( w );
    if ( !"analysis".equals( Json.text( f, "kind", "" ) ) ) {
      throw new Refused( "not an analysis" );
    }
    return f;
  }

  private JsonNode document( JsonNode w ) throws Refused {
    String path = Json.text( w, "path", null );
    if ( path == null ) {
      throw new Refused( "no document" );
    }
    JsonNode f = read.get( path );
    if ( f == null ) {
      try {
        f = files.read( path );
      } catch ( Exception e ) {
        throw new Refused( "a document the user can't read" );
      }
      read.put( path, f );
    }
    return f;
  }

  private CubeModel cube( String catalog, String cube ) throws Refused {
    String key = catalog + "\n" + cube;
    CubeModel m = described.get( key );
    if ( m == null ) {
      try {
        m = new CubeModel( cubes.describe( catalog, cube ) );
      } catch ( Exception e ) {
        throw new Refused( "a cube the user can't open" );
      }
      described.put( key, m );
    }
    return m;
  }

  private final class LevelSource implements Source {
    final String catalog;
    final String cubeName;
    final String level;

    LevelSource( String catalog, String cubeName, String level ) {
      this.catalog = catalog;
      this.cubeName = cubeName;
      this.level = level;
    }

    @Override public String kind() {
      return "olap";
    }

    @Override public String where() {
      return catalog + "\n" + cubeName;
    }

    @Override public String field() {
      return level;
    }

    @Override public String hierarchy() {
      try {
        return checkedLevel().hierarchy;
      } catch ( Refused e ) {
        return "";
      }
    }

    private CubeModel.Level checkedLevel() throws Refused {
      CubeModel.Level l = cube( catalog, cubeName ).levels.get( level );
      if ( l == null ) {
        throw new Refused( "a level the cube doesn't have" );
      }
      return l;
    }

    @Override
    public List<StudioParams.Value> list( int limit, String only, Narrow narrow ) throws Refused {
      CubeModel.Level l = checkedLevel();
      String query;
      if ( only != null ) {
        query = "SELECT {[Measures].DefaultMember} ON COLUMNS, HEAD(FILTER(" + level + ".Members, " + l.hierarchy + ".CurrentMember.UniqueName = "
          + EmbedDrill.string( only ) + "), " + limit + ") ON ROWS FROM " + CommentAnchor.bracket( cubeName );
      } else if ( narrow == null || narrow.members.isEmpty() ) {
        query = "SELECT {[Measures].DefaultMember} ON COLUMNS, HEAD(" + level + ".Members, " + limit + ") ON ROWS FROM " + CommentAnchor.bracket( cubeName );
      } else {
        query = narrowedMdx( cubeName, level, l.hierarchy, narrow.members, limit );
      }
      JsonNode res = run( catalog, query );
      List<StudioParams.Value> out = new ArrayList<>();
      for ( JsonNode r : res.path( "rows" ) ) {
        JsonNode m = r.path( r.size() - 1 );
        out.add( new StudioParams.Value( Json.text( m, "u", "" ), Json.text( m, "c", Json.text( m, "u", "" ) ) ) );
      }
      return out;
    }

    @Override
    public StudioParams.Value find( String u, String c ) throws Refused {
      if ( u.isEmpty() || u.length() > 1000 || !EmbedDrill.UNIQUE.matcher( u ).matches() ) {
        return null;
      }
      List<StudioParams.Value> one = list( 2, u, null );
      return one.size() == 1 && one.get( 0 ).u.equals( u ) ? one.get( 0 ) : null;
    }

    private JsonNode run( String catalog, String query ) throws Refused {
      try {
        JsonNode res = cubes.run( catalog, query );
        if ( res == null || res.has( "error" ) ) {
          throw new Refused( "a cube query failed" );
        }
        return res;
      } catch ( Refused e ) {
        throw e;
      } catch ( Exception e ) {
        throw new Refused( "a cube query failed" );
      }
    }
  }

  /**
   * The non-empty members of {@code level} related to every parent (narrowedMembersMdx in cascade.ts): parents on the
   * child's own hierarchy through Exists on the rows, the others in the slicer. Every member is one the cube gave for
   * the user's check of the parent's value, and is a well-formed unique name.
   */
  static String narrowedMdx( String cube, String level, String hierarchy, Map<String, List<String>> parents, int limit ) throws Refused {
    String rows = "{" + level + ".Members}";
    List<String> slicer = new ArrayList<>();
    for ( Map.Entry<String, List<String>> e : parents.entrySet() ) {
      for ( String m : e.getValue() ) {
        if ( !EmbedDrill.UNIQUE.matcher( m ).matches() ) {
          throw new Refused( "values: not a member" );
        }
      }
      String set = "{" + String.join( ", ", e.getValue() ) + "}";
      if ( e.getKey().equals( hierarchy ) ) {
        rows = "Exists(" + rows + ", " + set + ")";
      } else {
        slicer.add( set );
      }
    }
    rows = "Head(NonEmpty(" + rows + ", {[Measures].DefaultMember}), " + Math.max( 1, limit ) + ")";
    String where = slicer.isEmpty() ? "" : " WHERE " + slicer.stream().reduce( ( a, b ) -> "CrossJoin(" + a + ", " + b + ")" ).get();
    return "SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY " + rows + " ON ROWS FROM " + CommentAnchor.bracket( cube ) + where;
  }

  private final class ColumnSource implements Source {
    final String domain;
    final String model;
    final String column;
    final boolean byKey;

    ColumnSource( String domain, String model, String column, boolean byKey ) {
      this.domain = domain;
      this.model = model;
      this.column = column;
      this.byKey = byKey;
    }

    @Override public String kind() {
      return "meta";
    }

    @Override public String where() {
      return domain + "\n" + model;
    }

    @Override public String field() {
      return column;
    }

    @Override public String hierarchy() {
      return "";
    }

    private Map<String, JsonNode> columns() throws Refused {
      try {
        Map<String, JsonNode> cols = InlineTables.columns( reports.describe( domain, model ) );
        if ( !cols.containsKey( column ) ) {
          throw new Refused( "a column the model doesn't have" );
        }
        return cols;
      } catch ( Refused e ) {
        throw e;
      } catch ( Exception e ) {
        throw new Refused( "a model the user can't open" );
      }
    }

    @Override
    public List<StudioParams.Value> list( int limit, String only, Narrow narrow ) throws Refused {
      Map<String, JsonNode> cols = columns();
      ObjectNode body = Json.MAPPER.createObjectNode();
      body.put( "domain", domain ).put( "model", model ).put( "distinct", true ).put( "limit", limit );
      body.putArray( "columns" ).addObject().put( "column", column ).put( "aggregation", "NONE" );
      ArrayNode filters = body.putArray( "filters" );
      if ( only != null ) {
        filters.addObject().put( "column", column ).put( "op", "IN" ).putArray( "values" ).add( only );
      }
      if ( narrow != null ) {
        for ( Map.Entry<String, List<String>> e : narrow.columns.entrySet() ) {
          if ( !cols.containsKey( e.getKey() ) ) {
            throw new Refused( "a column the model doesn't have" );
          }
          ArrayNode v = filters.addObject().put( "column", e.getKey() ).put( "op", "IN" ).putArray( "values" );
          e.getValue().forEach( v::add );
        }
      }
      if ( filters.size() == 0 ) {
        body.remove( "filters" );
      }
      JsonNode res;
      try {
        res = reports.run( body );
      } catch ( Exception e ) {
        throw new Refused( "a model query failed" );
      }
      if ( res == null || res.has( "error" ) ) {
        throw new Refused( "a model query failed" );
      }
      List<StudioParams.Value> out = new ArrayList<>();
      for ( JsonNode r : res.path( "rows" ) ) {
        JsonNode v = r.isArray() ? r.path( 0 ) : r;
        if ( v.isNull() || v.isMissingNode() ) {
          continue;
        }
        String text = v.asText();
        out.add( new StudioParams.Value( text, text ) );
      }
      return out;
    }

    @Override
    public StudioParams.Value find( String u, String c ) throws Refused {
      String asked = byKey ? u : c.isEmpty() ? u : c;
      if ( asked.isEmpty() || asked.length() > 1000 ) {
        return null;
      }
      for ( StudioParams.Value v : list( 2, asked, null ) ) {
        if ( v.c.equals( asked ) ) {
          return v;
        }
      }
      return null;
    }
  }

  /** A filter's fixed list of values, as saved in the dashboard. */
  private static final class StaticSource implements Source {
    final List<String> values;

    StaticSource( List<String> values ) {
      this.values = values;
    }

    @Override public String kind() {
      return "static";
    }

    @Override public String where() {
      return "";
    }

    @Override public String field() {
      return "";
    }

    @Override public String hierarchy() {
      return "";
    }

    @Override
    public List<StudioParams.Value> list( int limit, String only, Narrow narrow ) {
      List<StudioParams.Value> out = new ArrayList<>();
      for ( String v : values ) {
        if ( out.size() < limit && ( only == null || only.equals( v ) ) ) {
          out.add( new StudioParams.Value( v, v ) );
        }
      }
      return out;
    }

    @Override
    public StudioParams.Value find( String u, String c ) {
      String asked = c.isEmpty() ? u : c;
      return values.contains( asked ) ? new StudioParams.Value( asked, asked ) : values.contains( u ) ? new StudioParams.Value( u, u ) : null;
    }
  }

  // ---- a widget

  /** Checks drill steps for an analysis widget and gives them with the cube's names, for {@link #widget}. */
  JsonNode drill( String widgetId, JsonNode steps ) throws Refused {
    if ( steps == null || steps.isMissingNode() || steps.isNull() || steps.isArray() && steps.size() == 0 ) {
      return null;
    }
    JsonNode w = CommentAnchor.widget( dash, widgetId );
    if ( w == null || !"analysis".equals( Json.text( w, "type", "" ) ) ) {
      throw new Refused( "drill: not an analysis widget" );
    }
    JsonNode a = analysis( w );
    String catalog = Json.text( a, "catalog", "" );
    String cubeName = Json.text( a, "cube", "" );
    CubeModel cube = cube( catalog, cubeName );
    try {
      return EmbedDrill.json( EmbedDrill.check( a, steps, cube, ( level, within, caption ) -> {
        JsonNode res = cubes.run( catalog, EmbedDrill.findMdx( cubeName, level, cube.levels.get( level ).hierarchy, within, caption ) );
        if ( res == null || res.has( "error" ) || res.path( "rows" ).size() != 1 ) {
          return null; // none the user can see, or more than one with that caption
        }
        JsonNode row = res.path( "rows" ).path( 0 );
        return Json.text( row.path( row.size() - 1 ), "u", null );
      } ) );
    } catch ( EmbedDrill.Refused e ) {
      throw new Refused( e.getMessage() );
    }
  }

  /** The levels the widget's rows show after the drill, each with whether it can be drilled into. */
  ArrayNode levels( String widgetId, JsonNode drill ) {
    ArrayNode out = Json.MAPPER.createArrayNode();
    try {
      JsonNode w = CommentAnchor.widget( dash, widgetId );
      if ( w == null || !"analysis".equals( Json.text( w, "type", "" ) ) ) {
        return out;
      }
      JsonNode a = analysis( w );
      JsonNode now = drill == null ? a : EmbedDrill.apply( a, drill );
      CubeModel cube = cube( Json.text( a, "catalog", "" ), Json.text( a, "cube", "" ) );
      for ( JsonNode l : now.path( "rows" ) ) {
        CubeModel.Level level = cube.levels.get( Json.text( l, "level", "" ) );
        if ( level == null ) {
          continue;
        }
        boolean deeper = cube.levelList.stream().anyMatch( x -> x.hierarchy.equals( level.hierarchy ) && x.depth > level.depth );
        out.addObject().put( "level", level.uniqueName ).put( "caption", level.caption ).put( "drill", deeper );
      }
    } catch ( Refused e ) {
      // no drill offered
    }
    return out;
  }

  /** One data widget's rows, as the PDF and schedules compute them, with the checked parameters and drill. */
  TableData widget( String widgetId, StudioParams params, JsonNode drill ) throws Exception {
    JsonNode w = CommentAnchor.widget( dash, widgetId );
    if ( w == null || !DATA.contains( Json.text( w, "type", "" ) ) ) {
      throw new Refused( "widget: not a data widget of the dashboard" );
    }
    return renderer.get().data( dash, widgetId, params, drill );
  }

  /** The whole dashboard as a PDF, with the checked parameters. */
  byte[] pdf( StudioParams params ) throws Exception {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    renderer.get().pdf( dash, params, out );
    return out.toByteArray();
  }

  /**
   * The widget answer: its rows, the levels it can be drilled at, and its chart as SVG when it is one (CWBA-837), drawn
   * on the server from these rows with the browser's chart code; the page shows it as an image, so nothing in it runs.
   * No query, binding, colour rule or option reaches the page.
   */
  static ObjectNode answer( TableData t, ArrayNode levels ) {
    ObjectNode o = Json.MAPPER.createObjectNode();
    String svg = t.chartSvg == null ? null : t.chartSvg.trim();
    if ( svg != null && svg.startsWith( "<?xml" ) && svg.contains( "?>" ) ) {
      svg = svg.substring( svg.indexOf( "?>" ) + 2 ).trim();
    }
    t.chartPng = null;
    t.chartSvg = null;
    t.pivot = null;
    o.set( "table", Json.parse( org.pentaho.studio.common.TableDataJson.write( t ) ) );
    if ( svg != null && svg.startsWith( "<svg" ) && !svg.contains( "<script" ) && !svg.contains( "<foreignObject" ) ) {
      o.put( "chart", svg );
    }
    o.set( "levels", levels );
    return o;
  }

  /** The values answer. */
  static ObjectNode valuesAnswer( List<StudioParams.Value> vals ) {
    ObjectNode o = Json.MAPPER.createObjectNode();
    ArrayNode a = o.putArray( "values" );
    for ( StudioParams.Value v : vals ) {
      a.addObject().put( "u", v.u ).put( "c", v.c );
    }
    o.put( "more", vals.size() >= LIST_LIMIT );
    return o;
  }

  /** A canonical text of what was asked, for cache keys: parameter names sorted. */
  static String canonical( StudioParams p ) {
    Map<String, List<String>> sorted = new java.util.TreeMap<>( p.asMap() );
    return Json.MAPPER.valueToTree( new LinkedHashMap<>( sorted ) ).toString();
  }
}
