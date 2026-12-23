package org.pentaho.studio.dashboards;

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
    JsonNode p = parameter( name );
    if ( p == null || !"members".equals( Json.text( p, "type", "members" ) ) ) {
      throw new Refused( "values: not a list parameter of the dashboard" );
    }
    Source src = source( name );
    if ( src == null ) {
      throw new Refused( "values: the parameter has no source" );
    }
    List<StudioParams.Value> all = src.list( LIST_LIMIT, null );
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

  /** Where a list parameter's values come from: its first binding to a cube level or a model column. */
  interface Source {
    List<StudioParams.Value> list( int limit, String only ) throws Refused;

    /** The source's own value for what was asked, or null when it has none. */
    StudioParams.Value find( String u, String c ) throws Refused;
  }

  Source source( String param ) {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      for ( JsonNode b : w.path( "bindings" ) ) {
        if ( !param.equals( Json.text( b, "parameter", "" ) ) ) {
          continue;
        }
        JsonNode t = b.path( "target" );
        String kind = Json.text( t, "kind", "" );
        if ( "olapLevel".equals( kind ) ) {
          return new LevelSource( w, Json.text( t, "level", "" ) );
        }
        if ( "metaColumn".equals( kind ) ) {
          return new ColumnSource( w, Json.text( t, "column", "" ), "key".equals( Json.text( b, "match", "" ) ) );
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
    final JsonNode widget;
    final String level;

    LevelSource( JsonNode widget, String level ) {
      this.widget = widget;
      this.level = level;
    }

    private String[] cubeOf() throws Refused {
      JsonNode a = analysis( widget );
      String catalog = Json.text( a, "catalog", "" );
      String cube = Json.text( a, "cube", "" );
      CubeModel.Level l = cube( catalog, cube ).levels.get( level );
      if ( l == null ) {
        throw new Refused( "a level the cube doesn't have" );
      }
      return new String[] { catalog, cube, l.hierarchy };
    }

    @Override
    public List<StudioParams.Value> list( int limit, String only ) throws Refused {
      String[] c = cubeOf();
      String set = only == null ? level + ".Members"
        : "FILTER(" + level + ".Members, " + c[ 2 ] + ".CurrentMember.UniqueName = " + EmbedDrill.string( only ) + ")";
      JsonNode res = run( c[ 0 ], "SELECT {[Measures].DefaultMember} ON COLUMNS, HEAD(" + set + ", " + limit + ") ON ROWS FROM "
        + CommentAnchor.bracket( c[ 1 ] ) );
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
      List<StudioParams.Value> one = list( 2, u );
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

  private final class ColumnSource implements Source {
    final JsonNode widget;
    final String column;
    final boolean byKey;

    ColumnSource( JsonNode widget, String column, boolean byKey ) {
      this.widget = widget;
      this.column = column;
      this.byKey = byKey;
    }

    private String[] model() throws Refused {
      JsonNode spec = w( widget );
      String domain = Json.text( spec, "domain", "" );
      String model = Json.text( spec, "model", "" );
      try {
        if ( !InlineTables.columns( reports.describe( domain, model ) ).containsKey( column ) ) {
          throw new Refused( "a column the model doesn't have" );
        }
      } catch ( Refused e ) {
        throw e;
      } catch ( Exception e ) {
        throw new Refused( "a model the user can't open" );
      }
      return new String[] { domain, model };
    }

    private JsonNode w( JsonNode widget ) throws Refused {
      JsonNode spec = widget.path( "query" ).path( "spec" );
      return spec.isObject() ? spec : document( widget );
    }

    @Override
    public List<StudioParams.Value> list( int limit, String only ) throws Refused {
      String[] m = model();
      ObjectNode body = Json.MAPPER.createObjectNode();
      body.put( "domain", m[ 0 ] ).put( "model", m[ 1 ] ).put( "distinct", true ).put( "limit", limit );
      body.putArray( "columns" ).addObject().put( "column", column ).put( "aggregation", "NONE" );
      if ( only != null ) {
        ObjectNode f = body.putArray( "filters" ).addObject().put( "column", column ).put( "op", "IN" );
        f.putArray( "values" ).add( only );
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
      List<StudioParams.Value> one = list( 2, asked );
      return one.size() >= 1 && one.get( 0 ).c.equals( asked ) ? one.get( 0 ) : null;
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
    TableData t = renderer.get().data( dash, widgetId, params, drill );
    t.chartPng = null;
    t.chartSvg = null;
    t.extras = null;
    t.colors = null;
    return t;
  }

  /** The whole dashboard as a PDF, with the checked parameters. */
  byte[] pdf( StudioParams params ) throws Exception {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    renderer.get().pdf( dash, params, out );
    return out.toByteArray();
  }

  /** The widget answer: its rows and the levels it can be drilled at. */
  static ObjectNode answer( TableData t, ArrayNode levels ) {
    ObjectNode o = Json.MAPPER.createObjectNode();
    o.set( "table", Json.parse( org.pentaho.studio.common.TableDataJson.write( t ) ) );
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
