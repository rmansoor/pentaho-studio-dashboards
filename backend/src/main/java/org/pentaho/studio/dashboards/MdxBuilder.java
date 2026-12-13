package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The query of an analysis built on the server (CWBA-350): a Java copy of {@code buildMdx} (studio-common
 * {@code web/src/lib/mdx.ts}) and {@code analysisExec} ({@code analyzer/exec.ts}), so that a PDF or a schedule runs the
 * query the server derived from the checked spec instead of the snapshot a browser saved. Both sides are checked
 * against one golden file ({@code inline-cube-golden.json}; {@code inlineCubeGolden.test.ts} runs the browser's code
 * on it, {@code InlineCubeGoldenTest} this one).
 *
 * <p>It trusts nothing it doesn't check: call {@link InlineCharts#check} first. Names, enumerations and numbers are
 * validated there; here, the pieces that are quoted into the query are escaped as the browser does, member names that
 * are written as they are must be unique names in their hierarchy, and a number is only written as a short literal.</p>
 */
final class MdxBuilder {
  private MdxBuilder() {
  }

  static final Pattern UNIQUE_NAME = Pattern.compile( "^\\[(?:[^\\]]|\\]\\])*\\](?:\\.\\[(?:[^\\]]|\\]\\])*\\])+$" );
  private static final Pattern PARAM_NAME = Pattern.compile( "[\\w-]+" );
  private static final String SPACE = "[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]*";
  /** {@code Param("price_change", 0)}: a what-if value in a formula (SCENARIO_REF in mdx.ts). */
  static final Pattern SCENARIO_REF = Pattern.compile( "Param\\(" + SPACE + "\"([\\w-]+)\"" + SPACE + "," + SPACE + "(-?\\d+(?:\\.\\d+)?)" + SPACE + "\\)" );

  /** A parameter binding to a level of the analysis (LevelBinding in exec.ts). */
  static final class Binding {
    final String param;
    final String label;
    final String level;
    final String hierarchy;
    final String caption;
    final ArrayNode values;

    Binding( String param, String label, String level, String hierarchy, String caption, ArrayNode values ) {
      this.param = param;
      this.label = label;
      this.level = level;
      this.hierarchy = hierarchy;
      this.caption = caption;
      this.values = values;
    }
  }

  // ------------------------------------------------------------------ small pieces

  /** A number as JavaScript's String(n) writes it; only numbers a short literal can hold. */
  static String num( double n ) throws InlineTables.Invalid {
    if ( !Double.isFinite( n ) || Math.abs( n ) > InlineCharts.MAX_NUMBER || n != 0 && Math.abs( n ) < 1e-6 ) {
      throw new InlineTables.Invalid( "A number in the chart is out of range." );
    }
    if ( n == Math.rint( n ) ) {
      return String.valueOf( (long) n );
    }
    return new BigDecimal( Double.toString( n ) ).stripTrailingZeros().toPlainString();
  }

  static String mdxNumber( double n ) throws InlineTables.Invalid {
    return n < 0 ? "(" + num( n ) + ")" : num( n );
  }

  static String mdxString( String s ) {
    return '"' + s.replace( "\"", "\"\"" ) + '"';
  }

  static String bracket( String s ) {
    return '[' + s.replace( "]", "]]" ) + ']';
  }

  static String measureName( JsonNode m ) {
    String base = Json.text( m, "base", "" );
    return "base".equals( Json.text( m, "kind", "" ) ) && !base.isEmpty() ? base : "[Measures]." + bracket( "__" + Json.text( m, "id", "" ) );
  }

  private static String base( JsonNode m ) {
    String b = Json.text( m, "base", "" );
    return b.isEmpty() ? "[Measures].DefaultMember" : b;
  }

  private static String text( JsonNode v, String key ) {
    return Json.text( v, key, "" );
  }

  private static String list( List<String> parts, String sep ) {
    return String.join( sep, parts );
  }

  // ------------------------------------------------------------------ sets

  private static String memberSet( JsonNode members, String hierarchy ) throws InlineTables.Invalid {
    List<String> out = new ArrayList<>();
    for ( JsonNode m : members ) {
      String u = text( m, "u" );
      if ( !UNIQUE_NAME.matcher( u ).matches() || !u.startsWith( hierarchy + "." ) ) {
        throw new InlineTables.Invalid( "A filter member isn't a member name of " + hierarchy + "." );
      }
      out.add( u );
    }
    return "{" + list( out, ", " ) + "}";
  }

  /** Set for parameter values on a level (paramSet in mdx.ts; StudioParams.memberSet on the server). */
  static String paramSet( String level, String hierarchy, JsonNode values ) {
    if ( values.size() == 0 ) {
      return "{" + level + ".Members}";
    }
    boolean members = true;
    for ( JsonNode v : values ) {
      String u = text( v, "u" );
      if ( !UNIQUE_NAME.matcher( u ).matches() || !u.startsWith( hierarchy + "." ) ) {
        members = false;
        break;
      }
    }
    List<String> parts = new ArrayList<>();
    for ( JsonNode v : values ) {
      parts.add( members ? text( v, "u" ) : hierarchy + ".CurrentMember.Caption = " + mdxString( text( v, "c" ) ) );
    }
    return members ? "{" + list( parts, ", " ) + "}" : "Filter(" + level + ".Members, " + list( parts, " OR " ) + ")";
  }

  private static String filterMemberSet( JsonNode f ) throws InlineTables.Invalid {
    String param = Json.text( f, "param", "" );
    if ( param.isEmpty() ) {
      return memberSet( f.path( "members" ), text( f, "hierarchy" ) );
    }
    if ( !PARAM_NAME.matcher( param ).matches() ) {
      throw new InlineTables.Invalid( "Invalid parameter name " + param );
    }
    return "/*@p:" + param + "*/" + paramSet( text( f, "level" ), text( f, "hierarchy" ), f.path( "members" ) ) + "/*@/p*/";
  }

  private static String filteredLevelSet( JsonNode f, LocalDate today ) throws InlineTables.Invalid {
    String all = text( f, "level" ) + ".Members";
    String cur = text( f, "hierarchy" ) + ".CurrentMember";
    boolean include = "include".equals( text( f, "mode" ) );
    switch ( text( f, "kind" ) ) {
      case "members":
        return include ? filterMemberSet( f ) : "Except(" + all + ", " + filterMemberSet( f ) + ")";
      case "captions": {
        String cond = captionCondition( f, cur );
        return include ? "Filter(" + all + ", " + cond + ")" : "Filter(" + all + ", NOT (" + cond + "))";
      }
      case "contains":
        return "Filter(" + all + ", InStr(" + cur + ".Caption, " + mdxString( text( f, "text" ) ) + ") " + ( f.path( "negate" ).asBoolean( false ) ? "=" : ">" ) + " 0)";
      case "topN":
        return ( "top".equals( text( f, "mode" ) ) ? "TopCount" : "BottomCount" ) + "(" + all + ", " + count( f ) + ", " + text( f, "measure" ) + ")";
      case "measure":
        return "Filter(" + all + ", " + measureCondition( text( f, "measure" ), text( f, "op" ), f.path( "values" ) ) + ")";
      case "lastN":
        return lastNSet( all, f );
      default:
        return relativeDateSet( f, today );
    }
  }

  private static String captionCondition( JsonNode f, String subject ) {
    List<String> parts = new ArrayList<>();
    f.path( "captions" ).forEach( c -> parts.add( subject + ".Caption = " + mdxString( c.asText() ) ) );
    return parts.isEmpty() ? "false" : list( parts, " OR " );
  }

  /** Math.max(1, Math.floor(count)) */
  private static String count( JsonNode f ) throws InlineTables.Invalid {
    return num( Math.max( 1, Math.floor( f.path( "count" ).asDouble() ) ) );
  }

  /** Set of the last N periods ending at the period containing {@code asOf} (default {@code today}). */
  static String relativeDateSet( JsonNode f, LocalDate today ) throws InlineTables.Invalid {
    String asOf = Json.text( f, "asOf", "" );
    LocalDate ref = asOf.isEmpty() ? today : LocalDate.parse( asOf );
    if ( ref == null ) {
      throw new InlineTables.Invalid( "A date filter needs a date to count from." );
    }
    String cur = text( f, "hierarchy" ) + "." + Periods.format( text( f, "dateFormat" ), ref );
    String n = count( f );
    String before = num( Math.max( 1, Math.floor( f.path( "count" ).asDouble() ) ) - 1 );
    return f.path( "includeCurrent" ).asBoolean( false ) ? "{" + cur + ".Lag(" + before + ") : " + cur + "}" : "{" + cur + ".Lag(" + n + ") : " + cur + ".Lag(1)}";
  }

  private static String lastNSet( String set, JsonNode f ) throws InlineTables.Invalid {
    return ( "last".equals( text( f, "from" ) ) ? "Tail" : "Head" ) + "(Filter(" + set + ", NOT IsEmpty(" + text( f, "measure" ) + ")), " + count( f ) + ")";
  }

  private static final Map<String, String> OPS = Map.of( "GT", ">", "GTE", ">=", "LT", "<", "LTE", "<=", "EQ", "=", "NEQ", "<>" );

  private static String measureCondition( String measure, String op, JsonNode values ) throws InlineTables.Invalid {
    if ( "BETWEEN".equals( op ) ) {
      return measure + " >= " + num( values.path( 0 ).asDouble() ) + " AND " + measure + " <= " + num( values.path( 1 ).asDouble() );
    }
    return measure + " " + OPS.getOrDefault( op, ">" ) + " " + num( values.path( 0 ).asDouble() );
  }

  // ------------------------------------------------------------------ axes

  /** The levels on one axis that share a hierarchy (AxisHierarchy in mdx.ts). */
  private static final class Group {
    final String hierarchy;
    final List<JsonNode> levels = new ArrayList<>();
    JsonNode deepest;

    Group( String hierarchy, JsonNode first ) {
      this.hierarchy = hierarchy;
      this.deepest = first;
    }
  }

  private static List<Group> groupByHierarchy( JsonNode fields, ToIntFunction<String> depthOf ) {
    List<Group> out = new ArrayList<>();
    for ( JsonNode f : fields ) {
      Group g = null;
      for ( Group x : out ) {
        if ( x.hierarchy.equals( text( f, "hierarchy" ) ) ) {
          g = x;
          break;
        }
      }
      if ( g == null ) {
        g = new Group( text( f, "hierarchy" ), f );
        out.add( g );
      }
      g.levels.add( f );
      if ( depthOf.applyAsInt( text( f, "level" ) ) > depthOf.applyAsInt( text( g.deepest, "level" ) ) ) {
        g.deepest = f;
      }
    }
    return out;
  }

  private static String hierarchySet( Group g, JsonNode filters, ToIntFunction<String> depthOf, LocalDate today ) throws InlineTables.Invalid {
    String d = text( g.deepest, "level" );
    String set = d + ".Members";
    for ( JsonNode f : filters ) {
      if ( !g.hierarchy.equals( text( f, "hierarchy" ) ) ) {
        continue;
      }
      boolean sameLevel = text( f, "level" ).equals( d );
      String anc = sameLevel ? g.hierarchy + ".CurrentMember" : "Ancestor(" + g.hierarchy + ".CurrentMember, " + text( f, "level" ) + ")";
      boolean include = "include".equals( text( f, "mode" ) );
      if ( depthOf.applyAsInt( text( f, "level" ) ) > depthOf.applyAsInt( d ) ) {
        // a filter on a level below what is shown keeps axis members that have a matching descendant
        set = "Filter(" + set + ", Count(Intersect(Descendants(" + g.hierarchy + ".CurrentMember, " + text( f, "level" ) + "), " + filteredLevelSet( f, today ) + ")) > 0)";
        continue;
      }
      switch ( text( f, "kind" ) ) {
        case "members":
          set = include ? "Intersect(" + set + ", Descendants(" + filterMemberSet( f ) + ", " + d + "))" : "Except(" + set + ", Descendants(" + filterMemberSet( f ) + ", " + d + "))";
          break;
        case "captions": {
          String cond = captionCondition( f, anc );
          set = include ? "Filter(" + set + ", " + cond + ")" : "Filter(" + set + ", NOT (" + cond + "))";
          break;
        }
        case "contains":
          set = "Filter(" + set + ", InStr(" + anc + ".Caption, " + mdxString( text( f, "text" ) ) + ") " + ( f.path( "negate" ).asBoolean( false ) ? "=" : ">" ) + " 0)";
          break;
        case "measure":
          set = sameLevel ? "Filter(" + set + ", " + measureCondition( text( f, "measure" ), text( f, "op" ), f.path( "values" ) ) + ")"
            : "Filter(" + set + ", " + measureCondition( "(" + anc + ", " + text( f, "measure" ) + ")", text( f, "op" ), f.path( "values" ) ) + ")";
          break;
        case "relativeDate":
          set = "Intersect(" + set + ", Descendants(" + relativeDateSet( f, today ) + ", " + d + "))";
          break;
        case "lastN":
          set = sameLevel ? lastNSet( set, f ) : "Intersect(" + set + ", Descendants(" + filteredLevelSet( f, today ) + ", " + d + "))";
          break;
        case "topN":
          set = sameLevel ? ( "top".equals( text( f, "mode" ) ) ? "TopCount" : "BottomCount" ) + "(" + set + ", " + count( f ) + ", " + text( f, "measure" ) + ")"
            : "Intersect(" + set + ", Descendants(" + filteredLevelSet( f, today ) + ", " + d + "))";
          break;
        default:
          break;
      }
    }
    JsonNode sortField = null;
    for ( JsonNode l : g.levels ) {
      if ( !l.path( "sort" ).isMissingNode() && !l.path( "sort" ).isNull() && !l.path( "sort" ).asText().isEmpty() ) {
        sortField = l;
        break;
      }
    }
    return sortField != null ? "Order(" + set + ", " + g.hierarchy + ".CurrentMember.Caption, " + text( sortField, "sort" ) + ")" : "Hierarchize(" + set + ")";
  }

  private static String crossJoin( List<String> sets ) {
    String acc = "";
    for ( String s : sets ) {
      acc = acc.isEmpty() ? s : "CrossJoin(" + acc + ", " + s + ")";
    }
    return acc;
  }

  private static String currentTuple( List<Group> groups ) {
    List<String> parts = new ArrayList<>();
    groups.forEach( g -> parts.add( g.hierarchy + ".CurrentMember" ) );
    return parts.size() == 1 ? parts.get( 0 ) : "(" + list( parts, ", " ) + ")";
  }

  // ------------------------------------------------------------------ measures

  private static String formatString( JsonNode m ) {
    JsonNode f = m.path( "format" );
    String kind = text( m, "kind" );
    boolean hasFormat = f.isObject();
    if ( "pctOf".equals( kind ) || "pctRunningSum".equals( kind ) || "trend".equals( kind ) && "pctChange".equals( text( m.path( "trend" ), "type" ) ) ) {
      int decimals = hasFormat && f.path( "decimals" ).isNumber() ? f.path( "decimals" ).asInt() : 2;
      return "0." + "0".repeat( Math.max( 0, decimals ) ) + "%";
    }
    if ( "rank".equals( kind ) ) {
      return "#,##0";
    }
    if ( !hasFormat || "default".equals( text( f, "category" ) ) ) {
      return null;
    }
    int decimals = f.path( "decimals" ).isNumber() ? f.path( "decimals" ).asInt() : 0;
    String dec = decimals > 0 ? "." + "0".repeat( decimals ) : "";
    switch ( text( f, "category" ) ) {
      case "percent":
        return "0" + dec + "%";
      case "currency":
        return ( f.path( "currencySymbol" ).isTextual() ? f.path( "currencySymbol" ).asText() : "$" ) + "#,##0" + dec;
      default:
        return "#,##0" + dec;
    }
  }

  /** The formula with each Param(...) replaced by {@code value(name, fallback)}. */
  interface ScenarioValue {
    String of( String name, double fallback ) throws InlineTables.Invalid;
  }

  static String withScenarioRefs( String expression, ScenarioValue value ) throws InlineTables.Invalid {
    Matcher m = SCENARIO_REF.matcher( expression );
    StringBuilder sb = new StringBuilder();
    int at = 0;
    while ( m.find() ) {
      sb.append( expression, at, m.start() ).append( value.of( m.group( 1 ), Double.parseDouble( m.group( 2 ) ) ) );
      at = m.end();
    }
    return sb.append( expression.substring( at ) ).toString();
  }

  /** The what-if parameters a formula refers to, each with its fallback, in order of first use. */
  static Map<String, Double> scenarioRefs( String expression ) {
    Map<String, Double> out = new LinkedHashMap<>();
    Matcher m = SCENARIO_REF.matcher( expression == null ? "" : expression );
    while ( m.find() ) {
      out.putIfAbsent( m.group( 1 ), Double.parseDouble( m.group( 2 ) ) );
    }
    return out;
  }

  private static String derivedExpression( JsonNode m, List<Group> rowGroups ) throws InlineTables.Invalid {
    String base = base( m );
    String tuple = rowGroups.isEmpty() ? "()" : currentTuple( rowGroups );
    boolean hasRows = !rowGroups.isEmpty();
    switch ( text( m, "kind" ) ) {
      case "calc":
        if ( text( m, "expression" ).isBlank() ) {
          throw new InlineTables.Invalid( "Calculated measure \"" + text( m, "caption" ) + "\" has no formula" );
        }
        // what-if values not filled in by a dashboard take their fallback
        return withScenarioRefs( text( m, "expression" ), ( name, fallback ) -> mdxNumber( fallback ) );
      case "pctOf":
        return hasRows ? "IIf(Sum([__rows], " + base + ") = 0, NULL, " + base + " / Sum([__rows], " + base + "))" : "IIf(" + base + " = 0, NULL, 1)";
      case "rank":
        return hasRows ? "IIf(IsEmpty(" + base + "), NULL, Rank(" + tuple + ", [__ranked_" + text( m, "id" ) + "]))" : "1";
      case "runningSum":
        return hasRows ? "Sum(Head([__rows], Rank(" + tuple + ", [__rows])), " + base + ")" : base;
      case "pctRunningSum":
        return hasRows ? "IIf(Sum([__rows], " + base + ") = 0, NULL, Sum(Head([__rows], Rank(" + tuple + ", [__rows])), " + base + ") / Sum([__rows], " + base + "))" : "1";
      case "trend": {
        JsonNode t = m.path( "trend" );
        if ( !t.isObject() ) {
          throw new InlineTables.Invalid( "Trend measure \"" + text( m, "caption" ) + "\" is not configured" );
        }
        String h = text( t, "hierarchy" );
        double periods = t.path( "periods" ).asDouble( 0 );
        String n = num( Math.max( 1, Math.floor( periods == 0 ? 1 : periods ) ) );
        String prev = "(" + base + ", " + h + ".CurrentMember.Lag(" + n + "))";
        switch ( text( t, "type" ) ) {
          case "prev":
            return prev;
          case "delta":
            return "IIf(IsEmpty(" + prev + "), NULL, " + base + " - " + prev + ")";
          case "pctChange":
            return "IIf(IsEmpty(" + prev + ") OR " + prev + " = 0, NULL, (" + base + " - " + prev + ") / " + prev + ")";
          case "avg":
            return "Avg(LastPeriods(" + n + ", " + h + ".CurrentMember.PrevMember), " + base + ")";
          case "sum":
            return "Sum(LastPeriods(" + n + ", " + h + ".CurrentMember.PrevMember), " + base + ")";
          default:
            return base;
        }
      }
      default:
        return base;
    }
  }

  // ------------------------------------------------------------------ the statement

  /** One MDX statement for the spec; {@code depthOf} gives a level's depth in its hierarchy, {@code today} counts relative dates. */
  static String build( JsonNode spec, String cubeName, ToIntFunction<String> depthOf, LocalDate today ) throws InlineTables.Invalid {
    JsonNode measures = spec.path( "measures" );
    if ( measures.size() == 0 ) {
      throw new InlineTables.Invalid( "Add at least one measure" );
    }
    JsonNode filters = spec.path( "filters" );
    boolean showEmpty = spec.path( "options" ).path( "showEmpty" ).asBoolean( false );
    List<Group> rowGroups = groupByHierarchy( spec.path( "rows" ), depthOf );
    List<Group> colGroups = groupByHierarchy( spec.path( "columns" ), depthOf );
    Set<String> axisHier = new LinkedHashSet<>();
    rowGroups.forEach( g -> axisHier.add( g.hierarchy ) );
    colGroups.forEach( g -> axisHier.add( g.hierarchy ) );
    List<String> withs = new ArrayList<>();

    List<String> rowSets = new ArrayList<>();
    for ( Group g : rowGroups ) {
      rowSets.add( hierarchySet( g, filters, depthOf, today ) );
    }
    List<String> colSets = new ArrayList<>();
    for ( Group g : colGroups ) {
      colSets.add( hierarchySet( g, filters, depthOf, today ) );
    }
    String rowSet = crossJoin( rowSets );
    String colSet = crossJoin( colSets );

    boolean needsRowsSet = false;
    List<String> baseNames = new ArrayList<>();
    for ( JsonNode m : measures ) {
      String kind = text( m, "kind" );
      needsRowsSet |= "pctOf".equals( kind ) || "rank".equals( kind ) || "runningSum".equals( kind ) || "pctRunningSum".equals( kind );
      if ( "base".equals( kind ) ) {
        baseNames.add( measureName( m ) );
      }
    }
    if ( !rowSet.isEmpty() && needsRowsSet ) {
      withs.add( "SET [__rows] AS " + ( showEmpty ? rowSet : "NonEmpty(" + rowSet + ", {" + ( baseNames.isEmpty() ? "[Measures].DefaultMember" : list( baseNames, ", " ) ) + "})" ) );
    }
    for ( JsonNode m : measures ) {
      if ( "base".equals( text( m, "kind" ) ) ) {
        continue;
      }
      if ( "rank".equals( text( m, "kind" ) ) && !rowSet.isEmpty() ) {
        withs.add( "SET [__ranked_" + text( m, "id" ) + "] AS Order([__rows], " + base( m ) + ", BDESC)" );
      }
      String fmt = formatString( m );
      withs.add( "MEMBER " + measureName( m ) + " AS " + derivedExpression( m, rowGroups ) + ( fmt != null ? ", FORMAT_STRING = " + mdxString( fmt ) : "" ) );
    }

    List<String> names = new ArrayList<>();
    measures.forEach( m -> names.add( measureName( m ) ) );
    String measureSet = "{" + list( names, ", " ) + "}";
    String columns = colSet.isEmpty() ? measureSet : "CrossJoin(" + colSet + ", " + measureSet + ")";
    String rows = rowSet;

    // measure sort orders the row axis (hierarchical unless a single flat hierarchy)
    JsonNode sortMeasure = null;
    for ( JsonNode m : measures ) {
      if ( !m.path( "sort" ).isMissingNode() && !m.path( "sort" ).isNull() && !m.path( "sort" ).asText().isEmpty() ) {
        sortMeasure = m;
        break;
      }
    }
    if ( sortMeasure != null && !rows.isEmpty() ) {
      boolean flat = rowGroups.size() == 1 && rowGroups.get( 0 ).levels.size() == 1;
      boolean desc = "DESC".equals( text( sortMeasure, "sort" ) );
      String dir = desc ? ( flat ? "BDESC" : "DESC" ) : flat ? "BASC" : "ASC";
      rows = "Order(" + rows + ", " + measureName( sortMeasure ) + ", " + dir + ")";
    }

    String ne = showEmpty ? "" : "NON EMPTY ";
    StringBuilder mdx = new StringBuilder();
    if ( !withs.isEmpty() ) {
      mdx.append( "WITH\n  " ).append( list( withs, "\n  " ) ).append( '\n' );
    }
    mdx.append( "SELECT\n  " ).append( ne ).append( columns ).append( " ON COLUMNS" );
    if ( !rows.isEmpty() ) {
      mdx.append( ",\n  " ).append( ne ).append( rows ).append( " ON ROWS" );
    }
    mdx.append( "\nFROM " ).append( bracket( cubeName ) );

    // compound slicer for filters on hierarchies that aren't on an axis
    Set<String> slicerHier = new LinkedHashSet<>();
    for ( JsonNode f : filters ) {
      if ( !axisHier.contains( text( f, "hierarchy" ) ) ) {
        slicerHier.add( text( f, "hierarchy" ) );
      }
    }
    List<String> slicerSets = new ArrayList<>();
    for ( String h : slicerHier ) {
      String acc = "";
      for ( JsonNode f : filters ) {
        if ( h.equals( text( f, "hierarchy" ) ) ) {
          String s = filteredLevelSet( f, today );
          acc = acc.isEmpty() ? s : "Intersect(" + acc + ", " + s + ")";
        }
      }
      slicerSets.add( acc );
    }
    if ( !slicerSets.isEmpty() ) {
      List<String> braced = new ArrayList<>();
      slicerSets.forEach( s -> braced.add( "{" + s + "}" ) );
      mdx.append( "\nWHERE " ).append( slicerSets.size() == 1 ? "{" + slicerSets.get( 0 ) + "}" : crossJoin( braced ) );
    }
    return mdx.toString();
  }

  // ------------------------------------------------------------------ the snapshot

  /** One-line text for a filter (describeFilter in describe.ts). */
  static String describeFilter( JsonNode f, java.util.function.Function<String, String> measureCaption ) throws InlineTables.Invalid {
    String caption = text( f, "caption" );
    boolean include = "include".equals( text( f, "mode" ) );
    switch ( text( f, "kind" ) ) {
      case "members": {
        List<String> caps = new ArrayList<>();
        f.path( "members" ).forEach( m -> caps.add( text( m, "c" ) ) );
        return caption + " " + ( include ? "is" : "is not" ) + " " + list( caps.subList( 0, Math.min( 3, caps.size() ) ), ", " ) + ( caps.size() > 3 ? " +" + ( caps.size() - 3 ) : "" );
      }
      case "captions": {
        List<String> caps = new ArrayList<>();
        f.path( "captions" ).forEach( c -> caps.add( c.asText() ) );
        return caption + " " + ( include ? "is" : "is not" ) + " " + list( caps.subList( 0, Math.min( 3, caps.size() ) ), ", " ) + ( caps.size() > 3 ? " +" + ( caps.size() - 3 ) : "" );
      }
      case "contains":
        return caption + " " + ( f.path( "negate" ).asBoolean( false ) ? "excludes" : "contains" ) + " \u201c" + text( f, "text" ) + "\u201d";
      case "topN":
        return ( "top".equals( text( f, "mode" ) ) ? "Top" : "Bottom" ) + " " + num( f.path( "count" ).asDouble() ) + " " + caption + " by " + measureCaption.apply( text( f, "measure" ) );
      case "lastN":
        return ( "last".equals( text( f, "from" ) ) ? "Last" : "First" ) + " " + num( f.path( "count" ).asDouble() ) + " " + caption;
      case "relativeDate": {
        String asOf = text( f, "asOf" );
        return caption + ": last " + num( f.path( "count" ).asDouble() ) + ( f.path( "includeCurrent" ).asBoolean( false ) ? "" : " before current" ) + ( asOf.isEmpty() ? "" : " as of " + asOf );
      }
      default: {
        Map<String, String> sym = Map.of( "GT", ">", "GTE", "\u2265", "LT", "<", "LTE", "\u2264", "EQ", "=", "NEQ", "\u2260" );
        String m = measureCaption.apply( text( f, "measure" ) );
        JsonNode v = f.path( "values" );
        return "BETWEEN".equals( text( f, "op" ) ) ? caption + " where " + m + " between " + num( v.path( 0 ).asDouble() ) + " and " + num( v.path( 1 ).asDouble() )
          : caption + " where " + m + " " + sym.get( text( f, "op" ) ) + " " + num( v.path( 0 ).asDouble() );
      }
    }
  }

  /**
   * The execution snapshot of an analysis (analysisExec in exec.ts): every member-list filter becomes an overridable
   * parameter whose member set is wrapped in a marker the server fills with per-schedule values, and the dashboard's
   * bindings become parameters of their own.
   */
  static ObjectNode analysisExec( JsonNode spec, InlineCharts.Cube meta, String cubeName, List<Binding> bindings, LocalDate today ) throws InlineTables.Invalid {
    ToIntFunction<String> depthOf = level -> {
      InlineCharts.Level l = meta.levels.get( level );
      return l == null ? 0 : l.depth;
    };
    Set<String> bound = new LinkedHashSet<>();
    bindings.forEach( b -> bound.add( b.level ) );
    List<ObjectNode> own = new ArrayList<>();
    for ( JsonNode f : spec.path( "filters" ) ) {
      String kind = text( f, "kind" );
      if ( bound.contains( text( f, "level" ) ) && ( "members".equals( kind ) || "captions".equals( kind ) ) ) {
        continue;
      }
      ObjectNode copy = ( (ObjectNode) f ).deepCopy();
      if ( "members".equals( kind ) ) {
        copy.put( "param", text( f, "id" ) );
      }
      own.add( copy );
    }
    List<ObjectNode> all = new ArrayList<>( own );
    for ( Binding b : bindings ) {
      ObjectNode f = Json.MAPPER.createObjectNode();
      f.put( "id", "p-" + b.param ).put( "kind", "members" ).put( "mode", "include" ).put( "level", b.level ).put( "hierarchy", b.hierarchy ).put( "caption", b.caption );
      f.set( "members", b.values );
      f.put( "param", b.param );
      all.add( f );
    }
    ObjectNode s = ( (ObjectNode) spec ).deepCopy();
    ArrayNode filterArray = s.putArray( "filters" );
    all.forEach( filterArray::add );

    ObjectNode out = Json.MAPPER.createObjectNode();
    out.put( "mdx", build( s, cubeName, depthOf, today ) );
    JsonNode options = s.path( "options" );
    if ( options.path( "grandTotalRows" ).asBoolean( false ) && s.path( "rows" ).size() > 0 ) {
      ObjectNode totals = s.deepCopy();
      totals.putArray( "rows" );
      totals.path( "measures" ).forEach( m -> ( (ObjectNode) m ).putNull( "sort" ) );
      out.put( "totalsMdx", build( totals, cubeName, depthOf, today ) );
    } else {
      out.putNull( "totalsMdx" );
    }
    ObjectNode captions = out.putObject( "measureCaptions" );
    for ( JsonNode m : s.path( "measures" ) ) {
      captions.put( measureName( m ), text( m, "caption" ) );
    }
    ArrayNode parts = Json.MAPPER.createArrayNode();
    List<String> texts = new ArrayList<>();
    for ( JsonNode f : filterArray ) {
      ObjectNode p = parts.addObject();
      if ( "members".equals( text( f, "kind" ) ) && f.path( "param" ).isTextual() && !f.path( "param" ).asText().isEmpty() ) {
        p.put( "param", f.path( "param" ).asText() );
      }
      String t = describeFilter( f, meta::measureCaption );
      p.put( "text", t );
      texts.add( t );
    }
    out.put( "filterText", list( texts, "; " ) );
    out.set( "filterParts", parts );
    ArrayNode params = out.putArray( "params" );
    for ( ObjectNode f : own ) {
      if ( "members".equals( text( f, "kind" ) ) ) {
        ObjectNode p = params.addObject();
        p.put( "name", text( f, "id" ) ).put( "label", text( f, "caption" ) ).put( "level", text( f, "level" ) ).put( "hierarchy", text( f, "hierarchy" ) ).put( "mode", text( f, "mode" ) );
        p.set( "values", f.path( "members" ).deepCopy() );
      }
    }
    for ( Binding b : bindings ) {
      ObjectNode p = params.addObject();
      p.put( "name", b.param ).put( "label", b.label ).put( "level", b.level ).put( "hierarchy", b.hierarchy );
      p.set( "values", b.values.deepCopy() );
      p.put( "allowAll", true );
    }
    return out;
  }
}
