package org.pentaho.studio.dashboards;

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
 * An answer names its figures, and every figure must be a value one of the queries returned.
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
    "  returned it (digits only, no thousands separators, no units), and the id of the query it came from. A number you",
    "  work out from one query's values (a difference, a sum of two, a total of a column, a ratio, a share or a percent",
    "  change) may be a figure too: give it precisely and name that query. Also list the values it comes from as figures.",
    "  Every figure is checked against the results. Leave queries empty.",
    "",
    "Rules:",
    "- The viewer's filters are already applied to every query you run. Don't repeat them as filters; mention them",
    "  when they matter (\"for EMEA in 2004\").",
    "- Only state numbers that the query results show. If the data can't answer the question, say so in text with",
    "  action \"answer\", and put what's missing in problem.",
    "- Prefer one query that shows the comparison (for example months on the rows) to several narrow ones.",
    "- Highest, lowest and top questions: read every row of the result and compare the numbers before naming one, or",
    "  ask a query with top so the result comes ranked.",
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
    for ( int attempt = 0; attempt < 2; attempt++ ) {
      String text = model.complete( INSTRUCTIONS, message( question, catalog, context, steps, last, error ), schema( catalog ) );
      try {
        JsonNode step;
        try {
          step = Json.parse( text );
        } catch ( RuntimeException e ) {
          throw new WidgetAssistant.Unusable( "The step couldn't be read as JSON." );
        }
        check( step, names, steps, last );
        return step;
      } catch ( WidgetAssistant.Unusable e ) {
        if ( attempt == 1 ) {
          throw e;
        }
        error = e.getMessage();
      }
    }
    throw new WidgetAssistant.Unusable( "The assistant couldn't answer." );
  }

  /** A step is usable when its queries name only the cube's own fields, and its answer's figures are query results. */
  static void check( JsonNode step, WidgetAssistant.Names names, JsonNode steps, boolean last ) throws WidgetAssistant.Unusable {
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
      if ( !returned( value, r ) && !derived( value, r ) ) {
        throw new WidgetAssistant.Unusable( "Figure \"" + clip( Json.text( f, "label", "" ), 60 ) + "\" (" + clip( value, 40 ) + ") isn't a value query " + q
          + " returned, nor a difference, sum, ratio, share or percent change of two of its values, nor a column's total."
          + " Give values exactly as the results show them, and work out the others from them precisely." );
      }
    }
  }

  /** Whether a figure is one of a result's numbers: the same number, or the number rounded to the figure's decimals. */
  static boolean returned( String figure, JsonNode result ) {
    Double want = number( figure );
    if ( want == null ) {
      return false;
    }
    String plain = figure.trim().replace( ",", "" ).replace( " ", "" );
    int dot = plain.indexOf( '.' );
    int decimals = dot < 0 ? 0 : plain.length() - dot - 1;
    for ( JsonNode row : result.path( "rows" ) ) {
      for ( JsonNode cell : row ) {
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
   * Whether a figure is worked out from one result's numbers: the difference, sum, ratio or percent change of two of
   * them (a share is a ratio), or the total of a column. Checked to the figure's own decimals (at most six), so a
   * number the answer computes is held to the data as strictly as one it copies.
   */
  static boolean derived( String figure, JsonNode result ) {
    Double want = number( figure );
    if ( want == null ) {
      return false;
    }
    String plain = figure.trim().replace( ",", "" ).replace( " ", "" );
    int dot = plain.indexOf( '.' );
    int decimals = Math.min( 6, dot < 0 ? 0 : plain.length() - dot - 1 );
    double tolerance = 0.5 * Math.pow( 10, -decimals );
    List<Double> values = new java.util.ArrayList<>();
    Map<Integer, Double> totals = new LinkedHashMap<>();
    for ( JsonNode row : result.path( "rows" ) ) {
      for ( int j = 0; j < row.size(); j++ ) {
        JsonNode cell = row.get( j );
        if ( cell.isNumber() ) {
          values.add( cell.asDouble() );
          totals.merge( j, cell.asDouble(), Double::sum );
        }
      }
    }
    java.util.function.DoublePredicate near = x -> Double.isFinite( x ) && Math.abs( x - want ) <= tolerance + 1e-9 * Math.abs( x );
    for ( double t : totals.values() ) {
      if ( near.test( t ) ) {
        return true;
      }
    }
    for ( double a : values ) {
      for ( double b : values ) {
        if ( near.test( a - b ) || near.test( a + b ) ) {
          return true;
        }
        if ( b != 0 && ( near.test( a / b ) || near.test( 100 * a / b ) || near.test( ( a - b ) / b ) || near.test( 100 * ( a - b ) / b ) ) ) {
          return true;
        }
      }
    }
    return false;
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
    return out.append( ", " ).append( step.path( "figures" ).size() ).append( " figures" ).toString();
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
