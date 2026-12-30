/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.common.ai.AiSettings;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The natural-language widget builder (CWBA-151): "Sales by territory for the last 4 quarters as a stacked column"
 * becomes a widget. A language model gets the request and the source's metadata (names, captions, types and date
 * formats; never data rows) and answers with a small widget description, held to a JSON schema whose names are the
 * source's own. It never writes MDX or SQL: the browser turns the description into an analysis or report and runs it
 * as the user, so the user's permissions and row security apply.
 */
final class WidgetAssistant {
  private WidgetAssistant() {
  }

  /** Longest request accepted, and most names put into a schema (beyond that, names are checked after). */
  static final int MAX_REQUEST = 1000;
  static final int MAX_ENUM = 500;
  /** Most levels, measures or columns a source may offer the assistant; a bigger one is refused, not cut. */
  static final int MAX_NAMES = 3000;

  /** The language model: system and user text, and a JSON schema the answer must follow. Answers the JSON text. */
  interface Model {
    String complete( String system, String user, Map<String, Object> schema ) throws Exception;
  }

  /** Thrown when the model's answer names something the source lacks, or the model can't help. */
  static class Unusable extends Exception {
    Unusable( String message ) {
      super( message );
    }
  }

  // ------------------------------------------------------------------ settings

  /** The language-model services this plugin's own settings named before the shared provider (CWBA-967). */
  static final String ANTHROPIC = "anthropic";
  static final String OPENAI = "openai";
  /** Fields of the provider, model and key, which are set for all assistants in the Console now. */
  static final List<String> SHARED_FIELDS = List.of( "provider", "model", "apiKey", "clearKey", "anthropicKey", "openaiKey" );

  /**
   * What administrators set here: on or off, and whether insights and questions may send aggregated values. The AI
   * provider, model and key are shared by all assistants and set in the Console, under Administration, AI providers
   * (CWBA-967); {@link #ai} holds that setting as read. The service, model and keys this file held before are kept as
   * they are: the Console imported them once (CWBA-969), and they stay for a rollback.
   */
  static final class Settings {
    final boolean enabled;
    final String provider;
    final String model;
    final String anthropicKey;
    final String openaiKey;
    /**
     * Narrative insights (CWBA-153) may be worded by the model. Off unless an administrator turns it on: it sends
     * aggregated values (totals, changes, shares), not only names.
     */
    final boolean insightsSendData;
    /**
     * Viewers may ask a dashboard questions (CWBA-157). Off unless an administrator turns it on: answering sends the
     * results of the queries it runs (aggregated values with their labels) to the service.
     */
    final boolean askSendsData;
    /** The AI provider shared by all assistants; not set up until read. */
    final AiSettings ai;

    Settings( boolean enabled, String provider, String model, String anthropicKey, String openaiKey, boolean insightsSendData, boolean askSendsData ) {
      this( enabled, provider, model, anthropicKey, openaiKey, insightsSendData, askSendsData, AiSettings.none() );
    }

    private Settings( boolean enabled, String provider, String model, String anthropicKey, String openaiKey, boolean insightsSendData, boolean askSendsData,
                      AiSettings ai ) {
      this.insightsSendData = insightsSendData;
      this.askSendsData = askSendsData;
      this.enabled = enabled;
      this.provider = provider == null ? "" : provider;
      this.model = model == null ? "" : model;
      this.anthropicKey = anthropicKey == null ? "" : anthropicKey;
      this.openaiKey = openaiKey == null ? "" : openaiKey;
      this.ai = ai == null ? AiSettings.none() : ai;
    }

    /** On or off, with the switches off. */
    static Settings of( boolean enabled ) {
      return new Settings( enabled, null, null, null, null, false, false );
    }

    static Settings parse( String json ) {
      if ( json == null || json.isBlank() ) {
        return of( false );
      }
      JsonNode n = Json.parse( json );
      // "apiKey": the Anthropic key, as first stored
      return new Settings( n.path( "enabled" ).asBoolean( false ), Json.text( n, "provider", null ), Json.text( n, "model", null ),
        Json.text( n, "anthropicKey", Json.text( n, "apiKey", null ) ), Json.text( n, "openaiKey", null ), n.path( "insightsSendData" ).asBoolean( false ),
        n.path( "askSendsData" ).asBoolean( false ) );
    }

    /** These settings with the shared provider setting as read. */
    Settings withAi( AiSettings shared ) {
      return new Settings( enabled, provider, model, anthropicKey, openaiKey, insightsSendData, askSendsData, shared );
    }

    /** Turned on here, and the shared provider is set up. */
    boolean ready() {
      return enabled && ai.ready();
    }

    /** As stored: this plugin's switches, and the earlier service, model and keys as they were. */
    String toJson() {
      ObjectNode o = Json.MAPPER.createObjectNode();
      o.put( "enabled", enabled );
      if ( !provider.isEmpty() ) {
        o.put( "provider", provider );
      }
      if ( !model.isEmpty() ) {
        o.put( "model", model );
      }
      if ( !anthropicKey.isEmpty() ) {
        o.put( "anthropicKey", anthropicKey );
      }
      if ( !openaiKey.isEmpty() ) {
        o.put( "openaiKey", openaiKey );
      }
      o.put( "insightsSendData", insightsSendData ).put( "askSendsData", askSendsData );
      return o.toString();
    }

    /**
     * As the browser sees it: whether the assistant, insights and questions can be used; for administrators also this
     * plugin's switches and the shared provider's name and model (never a key).
     */
    Map<String, Object> view( boolean admin ) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "enabled", ready() );
      m.put( "insights", ready() && insightsSendData );
      m.put( "ask", ready() && askSendsData );
      if ( admin ) {
        m.put( "insightsSendData", insightsSendData );
        m.put( "askSendsData", askSendsData );
        m.put( "on", enabled );
        m.put( "ai", ai.summary() );
      }
      return m;
    }

    /** What restoring a saved copy would put back: this plugin's switches (the AI provider is the Console's). */
    Map<String, Object> restoreView() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "on", enabled );
      m.put( "insightsSendData", insightsSendData );
      m.put( "askSendsData", askSendsData );
      return m;
    }

    /**
     * These settings with an update from the admin form: "enabled", "insightsSendData" and "askSendsData"; the fields
     * left out stay. An update naming the provider, model or key is refused: those are set in the Console.
     */
    Settings with( JsonNode update ) {
      for ( String f : SHARED_FIELDS ) {
        if ( update.has( f ) ) {
          throw new IllegalArgumentException( "The AI provider, model and key are set for all assistants in the Console, under Administration, AI providers." );
        }
      }
      return new Settings( update.path( "enabled" ).asBoolean( enabled ), provider, model, anthropicKey, openaiKey,
        update.path( "insightsSendData" ).asBoolean( insightsSendData ), update.path( "askSendsData" ).asBoolean( askSendsData ), ai );
    }
  }

  // ------------------------------------------------------------------ schema

  static final List<String> CHARTS = List.of( "table", "column", "stackedColumn", "pctColumn", "bar", "stackedBar", "line", "area",
    "stackedArea", "pie", "donut", "scatter", "heatmap", "treemap" );
  static final List<String> AGGREGATIONS = List.of( "NONE", "SUM", "AVERAGE", "COUNT", "COUNT_DISTINCT", "MINIMUM", "MAXIMUM" );
  static final List<String> OPS = List.of( "EQUAL", "NOT_EQUAL", "IN", "NOT_IN", "GT", "GTE", "LT", "LTE", "BETWEEN", "CONTAINS", "BEGINSWITH" );

  /** Names a source offers: level / measure unique names for a cube, "category|column" for a report model. */
  static final class Names {
    final Set<String> levels = new LinkedHashSet<>();
    final Set<String> measures = new LinkedHashSet<>();
    final Set<String> columns = new LinkedHashSet<>();
    final boolean olap;

    Names( JsonNode catalog ) {
      olap = "olap".equals( Json.text( catalog, "kind", "" ) );
      catalog.path( "levels" ).forEach( l -> levels.add( Json.text( l, "u", "" ) ) );
      catalog.path( "measures" ).forEach( m -> measures.add( Json.text( m, "u", "" ) ) );
      catalog.path( "columns" ).forEach( c -> columns.add( Json.text( c, "category", "" ) + "|" + Json.text( c, "id", "" ) ) );
      levels.remove( "" );
      measures.remove( "" );
      columns.remove( "|" );
    }
  }

  static Map<String, Object> str() {
    return Map.of( "type", "string" );
  }

  static Map<String, Object> enumOf( Set<String> values ) {
    return values.isEmpty() || values.size() > MAX_ENUM ? str() : Map.of( "type", "string", "enum", new ArrayList<>( values ) );
  }

  static Map<String, Object> arrayOf( Map<String, Object> item ) {
    return Map.of( "type", "array", "items", item );
  }

  static Map<String, Object> object( Map<String, Object> props ) {
    Map<String, Object> o = new LinkedHashMap<>();
    o.put( "type", "object" );
    o.put( "properties", props );
    o.put( "required", new ArrayList<>( props.keySet() ) );
    o.put( "additionalProperties", false );
    return o;
  }

  static Map<String, Object> nullable( Map<String, Object> schema ) {
    return Map.of( "anyOf", List.of( schema, Map.of( "type", "null" ) ) );
  }

  /** The JSON schema of the answer for this source: every name is one of the source's own. */
  static Map<String, Object> schema( JsonNode catalog ) {
    Names n = new Names( catalog );
    Map<String, Object> p = new LinkedHashMap<>();
    p.put( "title", str() );
    p.put( "problem", nullable( str() ) );
    if ( n.olap ) {
      Map<String, Object> level = enumOf( n.levels );
      Map<String, Object> measure = enumOf( n.measures );
      p.put( "chart", Map.of( "type", "string", "enum", CHARTS ) );
      p.put( "rows", arrayOf( level ) );
      p.put( "columns", arrayOf( level ) );
      p.put( "measures", arrayOf( measure ) );
      Map<String, Object> filter = new LinkedHashMap<>();
      filter.put( "level", level );
      filter.put( "members", arrayOf( str() ) );
      filter.put( "exclude", Map.of( "type", "boolean" ) );
      p.put( "filters", arrayOf( object( filter ) ) );
      Map<String, Object> latest = new LinkedHashMap<>();
      latest.put( "level", level );
      latest.put( "count", Map.of( "type", "integer" ) );
      p.put( "latest", nullable( object( latest ) ) );
      Map<String, Object> top = new LinkedHashMap<>();
      top.put( "level", level );
      top.put( "count", Map.of( "type", "integer" ) );
      top.put( "measure", measure );
      top.put( "bottom", Map.of( "type", "boolean" ) );
      p.put( "top", nullable( object( top ) ) );
    } else {
      Map<String, Object> column = enumOf( n.columns );
      Map<String, Object> col = new LinkedHashMap<>();
      col.put( "column", column );
      col.put( "aggregation", Map.of( "type", "string", "enum", AGGREGATIONS ) );
      p.put( "columns", arrayOf( object( col ) ) );
      p.put( "groups", arrayOf( column ) );
      Map<String, Object> filter = new LinkedHashMap<>();
      filter.put( "column", column );
      filter.put( "op", Map.of( "type", "string", "enum", OPS ) );
      filter.put( "values", arrayOf( str() ) );
      p.put( "filters", arrayOf( object( filter ) ) );
      Map<String, Object> sort = new LinkedHashMap<>();
      sort.put( "column", column );
      sort.put( "descending", Map.of( "type", "boolean" ) );
      p.put( "sort", nullable( object( sort ) ) );
      p.put( "limit", nullable( Map.of( "type", "integer" ) ) );
    }
    return object( p );
  }

  // ------------------------------------------------------------------ prompt

  static final String OLAP_INSTRUCTIONS = String.join( "\n",
    "You turn a business user's request into one dashboard widget over an OLAP cube. The user message lists the cube's",
    "levels (with their hierarchy and, for time levels, a date format) and measures. Answer with the widget description",
    "the schema defines, using only names from the lists.",
    "",
    "- rows: the levels the request breaks the numbers down by (\"by territory\" -> the Territory level). Put a time level",
    "  on the rows for a trend over time. columns: a second breakdown shown across (\"by year\" next to \"by territory\"),",
    "  or none. Never put two levels of the same hierarchy on different axes.",
    "- measures: at least one; the measure the request names, or the main amount (sales, revenue) when none is named.",
    "- latest: \"the last 4 quarters\", \"past 12 months\" -> the time level and the count. It means the most recent periods",
    "  that have data. Put that level on the rows (or columns) as well unless the request only wants a total.",
    "- top: \"top 5 products by sales\" -> the level, count and measure (bottom true for \"worst\" or \"bottom\").",
    "- filters: specific members the request names (\"for EMEA\", \"only Classic Cars\"), by their name as the user would",
    "  say it, on the level they belong to; exclude true for \"except\" / \"excluding\".",
    "- chart: the chart the request names; otherwise column for one breakdown, stackedColumn for two, line for a trend",
    "  over time, table for many measures or a detailed list.",
    "- title: a short title in the user's words, without the chart type.",
    "- problem: null when the widget answers the request. When it can't be answered from this cube (data it doesn't",
    "  hold, a calculation it can't make), say what's missing in one sentence and still return the closest widget.",
    "If the message includes an error from a previous attempt, fix what caused it." );

  static final String META_INSTRUCTIONS = String.join( "\n",
    "You turn a business user's request into one report (a table) over a reporting model. The user message lists the",
    "model's columns (category, id, caption, data type). Answer with the report description the schema defines, naming",
    "columns as \"category|id\" exactly as listed.",
    "",
    "- columns: what the report shows, in order. Numbers that should add up per line get SUM (COUNT for counting rows,",
    "  AVERAGE when asked); text and dates get NONE. A report with any aggregated column totals per distinct value of",
    "  the NONE columns.",
    "- groups: only when the request asks for sections (\"grouped by country\").",
    "- filters: conditions the request states. Dates as yyyy-mm-dd; IN / NOT_IN take several values; BETWEEN two.",
    "- sort and limit: \"top 10 customers by sales\" -> sort on that column descending and limit 10.",
    "- title: a short title in the user's words.",
    "- problem: null when the report answers the request; otherwise one sentence on what's missing, with the closest report.",
    "If the message includes an error from a previous attempt, fix what caused it." );

  /** The user message: the request, the source's metadata, and a previous attempt's answer and error, if any. */
  static String message( String request, JsonNode catalog, JsonNode previous, String error ) {
    StringBuilder sb = new StringBuilder();
    sb.append( "Request: " ).append( request.trim() ).append( "\n\n" );
    sb.append( catalogText( catalog ) );
    if ( error != null && !error.isBlank() ) {
      sb.append( "\nYour previous answer:\n" ).append( previous == null ? "(none)" : previous.toString() )
        .append( "\nIt failed: " ).append( error.trim() ).append( '\n' );
    }
    return sb.toString();
  }

  /** A source's names as the model reads them: levels and measures of a cube, or a model's columns. */
  static String catalogText( JsonNode catalog ) {
    StringBuilder sb = new StringBuilder();
    if ( "olap".equals( Json.text( catalog, "kind", "" ) ) ) {
      sb.append( "Cube: " ).append( Json.text( catalog, "cube", "" ) ).append( "\nLevels (unique name | caption | hierarchy | date format):\n" );
      catalog.path( "levels" ).forEach( l -> sb.append( "- " ).append( Json.text( l, "u", "" ) ).append( " | " ).append( Json.text( l, "caption", "" ) )
        .append( " | " ).append( Json.text( l, "hierarchy", "" ) ).append( Json.text( l, "dateFormat", null ) == null ? "" : " | " + Json.text( l, "dateFormat", "" ) ).append( '\n' ) );
      sb.append( "Measures (unique name | caption):\n" );
      catalog.path( "measures" ).forEach( m -> sb.append( "- " ).append( Json.text( m, "u", "" ) ).append( " | " ).append( Json.text( m, "caption", "" ) ).append( '\n' ) );
    } else {
      sb.append( "Model: " ).append( Json.text( catalog, "model", "" ) ).append( "\nColumns (category|id | caption | data type):\n" );
      catalog.path( "columns" ).forEach( c -> sb.append( "- " ).append( Json.text( c, "category", "" ) ).append( '|' ).append( Json.text( c, "id", "" ) )
        .append( " | " ).append( Json.text( c, "caption", "" ) ).append( " | " ).append( Json.text( c, "dataType", "" ) ).append( '\n' ) );
    }
    return sb.toString();
  }

  // ------------------------------------------------------------------ the answer

  /** Asks the model, and checks the answer names only what the source has (the schema already should). */
  static JsonNode build( Model model, String request, JsonNode catalog, JsonNode previous, String error ) throws Exception {
    if ( request == null || request.isBlank() ) {
      throw new Unusable( "Describe the widget you want." );
    }
    if ( request.length() > MAX_REQUEST ) {
      throw new Unusable( "That request is too long (at most " + MAX_REQUEST + " characters)." );
    }
    Names names = new Names( catalog );
    if ( names.levels.size() + names.measures.size() + names.columns.size() > MAX_NAMES ) {
      throw new Unusable( "This source has too many fields for the assistant (more than " + MAX_NAMES + ")." );
    }
    if ( names.olap ? names.measures.isEmpty() : names.columns.isEmpty() ) {
      throw new Unusable( "This source has nothing to build a widget from." );
    }
    String system = names.olap ? OLAP_INSTRUCTIONS : META_INSTRUCTIONS;
    String text = model.complete( system, message( request, catalog, previous, error ), schema( catalog ) );
    JsonNode answer;
    try {
      answer = Json.parse( text );
    } catch ( RuntimeException e ) {
      throw new Unusable( "The assistant's answer couldn't be read." );
    }
    check( answer, names );
    return answer;
  }

  static void check( JsonNode a, Names n ) throws Unusable {
    if ( n.olap ) {
      if ( a.path( "measures" ).size() == 0 ) {
        throw new Unusable( "The assistant didn't pick a measure." );
      }
      for ( String axis : new String[] { "rows", "columns" } ) {
        for ( JsonNode l : a.path( axis ) ) {
          need( n.levels, l.asText(), "level" );
        }
      }
      for ( JsonNode m : a.path( "measures" ) ) {
        need( n.measures, m.asText(), "measure" );
      }
      for ( JsonNode f : a.path( "filters" ) ) {
        need( n.levels, Json.text( f, "level", "" ), "level" );
      }
      if ( a.path( "latest" ).isObject() ) {
        need( n.levels, Json.text( a.path( "latest" ), "level", "" ), "level" );
      }
      if ( a.path( "top" ).isObject() ) {
        need( n.levels, Json.text( a.path( "top" ), "level", "" ), "level" );
        need( n.measures, Json.text( a.path( "top" ), "measure", "" ), "measure" );
      }
    } else {
      if ( a.path( "columns" ).size() == 0 ) {
        throw new Unusable( "The assistant didn't pick any columns." );
      }
      for ( JsonNode c : a.path( "columns" ) ) {
        need( n.columns, Json.text( c, "column", "" ), "column" );
      }
      for ( JsonNode g : a.path( "groups" ) ) {
        need( n.columns, g.asText(), "column" );
      }
      for ( JsonNode f : a.path( "filters" ) ) {
        need( n.columns, Json.text( f, "column", "" ), "column" );
      }
      if ( a.path( "sort" ).isObject() ) {
        need( n.columns, Json.text( a.path( "sort" ), "column", "" ), "column" );
      }
    }
  }

  private static void need( Set<String> known, String name, String what ) throws Unusable {
    if ( !known.contains( name ) ) {
      throw new Unusable( "The assistant named a " + what + " this source doesn't have (" + name + ")." );
    }
  }

  /** The metadata kept for the log line: the source, not its full list of names. */
  static String source( JsonNode catalog ) {
    return "olap".equals( Json.text( catalog, "kind", "" ) )
      ? Json.text( catalog, "catalog", "" ) + " / " + Json.text( catalog, "cube", "" )
      : Json.text( catalog, "domain", "" ) + " / " + Json.text( catalog, "model", "" );
  }

  // ------------------------------------------------------------------ narrative insights (CWBA-153)

  static final String INSIGHT_INSTRUCTIONS = String.join( "\n",
    "You write the caption under one dashboard chart: one or two short, plain sentences for a business reader.",
    "The user message holds facts already computed from the chart's data, and a template wording of them.",
    "- Say what matters most first. You may leave facts out; never add one.",
    "- Use only numbers that appear in the facts, written exactly as they are there. No other numbers, no rounding,",
    "  no totals or differences of your own, no dates or counts that aren't in the facts.",
    "- Describe; don't explain causes, predict, or advise.",
    "- Answer with the caption in the schema's text field." );

  private static final int INSIGHT_CACHE = 500;
  /** Captions already worded, by their input: the same facts under the same filters cost one call. */
  private static final Map<String, String> WORDED = java.util.Collections.synchronizedMap( new LinkedHashMap<String, String>( 64, 0.75f, true ) {
    @Override
    protected boolean removeEldestEntry( Map.Entry<String, String> e ) {
      return size() > INSIGHT_CACHE;
    }
  } );

  /**
   * The facts worded by the model, or null when its caption uses a number the facts don't have (the caller then shows
   * the template). The caption is never longer than 400 characters.
   */
  static String insight( Model model, String measure, String unit, JsonNode facts, String template ) throws Exception {
    String user = "Measure: " + measure + "\nRows: " + ( unit == null ? "a breakdown (categories)" : "periods (" + unit + "s), oldest first" )
      + "\nFacts:\n" + facts + "\nTemplate wording:\n" + template;
    String key = user;
    String cached = WORDED.get( key );
    if ( cached != null ) {
      return cached;
    }
    Map<String, Object> props = new LinkedHashMap<>();
    props.put( "text", str() );
    String answer = model.complete( INSIGHT_INSTRUCTIONS, user, object( props ) );
    String text = Json.text( Json.parse( answer ), "text", "" ).trim();
    if ( text.isEmpty() || text.length() > 400 || !Insights.numbersOutside( text, facts, measure ).isEmpty() ) {
      return null;
    }
    WORDED.put( key, text );
    return text;
  }

  // ------------------------------------------------------------------ what the model sees, built on the server

  /**
   * What the model sees of a cube, from its tree as {@code GET olap/cube} answers it for the user: level and measure
   * unique names, captions, hierarchies and date formats. No members, no data. Mirrors cubeCatalog in assistant.ts.
   */
  static JsonNode cubeCatalog( JsonNode meta ) {
    ObjectNode out = Json.MAPPER.createObjectNode();
    out.put( "kind", "olap" ).put( "catalog", Json.text( meta, "catalog", "" ) ).put( "cube", Json.text( meta, "cube", "" ) );
    com.fasterxml.jackson.databind.node.ArrayNode levels = out.putArray( "levels" );
    for ( JsonNode d : meta.path( "dimensions" ) ) {
      if ( "MEASURE".equals( Json.text( d, "type", "" ) ) || "[Measures]".equals( Json.text( d, "uniqueName", "" ) ) ) {
        continue;
      }
      for ( JsonNode h : d.path( "hierarchies" ) ) {
        boolean noAll = h.has( "hasAll" ) && !h.path( "hasAll" ).asBoolean( true );
        for ( JsonNode l : h.path( "levels" ) ) {
          if ( l.path( "depth" ).asInt( 0 ) == 0 && !noAll ) {
            continue;
          }
          boolean prefix = h.path( "levels" ).size() > 1 || d.path( "hierarchies" ).size() > 1;
          ObjectNode lv = levels.addObject();
          lv.put( "u", Json.text( l, "uniqueName", "" ) );
          lv.put( "caption", prefix ? Json.text( d, "caption", "" ) + " › " + Json.text( l, "caption", "" ) : Json.text( l, "caption", "" ) );
          lv.put( "hierarchy", Json.text( h, "uniqueName", "" ) );
          String df = Json.text( l, "dateFormat", null );
          if ( df != null ) {
            lv.put( "dateFormat", df );
          }
        }
      }
    }
    com.fasterxml.jackson.databind.node.ArrayNode measures = out.putArray( "measures" );
    for ( JsonNode m : meta.path( "measures" ) ) {
      measures.addObject().put( "u", Json.text( m, "uniqueName", "" ) ).put( "caption", Json.text( m, "caption", "" ) );
    }
    return out;
  }

  /** What the model sees of a reporting model: its columns' ids, categories, names and types. Mirrors modelCatalog. */
  static JsonNode modelCatalog( JsonNode model ) {
    ObjectNode out = Json.MAPPER.createObjectNode();
    out.put( "kind", "meta" ).put( "domain", Json.text( model, "domain", "" ) ).put( "model", Json.text( model, "model", "" ) );
    com.fasterxml.jackson.databind.node.ArrayNode cols = out.putArray( "columns" );
    for ( JsonNode c : model.path( "categories" ) ) {
      for ( JsonNode col : c.path( "columns" ) ) {
        cols.addObject().put( "id", Json.text( col, "id", "" ) ).put( "category", Json.text( c, "id", "" ) )
          .put( "caption", Json.text( col, "name", "" ) ).put( "dataType", Json.text( col, "dataType", "STRING" ) );
      }
    }
    return out;
  }

  /** Text for one log line: line breaks and other control characters escaped, so a request can't forge log lines. */
  static String oneLine( String s ) {
    if ( s == null ) {
      return "";
    }
    StringBuilder b = new StringBuilder( s.length() );
    for ( char c : s.toCharArray() ) {
      if ( c == '\n' ) {
        b.append( "\\n" );
      } else if ( c == '\r' ) {
        b.append( "\\r" );
      } else if ( c < 0x20 || c == 0x7f || c == '\u2028' || c == '\u2029' ) {
        b.append( String.format( "\\u%04x", (int) c ) );
      } else {
        b.append( c );
      }
    }
    return b.toString();
  }
}
