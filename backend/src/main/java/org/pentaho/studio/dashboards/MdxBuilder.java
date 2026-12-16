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

  private static String lastNSet( String set, JsonNode f, String measure ) throws InlineTables.Invalid {
    return ( "last".equals( text( f, "from" ) ) ? "Tail" : "Head" ) + "(Filter(" + set + ", NOT IsEmpty(" + measure + ")), " + count( f ) + ")";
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

  private static List<Group> groupByHierarchy( Iterable<JsonNode> fields, ToIntFunction<String> depthOf ) {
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

  // ------------------------------------------------------------------ filters in one order (filterSets in mdx.ts)

  /** When a filter applies: members, text and dates; then first / last N; then measure conditions; then top / bottom N. */
  private static int stage( JsonNode f ) {
    return switch ( text( f, "kind" ) ) {
      case "lastN" -> 1;
      case "measure" -> 2;
      case "topN" -> 3;
      default -> 0;
    };
  }

  /** Tells two rankings of the same stage and level apart, so that their order doesn't depend on which was added first. */
  private static String rankKey( JsonNode f ) throws InlineTables.Invalid {
    switch ( text( f, "kind" ) ) {
      case "topN":
        return text( f, "mode" ) + "|" + text( f, "measure" );
      case "lastN":
        return text( f, "from" ) + "|" + text( f, "measure" );
      case "measure": {
        List<String> values = new ArrayList<>();
        for ( JsonNode v : f.path( "values" ) ) {
          values.add( num( v.asDouble() ) );
        }
        return text( f, "op" ) + "|" + text( f, "measure" ) + "|" + list( values, "|" );
      }
      default:
        return "";
    }
  }

  /**
   * The sets a report's filters make (CWBA-409), the same as filterSets in mdx.ts, whose comment says which filters a
   * ranking sees. Both number their calculated members as they come up, so they must ask in the same order.
   */
  private static final class FilterSets {
    private final JsonNode filters;
    private final JsonNode measures;
    private final ToIntFunction<String> depthOf;
    private final LocalDate today;
    private final List<Group> colGroups;
    private final List<Group> onAxis = new ArrayList<>();
    private final List<Group> shown = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();
    private final Set<String> noAll = new LinkedHashSet<>();
    private final JsonNode window;
    private final String free;
    /** The WITH sets and members the sets use; complete once they have all been asked for. */
    final List<String> definitions = new ArrayList<>();
    private final Map<String, String> shared = new LinkedHashMap<>();
    private final Map<String, String> named = new LinkedHashMap<>();

    FilterSets( JsonNode spec, List<Group> rowGroups, List<Group> colGroups, ToIntFunction<String> depthOf, LocalDate today, InlineCharts.Cube cube, JsonNode totalsOf ) {
      this.filters = spec.path( "filters" );
      this.measures = spec.path( "measures" );
      this.depthOf = depthOf;
      this.today = today;
      this.colGroups = colGroups;
      onAxis.addAll( rowGroups );
      onAxis.addAll( colGroups );
      shown.addAll( onAxis );
      shown.addAll( groupByHierarchy( totalsOf, depthOf ) );
      List<JsonNode> off = new ArrayList<>();
      filters.forEach( f -> {
        if ( !isShown( text( f, "hierarchy" ) ) ) {
          off.add( f );
        }
      } );
      groups.addAll( shown );
      groups.addAll( groupByHierarchy( off, depthOf ) );
      JsonNode limited = Json.MAPPER.missingNode();
      Set<String> compared = new LinkedHashSet<>();
      for ( JsonNode m : measures ) {
        if ( limited.isMissingNode() && m.path( "window" ).isObject() ) {
          limited = m.path( "window" );
        }
        if ( m.path( "trend" ).isObject() ) {
          compared.add( text( m.path( "trend" ), "hierarchy" ) );
        }
      }
      window = limited;
      String unused = null;
      for ( Map.Entry<String, Boolean> h : cube.hasAll.entrySet() ) {
        if ( !h.getValue() ) {
          if ( !"[Measures]".equals( h.getKey() ) ) {
            noAll.add( h.getKey() );
          }
        } else if ( unused == null && group( groups, h.getKey() ) == null && !compared.contains( h.getKey() ) ) {
          unused = h.getKey();
        }
      }
      free = unused;
    }

    private static Group group( List<Group> in, String hierarchy ) {
      for ( Group g : in ) {
        if ( g.hierarchy.equals( hierarchy ) ) {
          return g;
        }
      }
      return null;
    }

    private boolean isShown( String hierarchy ) {
      return group( shown, hierarchy ) != null;
    }

    private static String deepest( Group g ) {
      return text( g.deepest, "level" );
    }

    private int depth( JsonNode f ) {
      return depthOf.applyAsInt( text( f, "level" ) );
    }

    private static double times( JsonNode f ) {
      return stage( f ) == 1 || stage( f ) == 3 ? Math.max( 1, Math.floor( f.path( "count" ).asDouble() ) ) : 0;
    }

    private List<JsonNode> ordered( String hierarchy ) throws InlineTables.Invalid {
      List<JsonNode> own = new ArrayList<>();
      Map<JsonNode, String> keys = new java.util.IdentityHashMap<>();
      for ( JsonNode f : filters ) {
        if ( hierarchy.equals( text( f, "hierarchy" ) ) ) {
          own.add( f );
          keys.put( f, rankKey( f ) );
        }
      }
      own.sort( ( a, b ) -> {
        if ( stage( a ) != stage( b ) ) {
          return stage( a ) - stage( b );
        }
        if ( stage( a ) == 0 ) {
          return 0; // these only narrow a set: any order gives the same one
        }
        int d = depth( a ) - depth( b );
        int n = d != 0 ? d : Double.compare( times( b ), times( a ) );
        return n != 0 ? n : keys.get( a ).compareTo( keys.get( b ) );
      } );
      return own;
    }

    /** A named set for one that a query repeats; never the same one on an axis and in WHERE (see share in mdx.ts). */
    private String share( String set, boolean inWhere ) {
      String key = inWhere + "|" + set;
      String name = shared.get( key );
      if ( name == null ) {
        name = "[__s" + ( shared.size() + 1 ) + "]";
        shared.put( key, name );
        definitions.add( "SET " + name + " AS " + set );
      }
      return name;
    }

    /** The calculated member that aggregates these sets, on {@code host}; the same sets share one. */
    private String aggregate( String host, List<String> sets ) {
      String body = "Aggregate(" + crossJoin( sets ) + ")";
      String key = host + "|" + body;
      String name = named.get( key );
      if ( name == null ) {
        name = host + ".[__f" + ( named.size() + 1 ) + "]";
        named.put( key, name );
        definitions.add( "MEMBER " + name + " AS " + body + ", SOLVE_ORDER = -12" );
      }
      return name;
    }

    /** What narrows a value besides its own member: other hierarchies' filters, and {@code own}, its shown descendants. */
    private List<String> beside( List<Group> others, List<List<JsonNode>> theirs, String own, boolean inWhere ) throws InlineTables.Invalid {
      List<String> direct = new ArrayList<>();
      List<String> sets = new ArrayList<>();
      String first = null;
      for ( int i = 0; i < others.size(); i++ ) {
        Group g = others.get( i );
        List<JsonNode> fs = theirs.get( i );
        String set = null;
        if ( !text( window, "set" ).isEmpty() && g.hierarchy.equals( text( window, "hierarchy" ) ) && isShown( g.hierarchy )
          && fs.stream().anyMatch( f -> text( f, "id" ).equals( text( window, "filter" ) ) ) ) {
          set = text( window, "set" );
        } else if ( ( free != null || own == null ) && fs.size() == 1 && "members".equals( text( fs.get( 0 ), "kind" ) ) && "include".equals( text( fs.get( 0 ), "mode" ) ) && text( fs.get( 0 ), "param" ).isEmpty()
          && fs.get( 0 ).path( "members" ).size() == 1 && text( fs.get( 0 ), "level" ).equals( deepest( g ) ) ) {
          String one = memberSet( fs.get( 0 ).path( "members" ), g.hierarchy );
          direct.add( one.substring( 1, one.length() - 1 ) );
        } else if ( !fs.isEmpty() ) {
          set = apply( g.hierarchy, deepest( g ), fs, inWhere );
          if ( fs.stream().anyMatch( f -> stage( f ) > 0 ) ) {
            set = share( set, inWhere );
          }
        } else if ( noAll.contains( g.hierarchy ) ) {
          set = deepest( g ) + ".Members";
        }
        if ( set != null ) {
          first = first == null ? g.hierarchy : first;
          sets.add( set );
        }
      }
      String host = free != null ? free : first;
      if ( host == null || sets.isEmpty() && own == null ) {
        return direct;
      }
      List<String> parts = new ArrayList<>();
      if ( own != null ) {
        parts.add( own );
      }
      parts.addAll( sets );
      if ( free != null ) {
        parts.add( "{Ancestor(" + free + ".DefaultMember, " + free + ".Levels(0))}" );
      }
      direct.add( aggregate( host, parts ) );
      return direct;
    }

    /** A measure that works out its own periods is read without that hierarchy's filter. */
    private String ownPeriods( String measure ) {
      for ( JsonNode m : measures ) {
        if ( !"base".equals( text( m, "kind" ) ) && measureName( m ).equals( measure ) ) {
          return m.path( "window" ).isObject() ? text( m.path( "window" ), "hierarchy" ) : m.path( "trend" ).isObject() ? text( m.path( "trend" ), "hierarchy" ) : null;
        }
      }
      return null;
    }

    private List<String> before( String h, JsonNode f, String own, boolean inWhere ) throws InlineTables.Invalid {
      String skip = ownPeriods( text( f, "measure" ) );
      List<Group> others = new ArrayList<>();
      List<List<JsonNode>> theirs = new ArrayList<>();
      for ( Group g : groups ) {
        if ( g.hierarchy.equals( h ) || g.hierarchy.equals( skip ) || !isShown( g.hierarchy ) && group( onAxis, h ) != null ) {
          continue;
        }
        List<JsonNode> fs = ordered( g.hierarchy );
        if ( !( isShown( h ) && !isShown( g.hierarchy ) ) ) {
          boolean chosenOnly = isShown( g.hierarchy ) && !isShown( h );
          fs.removeIf( x -> chosenOnly ? stage( x ) != 0 : stage( x ) >= stage( f ) );
        }
        others.add( g );
        theirs.add( fs );
      }
      return beside( others, theirs, own, inWhere );
    }

    private static String value( List<String> context, String also, String measure ) {
      List<String> parts = new ArrayList<>( context );
      if ( also != null ) {
        parts.add( also );
      }
      parts.add( measure );
      return parts.size() > 1 ? "(" + list( parts, ", " ) + ")" : measure;
    }

    private static String rank( String set, JsonNode f, String value ) throws InlineTables.Invalid {
      return switch ( text( f, "kind" ) ) {
        case "topN" -> ( "top".equals( text( f, "mode" ) ) ? "TopCount" : "BottomCount" ) + "(" + set + ", " + count( f ) + ", " + value + ")";
        case "lastN" -> lastNSet( set, f, value );
        default -> "Filter(" + set + ", " + measureCondition( value, text( f, "op" ), f.path( "values" ) ) + ")";
      };
    }

    /** The members of {@code g} that its filters leave, worked out once when that takes a measure. */
    private String filtered( Group g, boolean inWhere ) throws InlineTables.Invalid {
      List<JsonNode> fs = ordered( g.hierarchy );
      String set = apply( g.hierarchy, deepest( g ), fs, inWhere );
      return fs.stream().anyMatch( f -> stage( f ) > 0 ) ? share( set, inWhere ) : set;
    }

    /** Members of level {@code d} that pass these filters on {@code h}, in this order. */
    private String apply( String h, String d, List<JsonNode> fs, boolean inWhere ) throws InlineTables.Invalid {
      String cur = h + ".CurrentMember";
      int shownDepth = depthOf.applyAsInt( d );
      String set = d + ".Members";
      for ( int i = 0; i < fs.size(); i++ ) {
        JsonNode f = fs.get( i );
        String level = text( f, "level" );
        String anc = level.equals( d ) ? cur : "Ancestor(" + cur + ", " + level + ")";
        boolean below = depth( f ) > shownDepth;
        boolean above = depth( f ) < shownDepth;
        if ( stage( f ) == 0 ) {
          boolean include = "include".equals( text( f, "mode" ) );
          if ( below ) {
            set = "Filter(" + set + ", Count(Intersect(Descendants(" + cur + ", " + level + "), " + filteredLevelSet( f, today ) + ")) > 0)";
            continue;
          }
          switch ( text( f, "kind" ) ) {
            case "members":
              set = ( include ? "Intersect" : "Except" ) + "(" + set + ", Descendants(" + filterMemberSet( f ) + ", " + d + "))";
              break;
            case "captions": {
              String cond = captionCondition( f, anc );
              set = include ? "Filter(" + set + ", " + cond + ")" : "Filter(" + set + ", NOT (" + cond + "))";
              break;
            }
            case "contains":
              set = "Filter(" + set + ", InStr(" + anc + ".Caption, " + mdxString( text( f, "text" ) ) + ") " + ( f.path( "negate" ).asBoolean( false ) ? "=" : ">" ) + " 0)";
              break;
            case "relativeDate":
              set = "Intersect(" + set + ", Descendants(" + relativeDateSet( f, today ) + ", " + d + "))";
              break;
            default:
              break;
          }
          continue;
        }
        List<JsonNode> earlier = fs.subList( 0, i );
        // a parent counts for what the earlier filters leave of it
        boolean partly = above && earlier.stream().anyMatch( e -> depth( e ) > depth( f ) );
        if ( partly ) {
          set = share( set, inWhere );
        }
        List<String> context = before( h, f, partly ? "Intersect(Descendants(" + cur + ", " + d + "), " + set + ")" : null, inWhere );
        String measure = text( f, "measure" );
        if ( !below && !above ) {
          set = rank( set, f, value( context, null, measure ) );
        } else if ( below ) {
          set = "Filter(" + set + ", Count(Intersect(Descendants(" + cur + ", " + level + "), " + rank( apply( h, level, earlier, inWhere ), f, value( context, null, measure ) ) + ")) > 0)";
        } else if ( "measure".equals( text( f, "kind" ) ) && !partly ) {
          set = rank( set, f, value( context, anc, measure ) );
        } else {
          set = "Intersect(" + set + ", Descendants(" + rank( earlier.isEmpty() ? level + ".Members" : "Generate(" + set + ", {" + anc + "})", f, value( context, null, measure ) ) + ", " + d + "))";
        }
      }
      return set;
    }

    String axis( Group g ) throws InlineTables.Invalid {
      String set = filtered( g, false );
      for ( JsonNode l : g.levels ) {
        if ( !text( l, "sort" ).isEmpty() ) {
          return "Order(" + set + ", " + g.hierarchy + ".CurrentMember.Caption, " + text( l, "sort" ) + ")";
        }
      }
      return "Hierarchize(" + set + ")";
    }

    /** A measure as the columns show it, for ranking rows: within the columns' filters. */
    String acrossColumns( String measure ) throws InlineTables.Invalid {
      String skip = ownPeriods( measure );
      List<Group> others = new ArrayList<>();
      List<List<JsonNode>> theirs = new ArrayList<>();
      for ( Group g : colGroups ) {
        if ( !g.hierarchy.equals( skip ) ) {
          others.add( g );
          theirs.add( ordered( g.hierarchy ) );
        }
      }
      return value( beside( others, theirs, null, false ), null, measure );
    }

    String slicer() throws InlineTables.Invalid {
      Set<String> off = new LinkedHashSet<>();
      for ( JsonNode f : filters ) {
        if ( group( onAxis, text( f, "hierarchy" ) ) == null ) {
          off.add( text( f, "hierarchy" ) );
        }
      }
      List<String> where = new ArrayList<>();
      for ( String h : off ) {
        Group g = group( groups, h );
        List<JsonNode> fs = ordered( h );
        // members, text and dates of one level need no more than their own sets
        if ( fs.stream().allMatch( f -> stage( f ) == 0 && text( f, "level" ).equals( deepest( g ) ) ) ) {
          String acc = "";
          for ( JsonNode f : fs ) {
            String one = filteredLevelSet( f, today );
            acc = acc.isEmpty() ? one : "Intersect(" + acc + ", " + one + ")";
          }
          where.add( acc );
        } else {
          where.add( filtered( g, true ) );
        }
      }
      // a total over rows with no All member covers every one of them, not the first
      for ( Group g : shown ) {
        if ( !onAxis.contains( g ) && !off.contains( g.hierarchy ) && noAll.contains( g.hierarchy ) ) {
          where.add( deepest( g ) + ".Members" );
        }
      }
      if ( where.isEmpty() ) {
        return "";
      }
      List<String> braced = new ArrayList<>();
      where.forEach( x -> braced.add( "{" + x + "}" ) );
      return "\nWHERE " + crossJoin( braced );
    }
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
  static String build( JsonNode spec, String cubeName, ToIntFunction<String> depthOf, LocalDate today, InlineCharts.Cube cube, JsonNode totalsOf ) throws InlineTables.Invalid {
    JsonNode measures = spec.path( "measures" );
    if ( measures.size() == 0 ) {
      throw new InlineTables.Invalid( "Add at least one measure" );
    }
    boolean showEmpty = spec.path( "options" ).path( "showEmpty" ).asBoolean( false );
    List<Group> rowGroups = groupByHierarchy( spec.path( "rows" ), depthOf );
    List<Group> colGroups = groupByHierarchy( spec.path( "columns" ), depthOf );
    FilterSets sets = new FilterSets( spec, rowGroups, colGroups, depthOf, today, cube, totalsOf );
    List<String> withs = new ArrayList<>();

    List<String> rowSets = new ArrayList<>();
    for ( Group g : rowGroups ) {
      rowSets.add( sets.axis( g ) );
    }
    List<String> colSets = new ArrayList<>();
    for ( Group g : colGroups ) {
      colSets.add( sets.axis( g ) );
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
        withs.add( "SET [__ranked_" + text( m, "id" ) + "] AS Order([__rows], " + sets.acrossColumns( base( m ) ) + ", BDESC)" );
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
      String by = sets.acrossColumns( measureName( sortMeasure ) ) + ", " + dir;
      if ( sets.noAll.isEmpty() ) {
        rows = "Order(" + rows + ", " + by + ")";
      } else {
        // worked out once, see share; without its empty rows, or a large cross join never ends
        withs.add( "SET [__sorted] AS Order(" + ( showEmpty ? rows : "NonEmpty(" + rows + ", " + columns + ")" ) + ", " + by + ")" );
        rows = "[__sorted]";
      }
    }

    String where = sets.slicer();
    withs.addAll( 0, sets.definitions );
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

    mdx.append( where );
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

  private static boolean onRows( JsonNode spec, String hierarchy ) {
    for ( JsonNode l : spec.path( "rows" ) ) {
      if ( hierarchy.equals( text( l, "hierarchy" ) ) ) {
        return true;
      }
    }
    return false;
  }

  /** A measure in the grand total query (totalled in exec.ts): periods counted outright, and NULL where there's no total. */
  private static void totalled( ObjectNode m, JsonNode spec, InlineCharts.Cube meta ) {
    JsonNode window = m.path( "window" );
    if ( !text( window, "set" ).isEmpty() && onRows( spec, text( window, "hierarchy" ) ) ) {
      m.put( "expression", "Aggregate(" + text( window, "set" ) + ", " + text( m, "base" ) + ")" );
    } else if ( !hasTotal( m, spec, meta, List.of() ) ) {
      m.put( "kind", "calc" ).put( "expression", "NULL" );
    }
  }

  /** Whether a measure has a grand total (hasCubeTotal in totals.ts, for the grand total row). */
  private static boolean hasTotal( JsonNode m, JsonNode spec, InlineCharts.Cube meta, List<String> seen ) {
    switch ( text( m, "kind" ) ) {
      case "base":
        return true;
      case "calc": {
        String id = text( m, "id" );
        if ( seen.contains( id ) ) {
          return false;
        }
        List<String> now = new ArrayList<>( seen );
        now.add( id );
        String expression = text( m, "expression" ).toLowerCase( java.util.Locale.ROOT );
        for ( JsonNode x : spec.path( "measures" ) ) {
          if ( !"base".equals( text( x, "kind" ) ) && !id.equals( text( x, "id" ) ) && expression.contains( measureName( x ).toLowerCase( java.util.Locale.ROOT ) )
            && !hasTotal( x, spec, meta, now ) ) {
            return false;
          }
        }
        return true;
      }
      case "pctOf": {
        String aggregator = meta.measureAggregators.getOrDefault( text( m, "base" ), "" ).toUpperCase( java.util.Locale.ROOT );
        return "SUM".equals( aggregator ) || "COUNT".equals( aggregator );
      }
      case "trend":
        return !onRows( spec, text( m.path( "trend" ), "hierarchy" ) );
      default:
        return false;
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
    out.put( "mdx", build( s, cubeName, depthOf, today, meta, Json.MAPPER.createArrayNode() ) );
    JsonNode options = s.path( "options" );
    if ( options.path( "grandTotalRows" ).asBoolean( false ) && s.path( "rows" ).size() > 0 ) {
      ObjectNode totals = s.deepCopy();
      totals.putArray( "rows" );
      for ( JsonNode m : totals.path( "measures" ) ) {
        totalled( (ObjectNode) m, s, meta );
        ( (ObjectNode) m ).putNull( "sort" );
      }
      out.put( "totalsMdx", build( totals, cubeName, depthOf, today, meta, s.path( "rows" ) ) );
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
