/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "Ask this dashboard" (CWBA-157). A viewer asks a question about a dashboard's cube; the assistant answers in steps.
 * Each step is one structured answer (the same structured output the widget assistant uses, so it works with either
 * service): either queries to run, in the widget assistant's own query form, or the answer. The browser runs the
 * queries as the user, with the dashboard's current filters applied, and sends their results back with the next step.
 * An answer names its figures, and every figure must be a value one of the queries returned, or say exactly how it is
 * worked out from such values (its op and sources), which the server recomputes.
 */
final class DashboardQuestions {
  private DashboardQuestions() {
  }

  /** Steps a question may take: at most this many rounds of queries before the answer. */
  static final int MAX_STEPS = 4;
  static final int MAX_QUERIES = 3;
  static final int MAX_ROWS = 50;
  static final int MAX_COLUMNS = 12;
  static final int MAX_CELL = 80;
  static final int MAX_FIGURES = 12;
  static final int MAX_TEXT = 3000;
  /** How a figure comes from its query: copied, worked out from named values, or from a whole column. */
  static final List<String> OPS = List.of( "value", "difference", "sum", "ratio", "percent", "percent_change", "share", "total", "max", "min" );

  /** Ops that add a measure's values up, so that they only mean something for a sum or a count (CWBA-417). */
  static final Set<String> ADDING = Set.of( "sum", "total", "share" );

  static final String INSTRUCTIONS = String.join( "\n",
    "You answer a business user's question about a dashboard built on an OLAP cube. The message lists the cube's levels",
    "and measures, the dashboard's widgets, the filters the viewer has set, and the results of the queries you asked for",
    "in earlier steps.",
    "",
    "Work in steps. Each step, answer with the schema:",
    "- action \"query\": ask for one to " + MAX_QUERIES + " queries that would show the numbers you need. Each query has a short",
    "  id (q1, q2, ...; new ids each step) and is described like a widget: rows, columns, measures, filters, latest, top,",
    "  using only names from the lists. Name members the way the user says them (\"EMEA\", \"Classic Cars\").",
    "  Leave text empty and figures empty.",
    "- action \"answer\": once the results hold what you need. text answers the question in two to five plain sentences.",
    "  figures lists every number from the data that the text uses: a short label, the value exactly as the query",
    "  returned it (digits only, no thousands separators, no units), the id of the query it came from, and op:",
    "  - op \"value\": a number the query returned. of empty, column null.",
    "  - a number you work out from that query's values says how: op \"difference\" (of [a, b]: a - b), \"sum\" (of: two",
    "    or more values), \"ratio\" (of [a, b]: a / b), \"percent\" (of [part, whole]: 100 * part / whole, a share),",
    "    \"percent_change\" (of [new, old]: 100 * (new - old) / old), \"share\" (of [part] and column: 100 * part / the",
    "    column's total, when the results have no total row). Each value in of is exactly as the query returned it.",
    "    Round a worked-out value to two decimals; it's checked to the decimals you give.",
    "    difference and percent_change are signed: a fall is negative. To state a fall as a positive amount (\"fell by",
    "    613721.45\"), give the positive value and direction \"down\". Otherwise direction is \"none\".",
    "  - op \"total\": the sum of a result column (column: its name as the results show it). of empty.",
    "  - op \"max\" / \"min\": the highest or lowest value in a result column (column: its name, of empty), or of a list",
    "    of worked-out values (of: those values, column null), each of which must also be a figure in this answer. Use",
    "    the list form for \"grew the most\": list each candidate's difference as a figure, then max over them.",
    "  Every figure is recomputed from the results; one that doesn't match comes back to you. Leave queries empty.",
    "  Every number in text, labels and problem is checked too: it must be one of the figures (rounded is fine), or come",
    "  from the question, a filter, a query or a name in the results. A sentence with any other number is left out.",
    "",
    "Rules:",
    "- The viewer's filters are already applied to every query you run. Don't repeat them as filters; mention them",
    "  when they matter (\"for EMEA in 2004\").",
    "- Only state numbers that the query results show. If the data can't answer the question, say so in text with",
    "  action \"answer\", and put what's missing in problem.",
    "- Some measures can't be added up (averages, distinct counts, ratios); the message lists them. Never use op sum,",
    "  total or share on them, and never state their values added up. For such a measure's total, ask a query with that",
    "  measure and no rows or columns: the cube works it out. If you can't get it, say in text, in plain words, that the",
    "  total can't be given and why.",
    "- Prefer one query that shows the comparison (for example months on the rows) to several narrow ones.",
    "- Highest, lowest, most, least, top, largest, smallest, biggest, peak: any such word in text needs a figure of op",
    "  \"max\" or \"min\" over every candidate (a whole result column, or a list of worked-out figures), or a query",
    "  with top N among your steps. An answer that uses these words without one comes back to you.",
    "- Row labels can repeat across periods (Jan of each year); a label then carries its path (\"2004 QTR1\").",
    "- \"Why\" questions: show what changed and where (which territory, product line or customer moved the most), and",
    "  say plainly that the data shows what happened, not the reason behind it.",
    "- problem: null normally; one sentence when part of the question can't be answered from this cube.",
    "If the message says your previous step failed, fix what caused it." );

  /** One structured answer per step: the queries to run, or the answer with its figures. */
  static Map<String, Object> schema( JsonNode catalog ) {
    Map<String, Object> query = new LinkedHashMap<>();
    query.put( "id", WidgetAssistant.str() );
    query.put( "query", WidgetAssistant.schema( catalog ) );
    Map<String, Object> figure = new LinkedHashMap<>();
    figure.put( "label", WidgetAssistant.str() );
    figure.put( "value", WidgetAssistant.str() );
    figure.put( "query", WidgetAssistant.str() );
    figure.put( "op", Map.of( "type", "string", "enum", OPS ) );
    figure.put( "of", WidgetAssistant.arrayOf( WidgetAssistant.str() ) );
    figure.put( "column", WidgetAssistant.nullable( WidgetAssistant.str() ) );
    figure.put( "direction", Map.of( "type", "string", "enum", List.of( "none", "up", "down" ) ) );
    Map<String, Object> p = new LinkedHashMap<>();
    p.put( "action", Map.of( "type", "string", "enum", List.of( "query", "answer" ) ) );
    p.put( "queries", WidgetAssistant.arrayOf( WidgetAssistant.object( query ) ) );
    p.put( "text", WidgetAssistant.str() );
    p.put( "figures", WidgetAssistant.arrayOf( WidgetAssistant.object( figure ) ) );
    p.put( "problem", WidgetAssistant.nullable( WidgetAssistant.str() ) );
    return WidgetAssistant.object( p );
  }

  /** The user message: question, cube, dashboard, the viewer's filters, and every earlier step with its results. */
  static String message( String question, JsonNode catalog, JsonNode context, JsonNode steps, boolean last, String error ) {
    StringBuilder sb = new StringBuilder();
    sb.append( "Question: " ).append( question.trim() ).append( "\n\n" );
    sb.append( WidgetAssistant.catalogText( catalog ) );
    List<String> cannot = new java.util.ArrayList<>();
    catalog.path( "measures" ).forEach( m -> {
      if ( !m.path( "adds" ).asBoolean( false ) ) {
        cannot.add( Json.text( m, "caption", Json.text( m, "u", "" ) ) );
      }
    } );
    if ( !cannot.isEmpty() ) {
      sb.append( "Measures that can't be added up: " ).append( String.join( ", ", cannot ) ).append( '\n' );
    }
    sb.append( "\nDashboard: " ).append( clip( Json.text( context, "title", "" ), 200 ) ).append( '\n' );
    if ( context.path( "widgets" ).size() > 0 ) {
      sb.append( "Widgets:\n" );
      int n = 0;
      for ( JsonNode w : context.path( "widgets" ) ) {
        if ( n++ == 40 ) {
          break;
        }
        sb.append( "- " ).append( clip( w.asText( "" ), 200 ) ).append( '\n' );
      }
    }
    sb.append( "Filters the viewer has set (already applied to every query): " );
    if ( context.path( "filters" ).size() == 0 ) {
      sb.append( "none\n" );
    } else {
      sb.append( '\n' );
      int n = 0;
      for ( JsonNode f : context.path( "filters" ) ) {
        if ( n++ == 20 ) {
          break;
        }
        sb.append( "- " ).append( clip( f.asText( "" ), 200 ) ).append( '\n' );
      }
    }
    int i = 0;
    for ( JsonNode step : steps ) {
      sb.append( "\nStep " ).append( ++i ).append( ": you asked for\n" );
      for ( JsonNode q : step.path( "queries" ) ) {
        sb.append( "- " ).append( clip( Json.text( q, "id", "" ), 40 ) ).append( ": " ).append( q.path( "query" ).toString() ).append( '\n' );
      }
      sb.append( "Results:\n" );
      for ( JsonNode r : step.path( "results" ) ) {
        sb.append( "[" ).append( clip( Json.text( r, "id", "" ), 40 ) ).append( "] " );
        String err = Json.text( r, "error", null );
        if ( err != null ) {
          sb.append( "failed: " ).append( clip( err, 300 ) ).append( '\n' );
          continue;
        }
        sb.append( String.join( " | ", texts( r.path( "columns" ), MAX_COLUMNS ) ) ).append( '\n' );
        int rows = 0;
        for ( JsonNode row : r.path( "rows" ) ) {
          if ( rows++ == MAX_ROWS ) {
            break;
          }
          sb.append( String.join( " | ", texts( row, MAX_COLUMNS ) ) ).append( '\n' );
        }
        if ( r.path( "truncated" ).asBoolean( false ) ) {
          sb.append( "(more rows not shown)\n" );
        }
      }
    }
    if ( last ) {
      sb.append( "\nThis is the last step: answer now (action \"answer\") with what the results show.\n" );
    }
    if ( error != null && !error.isBlank() ) {
      sb.append( "\nYour previous step failed: " ).append( error.trim() ).append( '\n' );
    }
    return sb.toString();
  }

  /** Asks for the next step; an unusable one goes back to the model once with the reason. */
  static JsonNode next( WidgetAssistant.Model model, String question, JsonNode catalog, JsonNode context, JsonNode steps ) throws Exception {
    if ( question == null || question.isBlank() ) {
      throw new WidgetAssistant.Unusable( "Ask a question." );
    }
    if ( question.length() > WidgetAssistant.MAX_REQUEST ) {
      throw new WidgetAssistant.Unusable( "That question is too long (at most " + WidgetAssistant.MAX_REQUEST + " characters)." );
    }
    if ( steps.size() > MAX_STEPS ) {
      throw new WidgetAssistant.Unusable( "That question took too many steps." );
    }
    WidgetAssistant.Names names = new WidgetAssistant.Names( catalog );
    if ( !names.olap ) {
      throw new WidgetAssistant.Unusable( "Questions work on cubes for now." );
    }
    boolean last = steps.size() == MAX_STEPS;
    String error = null;
    NotAddable refused = null;
    JsonNode kept = null;
    for ( int attempt = 0; attempt < 2; attempt++ ) {
      String text = model.complete( INSTRUCTIONS, message( question, catalog, context, steps, last, error ), schema( catalog ) );
      try {
        JsonNode step;
        try {
          step = Json.parse( text );
        } catch ( RuntimeException e ) {
          throw new WidgetAssistant.Unusable( "The step couldn't be read as JSON." );
        }
        check( step, names, steps, last, catalog );
        if ( "answer".equals( Json.text( step, "action", "" ) ) && ( refused == null || !mentions( Json.text( step, "text", "" ), refused.value ) ) ) {
          AnswerNumbers numbers = new AnswerNumbers( question, context, steps, step.path( "figures" ), catalog );
          Set<String> unbacked = unbacked( step, numbers );
          step = onlyBacked( step, numbers );
          if ( attempt == 0 && !unbacked.isEmpty() ) {
            kept = step;
            throw new WidgetAssistant.Unusable( "The answer states " + clip( String.join( ", ", unbacked ), 200 ) + ", but no figure, question, filter or name in the results has "
              + ( unbacked.size() == 1 ? "that number" : "those numbers" ) + ". List each as a figure from a query, correct it, or leave it out." );
          }
        }
        return refused == null ? step : explained( step, refused, steps );
      } catch ( WidgetAssistant.Unusable e ) {
        if ( e instanceof NotAddable n ) {
          refused = n;
        }
        if ( attempt == 1 && refused != null ) {
          return refusal( refused );
        }
        if ( attempt == 1 && kept != null ) {
          // the second try is no use at all: the first answer, less what nothing backs
          return kept;
        }
        if ( attempt == 1 ) {
          throw e;
        }
        error = e.getMessage();
      }
    }
    throw new WidgetAssistant.Unusable( "The assistant couldn't answer." );
  }

  // ------------------------------------------------------------------ numbers in the answer's sentences (CWBA-421)

  /** The numbers an answer states in words of its own that nothing backs. */
  private static Set<String> unbacked( JsonNode step, AnswerNumbers numbers ) {
    Set<String> out = new java.util.LinkedHashSet<>( numbers.unbacked( Json.text( step, "text", "" ) ) );
    out.addAll( numbers.unbacked( Json.text( step, "problem", "" ) ) );
    step.path( "figures" ).forEach( f -> out.addAll( numbers.unbacked( Json.text( f, "label", "" ) ) ) );
    return out;
  }

  /** The answer without the sentences, labels and problem that state such a number, and a note when a sentence is gone. */
  private static JsonNode onlyBacked( JsonNode step, AnswerNumbers numbers ) {
    com.fasterxml.jackson.databind.node.ObjectNode out = step.deepCopy();
    AnswerNumbers.Kept kept = numbers.keep( Json.text( step, "text", "" ) );
    if ( kept.leftOut() > 0 ) {
      String note = kept.text().isEmpty() ? "I can’t give an answer that the data backs. Try asking for one number, or about a shorter period."
        : kept.text() + "\n\n" + ( kept.leftOut() == 1 ? "I left out a sentence because the data I read doesn’t back a number in it."
          : "I left out " + kept.leftOut() + " sentences because the data I read doesn’t back the numbers in them." );
      out.put( "text", note ).put( "leftOut", kept.leftOut() );
    }
    if ( !numbers.unbacked( Json.text( step, "problem", "" ) ).isEmpty() ) {
      out.putNull( "problem" );
    }
    for ( JsonNode f : out.path( "figures" ) ) {
      if ( !numbers.unbacked( Json.text( f, "label", "" ) ).isEmpty() ) {
        ( (com.fasterxml.jackson.databind.node.ObjectNode) f ).put( "label", "Figure" );
      }
    }
    return out;
  }

  /** A step is usable when its queries name only the cube's own fields, and its answer's figures are query results. */
  static void check( JsonNode step, WidgetAssistant.Names names, JsonNode steps, boolean last, JsonNode catalog ) throws WidgetAssistant.Unusable {
    String action = Json.text( step, "action", "" );
    if ( "query".equals( action ) ) {
      if ( last ) {
        throw new WidgetAssistant.Unusable( "No more queries: answer with what the results show." );
      }
      JsonNode queries = step.path( "queries" );
      if ( queries.size() == 0 || queries.size() > MAX_QUERIES ) {
        throw new WidgetAssistant.Unusable( "Ask for one to " + MAX_QUERIES + " queries." );
      }
      Set<String> used = queryIds( steps );
      for ( JsonNode q : queries ) {
        String id = Json.text( q, "id", "" );
        if ( id.isBlank() || id.length() > 40 || !used.add( id ) ) {
          throw new WidgetAssistant.Unusable( "Give each query a new short id (\"" + clip( id, 40 ) + "\" is missing, too long or already used)." );
        }
        WidgetAssistant.check( q.path( "query" ), names );
      }
      return;
    }
    if ( !"answer".equals( action ) ) {
      throw new WidgetAssistant.Unusable( "The action must be \"query\" or \"answer\"." );
    }
    String text = Json.text( step, "text", "" );
    if ( text.isBlank() || text.length() > MAX_TEXT ) {
      throw new WidgetAssistant.Unusable( "Answer in a few sentences (at most " + MAX_TEXT + " characters)." );
    }
    JsonNode figures = step.path( "figures" );
    if ( figures.size() > MAX_FIGURES ) {
      throw new WidgetAssistant.Unusable( "List at most " + MAX_FIGURES + " figures." );
    }
    Map<String, JsonNode> results = results( steps );
    for ( JsonNode f : figures ) {
      String q = Json.text( f, "query", "" );
      String value = Json.text( f, "value", "" );
      JsonNode r = results.get( q );
      if ( r == null ) {
        throw new WidgetAssistant.Unusable( "Figure \"" + clip( Json.text( f, "label", "" ), 60 ) + "\" names query " + clip( q, 40 ) + ", which returned no results." );
      }
      NotAddable no = notAddable( f, r, query( steps, q ), catalog );
      if ( no != null ) {
        throw no;
      }
      String problem = overFigures( f ) ? overList( f, figures ) : backed( f, r );
      if ( problem != null ) {
        throw new WidgetAssistant.Unusable( "Figure \"" + clip( Json.text( f, "label", "" ), 60 ) + "\" (" + clip( value, 40 ) + ") from query " + q + ": " + problem );
      }
    }
    String word = superlative( text );
    if ( word != null && !backsSuperlative( figures, steps ) ) {
      throw new WidgetAssistant.Unusable( "The answer says \"" + word + "\" but nothing backs it: add a figure of op max or min over every"
        + " candidate (a result column, or a list of figures), or ask a query with top N first." );
    }
  }

  // ------------------------------------------------------------------ totals that don't exist (CWBA-417)

  /** A figure that adds up what can't be added up: {@code plain} is the reason as the viewer reads it. */
  static final class NotAddable extends WidgetAssistant.Unusable {
    private static final long serialVersionUID = 1L;
    final String plain;
    final String measure;
    /** The added-up number the answer gave, which must not come back in its text. */
    final String value;

    NotAddable( String message, String plain, String measure, String value ) {
      super( message );
      this.plain = plain;
      this.measure = measure;
      this.value = value;
    }
  }

  /** The cube's names as for the widget assistant, with whether each measure's values may be added up, and what it is. */
  static JsonNode catalog( JsonNode meta ) {
    JsonNode catalog = WidgetAssistant.cubeCatalog( meta );
    Map<String, JsonNode> byName = new LinkedHashMap<>();
    meta.path( "measures" ).forEach( m -> byName.put( Json.text( m, "uniqueName", "" ), m ) );
    for ( JsonNode m : catalog.path( "measures" ) ) {
      JsonNode of = byName.get( Json.text( m, "u", "" ) );
      String aggregator = of == null ? "" : Json.text( of, "aggregator", "" ).toUpperCase( java.util.Locale.ROOT );
      String is = switch ( aggregator ) {
        case "AVG" -> "it's an average";
        case "MIN" -> "it's a lowest value";
        case "MAX" -> "it's a highest value";
        default -> of != null && of.path( "calculated" ).asBoolean( false ) ? "it's worked out from other numbers" : "it isn't a plain sum or count";
      };
      ( (com.fasterxml.jackson.databind.node.ObjectNode) m ).put( "adds", "SUM".equals( aggregator ) || "COUNT".equals( aggregator ) ).put( "is", is );
    }
    return catalog;
  }

  /** The query an earlier step ran under this id. */
  private static JsonNode query( JsonNode steps, String id ) {
    for ( JsonNode s : steps ) {
      for ( JsonNode q : s.path( "queries" ) ) {
        if ( id.equals( Json.text( q, "id", "" ) ) ) {
          return q.path( "query" );
        }
      }
    }
    return Json.MAPPER.missingNode();
  }

  /**
   * Why a figure may not add its values up, or null when it may (or doesn't). A column holds the query's only measure,
   * or the measure it's named after; when neither says, every measure of the query has to add up. For op sum, no column
   * holding one of its values may be a measure that doesn't. A total or share of a result that was cut short is refused
   * too: the rows shown aren't all there are.
   */
  static NotAddable notAddable( JsonNode figure, JsonNode result, JsonNode query, JsonNode catalog ) {
    String op = Json.text( figure, "op", "value" );
    if ( !ADDING.contains( op ) ) {
      return null;
    }
    String value = Json.text( figure, "value", "" );
    JsonNode cols = result.path( "columns" );
    String column = Json.text( figure, "column", "" ).trim();
    for ( int j = 0; j < cols.size(); j++ ) {
      String name = cols.get( j ).asText( "" ).trim();
      boolean uses = false;
      if ( "sum".equals( op ) ) {
        for ( JsonNode v : figure.path( "of" ) ) {
          uses |= returned( v.asText( "" ), result, j );
        }
      } else {
        uses = name.equalsIgnoreCase( column );
      }
      JsonNode m = uses ? cannotAdd( name, query, catalog ) : null;
      if ( m != null ) {
        String caption = Json.text( m, "caption", Json.text( m, "u", "That measure" ) );
        return new NotAddable( "op " + op + " adds up " + caption + ", which can't be added up (" + Json.text( m, "is", "it isn't a plain sum or count" )
          + "). Ask a query with " + caption + " and no rows or columns for its total, or say in plain words why the total can't be given.",
          "I can’t give " + ( "share".equals( op ) ? "shares" : "a total" ) + " of " + caption + " by adding up its values: " + Json.text( m, "is", "it isn't a plain sum or count" ).replace( "'", "’" )
            + ", so the result would be wrong. Ask for " + caption + " overall, and the cube can work it out.", caption, value );
      }
      if ( uses && !"sum".equals( op ) && result.path( "truncated" ).asBoolean( false ) ) {
        return new NotAddable( "op " + op + " needs every row, and that query returned more than it shows. Ask a query without rows for the total.",
          "I can’t give " + ( "share".equals( op ) ? "shares" : "a total" ) + " of " + name + " from that result: it has more rows than I can read, so the number would be too low. Ask for "
            + name + " overall, and the cube can work it out.", name, value );
      }
    }
    return null;
  }

  /** The measure that keeps a result column from being added up, or null when the column adds up. */
  private static JsonNode cannotAdd( String column, JsonNode query, JsonNode catalog ) {
    List<JsonNode> measures = new java.util.ArrayList<>();
    for ( JsonNode u : query.path( "measures" ) ) {
      JsonNode found = null;
      for ( JsonNode m : catalog.path( "measures" ) ) {
        if ( u.asText( "" ).equals( Json.text( m, "u", "" ) ) ) {
          found = m;
        }
      }
      measures.add( found == null ? Json.MAPPER.createObjectNode().put( "u", u.asText( "" ) ) : found );
    }
    if ( measures.isEmpty() ) {
      return Json.MAPPER.createObjectNode().put( "caption", column );
    }
    for ( JsonNode m : measures ) {
      if ( measures.size() == 1 || column.equalsIgnoreCase( Json.text( m, "caption", "" ).trim() ) ) {
        return m.path( "adds" ).asBoolean( false ) ? null : m;
      }
    }
    return measures.stream().filter( m -> !m.path( "adds" ).asBoolean( false ) ).findFirst().orElse( null );
  }

  /** The answer when the assistant can't do without a total that doesn't exist: the reason, and what to ask instead. */
  private static JsonNode refusal( NotAddable no ) {
    com.fasterxml.jackson.databind.node.ObjectNode step = Json.MAPPER.createObjectNode();
    step.put( "action", "answer" ).put( "text", no.plain ).putNull( "problem" );
    step.putArray( "queries" );
    step.putArray( "figures" );
    return step;
  }

  /**
   * The assistant's second try, after a total it may not give. More queries are fine, and so is an answer that has the
   * measure's total from the cube (a query without rows or columns). Any other answer says why the total is missing,
   * and one that still writes the refused number is replaced by the reason.
   */
  private static JsonNode explained( JsonNode step, NotAddable no, JsonNode steps ) {
    if ( !"answer".equals( Json.text( step, "action", "" ) ) ) {
      return step;
    }
    String text = Json.text( step, "text", "" );
    if ( mentions( text, no.value ) ) {
      return refusal( no );
    }
    for ( JsonNode f : step.path( "figures" ) ) {
      JsonNode q = query( steps, Json.text( f, "query", "" ) );
      if ( "value".equals( Json.text( f, "op", "value" ) ) && q.path( "measures" ).size() > 0 && q.path( "rows" ).size() == 0 && q.path( "columns" ).size() == 0 ) {
        return step;
      }
    }
    com.fasterxml.jackson.databind.node.ObjectNode out = step.deepCopy();
    return out.put( "text", text.trim() + "\n\n" + no.plain );
  }

  /** Whether a text writes a number: the same one, or it rounded to the decimals the text gives. */
  static boolean mentions( String text, String value ) {
    Double want = number( value );
    if ( want == null ) {
      return false;
    }
    java.util.regex.Matcher m = java.util.regex.Pattern.compile( "\\d[\\d,]*(?:\\.\\d+)?" ).matcher( text );
    while ( m.find() ) {
      String n = m.group().replace( ",", "" );
      Double got = number( n );
      if ( got != null && matches( n, got, Math.abs( want ) ) ) {
        return true;
      }
    }
    return false;
  }

  /**
   * Superlatives an answer must back (CWBA-157). Whole words, any case. English only for now: an answer in another
   * language isn't checked for these.
   */
  static final java.util.regex.Pattern SUPERLATIVES = java.util.regex.Pattern.compile(
    "\\b(highest|lowest|most|least|top|largest|smallest|biggest|peak)\\b", java.util.regex.Pattern.CASE_INSENSITIVE );

  /** The first superlative in an answer's text, or null. */
  static String superlative( String text ) {
    java.util.regex.Matcher m = SUPERLATIVES.matcher( text );
    return m.find() ? m.group( 1 ) : null;
  }

  /** Whether an answer backs a superlative: a max or min figure, or a top-N query among the steps it ran. */
  static boolean backsSuperlative( JsonNode figures, JsonNode steps ) {
    for ( JsonNode f : figures ) {
      String op = Json.text( f, "op", "" );
      if ( "max".equals( op ) || "min".equals( op ) ) {
        return true;
      }
    }
    for ( JsonNode s : steps ) {
      for ( JsonNode q : s.path( "queries" ) ) {
        JsonNode top = q.path( "query" ).path( "top" );
        if ( top.isObject() && top.path( "count" ).asInt( 0 ) > 0 ) {
          return true;
        }
      }
    }
    return false;
  }

  /** A max or min over a list of the answer's own figures, rather than over a result column. */
  private static boolean overFigures( JsonNode f ) {
    String op = Json.text( f, "op", "" );
    return ( "max".equals( op ) || "min".equals( op ) ) && f.path( "of" ).size() > 0;
  }

  /**
   * Why a max or min over figures isn't backed, or null: every value it lists must be the value of another figure in
   * the same answer (each of which is checked on its own), and the figure must be the true max or min of that list.
   */
  static String overList( JsonNode f, JsonNode figures ) {
    String op = Json.text( f, "op", "" );
    if ( f.path( "of" ).size() < 2 ) {
      return "op " + op + " over a list takes two or more values in of.";
    }
    List<Double> of = new java.util.ArrayList<>();
    for ( JsonNode v : f.path( "of" ) ) {
      Double n = number( v.asText( "" ) );
      boolean figure = false;
      for ( JsonNode other : figures ) {
        if ( other != f && !overFigures( other ) && n != null && matches( Json.text( other, "value", "" ), n, signed( other ) ) ) {
          figure = true;
          break;
        }
      }
      if ( !figure ) {
        return "its value " + clip( v.asText( "" ), 40 ) + " isn't another figure in this answer. List each candidate as a figure first.";
      }
      of.add( n );
    }
    double got = "max".equals( op ) ? of.stream().mapToDouble( Double::doubleValue ).max().getAsDouble() : of.stream().mapToDouble( Double::doubleValue ).min().getAsDouble();
    String value = Json.text( f, "value", "" );
    Double want = number( value );
    if ( want == null || !matches( value, want, got ) ) {
      return "the " + op + " of those values is " + Math.round( got * 1e6 ) / 1e6 + ", not " + clip( value, 40 ) + ".";
    }
    return null;
  }

  /** A figure's value as a signed number: a fall given as a positive amount with direction "down" counts as negative. */
  private static double signed( JsonNode f ) {
    Double v = number( Json.text( f, "value", "" ) );
    if ( v == null ) {
      return Double.NaN;
    }
    return "down".equals( Json.text( f, "direction", "none" ) ) ? -Math.abs( v ) : v;
  }

  /** Whether a figure is one of a result's numbers: the same number, or the number rounded to the figure's decimals. */
  static boolean returned( String figure, JsonNode result ) {
    return returned( figure, result, -1 );
  }

  /** The same in one column of the result ({@code -1}: any). */
  private static boolean returned( String figure, JsonNode result, int only ) {
    Double want = number( figure );
    if ( want == null ) {
      return false;
    }
    String plain = figure.trim().replace( ",", "" ).replace( " ", "" );
    int dot = plain.indexOf( '.' );
    int decimals = dot < 0 ? 0 : plain.length() - dot - 1;
    for ( JsonNode row : result.path( "rows" ) ) {
      for ( int j = 0; j < row.size(); j++ ) {
        if ( only >= 0 && j != only ) {
          continue;
        }
        JsonNode cell = row.get( j );
        Double v = cell.isNumber() ? Double.valueOf( cell.asDouble() ) : number( cell.asText( "" ) );
        if ( v == null ) {
          continue;
        }
        if ( Math.abs( v - want ) <= 1e-9 * Math.max( 1, Math.abs( v ) ) ) {
          return true;
        }
        double scale = Math.pow( 10, decimals );
        if ( Math.round( v * scale ) == Math.round( want * scale ) ) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * Why a figure isn't backed by its query's result, or null when it is. A "value" is one the result holds; a worked-out
   * figure names its op and its sources, each a value the result holds (or, for total, max and min, a column), and the
   * op over them must give the figure to its own decimals (at most six). Nothing is matched by search: a figure is only
   * as good as the arithmetic it states.
   */
  static String backed( JsonNode figure, JsonNode result ) {
    String value = Json.text( figure, "value", "" );
    Double want = number( value );
    if ( want == null ) {
      return "give the value as digits, exactly as the results show it.";
    }
    String op = Json.text( figure, "op", "value" );
    List<Double> of = new java.util.ArrayList<>();
    for ( JsonNode v : figure.path( "of" ) ) {
      if ( !returned( v.asText( "" ), result ) ) {
        String hint = ( "percent".equals( op ) || "ratio".equals( op ) ) ? shareHint( result ) : "";
        return "its source " + clip( v.asText( "" ), 40 ) + " isn't a value that query returned." + hint;
      }
      of.add( number( v.asText( "" ) ) );
    }
    Double got;
    switch ( op ) {
      case "value":
        return of.isEmpty() && returned( value, result ) ? null : "isn't a value that query returned. Give it exactly as the results show it, or say how it's worked out (op and of).";
      case "difference":
      case "ratio":
      case "percent":
      case "percent_change":
        if ( of.size() != 2 ) {
          return "op " + op + " takes two values in of.";
        }
        double a = of.get( 0 );
        double b = of.get( 1 );
        if ( !"difference".equals( op ) && b == 0 ) {
          return "op " + op + " divides by zero.";
        }
        got = "difference".equals( op ) ? a - b : "ratio".equals( op ) ? a / b : "percent".equals( op ) ? 100 * a / b : 100 * ( a - b ) / b;
        break;
      case "sum":
        if ( of.size() < 2 ) {
          return "op sum takes two or more values in of.";
        }
        got = of.stream().mapToDouble( Double::doubleValue ).sum();
        break;
      case "share": {
        List<Double> whole = column( result, Json.text( figure, "column", "" ) );
        if ( of.size() != 1 ) {
          return "op share takes one value in of, and the column it's a share of.";
        }
        if ( whole == null ) {
          return "op share names a column that query's results don't have.";
        }
        double part = of.get( 0 );
        if ( whole.stream().noneMatch( v -> Math.abs( v - part ) <= 1e-9 * Math.max( 1, Math.abs( v ) ) ) ) {
          return "op share's value isn't in the column it's a share of.";
        }
        double total = whole.stream().mapToDouble( Double::doubleValue ).sum();
        if ( total == 0 ) {
          return "op share divides by zero.";
        }
        got = 100 * of.get( 0 ) / total;
        break;
      }
      case "total":
      case "max":
      case "min":
        List<Double> col = column( result, Json.text( figure, "column", "" ) );
        if ( col == null ) {
          return "op " + op + " names a column that query's results don't have.";
        }
        if ( col.isEmpty() ) {
          return "that column has no numbers.";
        }
        java.util.DoubleSummaryStatistics st = col.stream().mapToDouble( Double::doubleValue ).summaryStatistics();
        got = "total".equals( op ) ? st.getSum() : "max".equals( op ) ? st.getMax() : st.getMin();
        break;
      default:
        return "unknown op " + clip( op, 20 ) + ".";
    }
    // a fall stated as a positive amount: only for signed ops, only when marked down, and only when it is a fall
    boolean down = "down".equals( Json.text( figure, "direction", "none" ) ) && ( "difference".equals( op ) || "percent_change".equals( op ) );
    if ( down ? !( got <= 0 && matches( value, Math.abs( want ), -got ) ) : !matches( value, want, got ) ) {
      if ( !down && ( "difference".equals( op ) || "percent_change".equals( op ) ) && got < 0 && matches( value, want, -got ) ) {
        return "op " + op + " is signed: those values give " + Math.round( got * 1e6 ) / 1e6 + ". Give the negative value, or the"
          + " positive one with direction \"down\".";
      }
      return "op " + op + " over " + ( of.isEmpty() ? "that column" : "those values" ) + " gives " + Math.round( got * 1e6 ) / 1e6 + ", not " + clip( value, 40 ) + ".";
    }
    return null;
  }

  /** Whether a stated figure is a computed number, to the figure's own decimals (at most six). */
  private static boolean matches( String stated, double want, double got ) {
    String plain = stated.trim().replace( ",", "" ).replace( " ", "" );
    int dot = plain.indexOf( '.' );
    int decimals = Math.min( 6, dot < 0 ? 0 : plain.length() - dot - 1 );
    return Double.isFinite( got ) && Math.abs( got - want ) <= 0.5 * Math.pow( 10, -decimals ) + 1e-9 * Math.abs( got );
  }

  /** For a percent or ratio whose whole isn't in the results: point at op share with the result's numeric columns. */
  private static String shareHint( JsonNode result ) {
    List<String> numeric = new java.util.ArrayList<>();
    JsonNode cols = result.path( "columns" );
    for ( int j = 0; j < cols.size(); j++ ) {
      List<Double> c = column( result, cols.get( j ).asText( "" ) );
      if ( c != null && !c.isEmpty() ) {
        numeric.add( clip( cols.get( j ).asText( "" ), 40 ) );
      }
    }
    return numeric.isEmpty() ? "" : " If it's a column's total, use op share with of [part] and column " + String.join( " or ", numeric.stream().map( c -> "\"" + c + "\"" ).toList() ) + ".";
  }

  /** A result column's numbers, by its name as the results show it (case aside); null when there's no such column. */
  private static List<Double> column( JsonNode result, String name ) {
    JsonNode cols = result.path( "columns" );
    for ( int j = 0; j < cols.size(); j++ ) {
      if ( cols.get( j ).asText( "" ).trim().equalsIgnoreCase( name.trim() ) ) {
        List<Double> out = new java.util.ArrayList<>();
        for ( JsonNode row : result.path( "rows" ) ) {
          if ( row.path( j ).isNumber() ) {
            out.add( row.path( j ).asDouble() );
          }
        }
        return out;
      }
    }
    return null;
  }

  static Double number( String s ) {
    if ( s == null ) {
      return null;
    }
    String t = s.trim().replace( ",", "" ).replace( " ", "" );
    if ( !t.matches( "-?\\d+(\\.\\d+)?" ) ) {
      return null;
    }
    try {
      return Double.valueOf( t );
    } catch ( NumberFormatException e ) {
      return null;
    }
  }

  private static Set<String> queryIds( JsonNode steps ) {
    Set<String> ids = new HashSet<>();
    for ( JsonNode s : steps ) {
      for ( JsonNode q : s.path( "queries" ) ) {
        ids.add( Json.text( q, "id", "" ) );
      }
    }
    return ids;
  }

  /** Each query's result by id, leaving out failed ones. */
  private static Map<String, JsonNode> results( JsonNode steps ) {
    Map<String, JsonNode> out = new LinkedHashMap<>();
    for ( JsonNode s : steps ) {
      for ( JsonNode r : s.path( "results" ) ) {
        if ( Json.text( r, "error", null ) == null ) {
          out.put( Json.text( r, "id", "" ), r );
        }
      }
    }
    return out;
  }

  /**
   * A step as the log shows it: its action, the fields its queries use and how many figures it gives. Never the
   * answer's text or its values, which are the viewer's data.
   */
  static String summary( JsonNode step ) {
    StringBuilder out = new StringBuilder( Json.text( step, "action", "?" ) );
    for ( JsonNode q : step.path( "queries" ) ) {
      Set<String> fields = new java.util.LinkedHashSet<>();
      for ( String key : List.of( "rows", "columns", "measures" ) ) {
        q.path( "query" ).path( key ).forEach( f -> fields.add( f.asText() ) );
      }
      q.path( "query" ).path( "filters" ).forEach( f -> fields.add( Json.text( f, "level", "" ) ) );
      fields.remove( "" );
      out.append( ", " ).append( WidgetAssistant.oneLine( Json.text( q, "id", "?" ) ) ).append( " on " ).append( WidgetAssistant.oneLine( String.join( " ", fields ) ) );
    }
    out.append( ", " ).append( step.path( "figures" ).size() ).append( " figures" );
    int left = step.path( "leftOut" ).asInt( 0 );
    return left == 0 ? out.toString() : out.append( ", left out " ).append( left ).append( left == 1 ? " sentence" : " sentences" ).append( " with numbers nothing backs" ).toString();
  }

  /**
   * Whether a request's steps stay within the limits: steps, queries per step, result rows and columns, cell length.
   * Null when they do; otherwise why not.
   */
  static String tooBig( JsonNode steps ) {
    if ( !steps.isArray() && !steps.isMissingNode() ) {
      return "steps must be a list";
    }
    if ( steps.size() > MAX_STEPS ) {
      return "too many steps";
    }
    for ( JsonNode s : steps ) {
      if ( s.path( "queries" ).size() > MAX_QUERIES || s.path( "results" ).size() > MAX_QUERIES ) {
        return "too many queries in a step";
      }
      for ( JsonNode r : s.path( "results" ) ) {
        if ( r.path( "rows" ).size() > MAX_ROWS || r.path( "columns" ).size() > MAX_COLUMNS ) {
          return "a result is too large";
        }
        for ( JsonNode row : r.path( "rows" ) ) {
          if ( row.size() > MAX_COLUMNS ) {
            return "a result is too large";
          }
          for ( JsonNode c : row ) {
            if ( c.asText( "" ).length() > MAX_CELL ) {
              return "a result cell is too long";
            }
          }
        }
      }
    }
    return null;
  }

  private static List<String> texts( JsonNode arr, int max ) {
    List<String> out = new java.util.ArrayList<>();
    for ( JsonNode c : arr ) {
      if ( out.size() == max ) {
        break;
      }
      out.add( clip( c.isNumber() ? c.asText() : c.asText( "" ), MAX_CELL ).replace( '|', '/' ).replace( '\n', ' ' ) );
    }
    return out;
  }

  private static String clip( String s, int max ) {
    String t = s == null ? "" : s.replaceAll( "\\s+", " " ).trim();
    return t.length() <= max ? t : t.substring( 0, max );
  }
}
