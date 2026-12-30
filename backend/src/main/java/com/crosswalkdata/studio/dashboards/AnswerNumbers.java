/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The numbers in the sentences of an answer to "Ask this dashboard" (CWBA-421). The server already recomputes the
 * figures an answer lists; here every number its text states must be one of those figures (rounded or shortened is
 * fine), or come from the question, a filter, a query or a name in the results, or be part of a date, or count things
 * the results show. A sentence with any other number isn't shown to the viewer as a fact.
 *
 * <p>The words around numbers are read in English. In another language more sentences are left out, never fewer.
 * Comparisons without a number ("twice as much") aren't checked.</p>
 */
final class AnswerNumbers {
  /** An answer's text without the sentences it can't back, and how many those were. */
  record Kept( String text, int leftOut ) {
  }

  private static final int CI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
  private static final String SCALE = "thousand|million|billion|trillion|mn|bn|tn";
  private static final String PERCENT = "%|percentage\\s+points?|percent|per\\s+cent|pp";
  /** After a number: it's an amount, not a day or a year. */
  private static final String AMOUNT = "(?![\\d,.]*\\d)(?!\\s?(?:" + PERCENT + "|" + SCALE + "|units?|orders?|dollars?|euros?|pounds?|items?|pieces?|times)(?!\\p{L}))(?![kmbx](?!\\p{L}))";
  private static final String MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)";
  private static final String DAY = "(?:0?[1-9]|[12]\\d|3[01])(?:st|nd|rd|th)?";
  private static final String YEAR = "(?:19|20)\\d\\d";
  private static final String TO = "\\s?(?:-|\u2013|to|and|until)\\s?";
  /** Dates and periods, whatever the results hold. */
  private static final List<Pattern> DATES = List.of(
    Pattern.compile( "(?<![\\d.,])" + YEAR + "-\\d{2}(?:-\\d{2})?(?![\\d-])" ),
    Pattern.compile( "(?<![\\d.,/])\\d{1,2}/(?:\\d{1,2}/)?(?:" + YEAR + "|\\d{2}(?=/|\\b)(?<=/\\d{1,2}/\\d{2}))(?![\\d/])" ),
    Pattern.compile( "(?<![\\d.,])" + YEAR + "/\\d{2}(?!\\d)" ),
    Pattern.compile( "(?<![\\d.,:])\\d{1,2}:\\d{2}(?::\\d{2})?(?![\\d:])" ),
    Pattern.compile( "(?<![\\p{L}\\d.,])" + DAY + "(?:" + TO + DAY + ")?\\s+(?:of\\s+)?" + MONTH + "\\b\\.?(?:,?\\s+" + YEAR + AMOUNT + ")?", CI ),
    Pattern.compile( "\\b" + MONTH + "\\b\\.?\\s+" + DAY + "(?!\\p{L})" + AMOUNT + "(?:" + TO + DAY + "(?!\\p{L})" + AMOUNT + ")?(?:,?\\s+" + YEAR + AMOUNT + ")?", CI ),
    Pattern.compile( "\\b" + MONTH + "\\b\\.?,?\\s+(?:" + YEAR + AMOUNT + "|['\u2019]\\d\\d(?!\\d))", CI ),
    Pattern.compile( "\\b(?:q|qtr|quarter|half|h)\\s?[1-4](?!\\d|\\p{L})" + AMOUNT + "(?:,?\\s+(?:of\\s+)?" + YEAR + AMOUNT + ")?", CI ),
    Pattern.compile( "\\b(?:week|month|day)\\s[1-5]?\\d(?!\\d|\\p{L})" + AMOUNT, CI ),
    Pattern.compile( "\\b(?:year|fy|fiscal|calendar year|in|during|since|until|early|late|mid|end of|start of|beginning of)[\\s-]" + YEAR + "(?:" + TO + YEAR + ")?" + AMOUNT, CI ),
    Pattern.compile( "\\b(?:between|from)\\s" + YEAR + TO + YEAR + AMOUNT, CI ),
    Pattern.compile( "(?<![\\d.,])(?:19|20)\\d0s\\b" ) );
  private static final Pattern A_YEAR = Pattern.compile( "(?<![\\p{L}\\d.,$\u20ac\u00a3\u00a5])" + YEAR + "(?!\\p{L})" + AMOUNT, CI );
  private static final Pattern LIST_MARKER = Pattern.compile( "(?m)^\\s*\\(?\\d{1,2}[.)](?=\\s)" );
  /** Codes such as S18_2325, Q3 or B2B: a letter comes first, so they're names. Currency codes aren't. */
  private static final Pattern CODE = Pattern.compile( "(?<![\\p{L}\\d_])(?!(?:usd|eur|gbp|chf|jpy|cad|aud)\\d)[\\p{L}_][\\p{L}_]*\\d[\\p{L}\\d_]*(?:-[\\p{L}\\d_]+)*", CI );
  private static final Pattern NUMBER = Pattern.compile(
    "(?<sign>(?<![\\p{L}\\d)%])[-\u2212]\\s?)?(?<cur>[$\u20ac\u00a3\u00a5]\\s?|(?:usd|eur|gbp|chf|jpy|cad|aud)\\s?)?"
      + "(?<digits>\\d+(?:[.,\u00a0\u202f\u2009]\\d+)*)(?:(?<ord>st|nd|rd|th)(?!\\p{L})|\\s?(?<pct>" + PERCENT + ")(?!\\p{L})|\\s?(?<scale>" + SCALE + ")(?!\\p{L})|(?<short>[kmbx])(?!\\p{L}))?", CI );
  private static final List<String> WORDS = List.of( "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
    "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen" );
  private static final List<String> TENS = List.of( "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety" );
  /** "two", "twenty-five percent", "a million". "One" alone is a pronoun too often, and "two-thirds" is no count. */
  private static final Pattern WORD = Pattern.compile( "(?<![\\p{L}\\d-])(?:(?<tens>" + String.join( "|", TENS ) + ")(?:[- ](?<ones>" + String.join( "|", WORDS.subList( 1, 10 ) ) + "))?|(?<word>"
    + String.join( "|", WORDS ) + "|an?|half\\s+an?))(?:[\\s-](?:(?<scale>hundred|" + SCALE + ")|(?<pct>" + PERCENT + ")))?(?!\\p{L}|-?(?:thirds?|quarters|fifths|tenths))", CI );
  private static final Set<String> COUNTABLE = Set.of( "item", "period", "day", "week", "month", "quarter", "year", "row", "result", "group", "category", "value", "figure", "one", "member", "column" );
  /** Between a count and what it counts: "2 of the 4 biggest territories". */
  private static final Set<String> BETWEEN = Set.of( "of", "the", "all", "these", "those", "other", "top", "bottom", "biggest", "largest", "smallest", "best", "worst", "highest", "lowest", "remaining",
    "different", "consecutive", "full", "whole", "last", "latest", "first", "previous", "next" );
  private static final Set<String> ENDS = Set.of( "in", "for", "at", "by", "to", "from", "with", "and", "or", "than", "was", "were", "is", "are", "on", "over", "under", "but", "while", "versus", "vs" );
  private static final Pattern NOT_AN_END = Pattern.compile( "(?:^|[^\\p{L}])(?:vs|approx|inc|ltd|co|corp|no|st|mr|mrs|ms|dr|e\\.g|i\\.e|etc|avg|max|min|\\p{L})\\.$", CI );

  /** A number as written: its value, how exactly it's given and what kind it is. */
  private record Stated( int at, int end, String text, double value, int decimals, double scale, boolean percent, boolean money, boolean negative, boolean plain, boolean ordinal, boolean word ) {
    double full() {
      return value * scale;
    }
  }

  private record Given( double value, boolean percent ) {
  }

  private final JsonNode figures;
  private final List<Given> given = new ArrayList<>();
  private final Set<String> years = new HashSet<>();
  private final Set<String> labels = new LinkedHashSet<>();
  private final Set<String> countable = new HashSet<>( COUNTABLE );
  private final Set<String> measured = new HashSet<>();
  private final Set<Integer> sizes = new HashSet<>();
  private int most = 2;

  AnswerNumbers( String question, JsonNode context, JsonNode steps, JsonNode figures, JsonNode catalog ) {
    this.figures = figures;
    given( question );
    context.path( "filters" ).forEach( f -> {
      String t = f.asText( "" );
      given( t );
      // "Month: Jan, Feb, Mar" covers three
      most = Math.max( most, t.substring( t.indexOf( ':' ) + 1 ).split( "," ).length );
    } );
    catalog.path( "measures" ).forEach( m -> {
      label( Json.text( m, "caption", "" ) );
      words( Json.text( m, "caption", "" ) ).forEach( w -> measured.add( stem( w ) ) );
    } );
    catalog.path( "levels" ).forEach( l -> words( Json.text( l, "caption", "" ) ).stream().filter( w -> w.length() > 2 ).forEach( w -> countable.add( stem( w ) ) ) );
    for ( JsonNode s : steps ) {
      for ( JsonNode q : s.path( "queries" ) ) {
        asked( q.path( "query" ) );
      }
      for ( JsonNode r : s.path( "results" ) ) {
        if ( Json.text( r, "error", null ) != null ) {
          continue;
        }
        r.path( "columns" ).forEach( c -> label( c.asText( "" ) ) );
        most = Math.max( most, Math.max( r.path( "columns" ).size() - 1, r.path( "rows" ).size() ) );
        sizes.add( r.path( "rows" ).size() );
        r.path( "rows" ).forEach( row -> row.forEach( c -> {
          if ( c.isTextual() ) {
            label( c.asText() );
          }
        } ) );
      }
    }
    most = Math.max( most, figures.size() );
  }

  /** Numbers the viewer gave; their dates only back dates. */
  private void given( String text ) {
    if ( text == null ) {
      return;
    }
    years( text );
    for ( Stated n : stated( maskDates( text, true ) ) ) {
      given.add( new Given( n.full(), n.percent ) );
    }
  }

  /** A query's own counts (top 5, the latest 3) and the members it names. */
  private void asked( JsonNode q ) {
    if ( q.isNumber() ) {
      given.add( new Given( q.asDouble(), false ) );
    } else if ( q.isTextual() ) {
      label( q.asText() );
    } else {
      q.forEach( this::asked );
    }
  }

  private void label( String text ) {
    if ( text.chars().anyMatch( Character::isDigit ) ) {
      labels.add( text.trim() );
      years( text );
    }
  }

  private void years( String text ) {
    Matcher m = Pattern.compile( "(?<!\\d)" + YEAR + "(?!\\d)" ).matcher( text );
    while ( m.find() ) {
      years.add( m.group() );
    }
  }

  // ------------------------------------------------------------------ the answer

  /** The numbers in a text that nothing backs, as written; each once. */
  List<String> unbacked( String text ) {
    return unbackedIn( text ).stream().map( n -> n.text.trim() ).distinct().toList();
  }

  /** The text without its sentences that state an unbacked number. */
  Kept keep( String text ) {
    List<Stated> bad = unbackedIn( text );
    if ( bad.isEmpty() ) {
      return new Kept( text, 0 );
    }
    StringBuilder out = new StringBuilder();
    int left = 0;
    for ( int[] s : sentences( text ) ) {
      if ( bad.stream().anyMatch( n -> n.at >= s[ 0 ] && n.at < s[ 1 ] ) ) {
        left++;
        // keep the line break that followed
        String gone = text.substring( s[ 0 ], s[ 1 ] );
        int at = out.length();
        if ( gone.endsWith( "\n" ) && at > 0 && out.charAt( at - 1 ) != '\n' ) {
          out.append( '\n' );
        }
      } else {
        out.append( text, s[ 0 ], s[ 1 ] );
      }
    }
    return new Kept( out.toString().trim(), left );
  }

  /** Where each sentence starts and ends, with the space after it. A line is a sentence of its own. */
  private static List<int[]> sentences( String text ) {
    List<int[]> out = new ArrayList<>();
    int start = 0;
    Matcher m = Pattern.compile( "[.!?][\"\u201d')]*\\s+|\\n+" ).matcher( text );
    while ( m.find() ) {
      boolean line = m.group().indexOf( '\n' ) >= 0;
      String before = text.substring( start, m.start() + 1 );
      boolean marker = before.trim().matches( "\\(?\\d{1,2}\\." );
      if ( !line && ( marker || NOT_AN_END.matcher( before ).find() || m.end() < text.length() && Character.isLowerCase( text.charAt( m.end() ) ) ) ) {
        continue;
      }
      out.add( new int[] { start, m.end() } );
      start = m.end();
    }
    if ( start < text.length() ) {
      out.add( new int[] { start, text.length() } );
    }
    return out;
  }

  private List<Stated> unbackedIn( String text ) {
    String t = LIST_MARKER.matcher( text ).replaceAll( m -> " ".repeat( m.group().length() ) );
    // a name is a name, digits and all; the longest first
    for ( String label : labels.stream().filter( l -> !l.matches( "[\\d.,\\s]+" ) ).sorted( ( a, b ) -> b.length() - a.length() ).toList() ) {
      t = blank( t, Pattern.compile( "(?<![\\p{L}\\d])" + Pattern.quote( label ) + "(?![\\p{L}\\d%]|[.,]\\d)", CI ) );
    }
    t = maskDates( t, false );
    List<Stated> bad = new ArrayList<>();
    for ( Stated n : stated( t ) ) {
      if ( !isFigure( n, t ) && !isGiven( n ) && !isName( n, t ) && !isCount( n, t ) ) {
        bad.add( n );
      }
    }
    return bad;
  }

  private static String blank( String t, Pattern p ) {
    return p.matcher( t ).replaceAll( m -> " ".repeat( m.group().length() ) );
  }

  private String maskDates( String text, boolean anyYear ) {
    String t = text;
    for ( Pattern p : DATES ) {
      t = blank( t, p );
    }
    return A_YEAR.matcher( t ).replaceAll( m -> anyYear || years.contains( m.group() ) ? " ".repeat( m.group().length() ) : m.group() );
  }

  /** Every number in a text, in digits or words. */
  private static List<Stated> stated( String source ) {
    String text = blank( source, CODE );
    List<Stated> out = new ArrayList<>();
    Matcher m = NUMBER.matcher( text );
    while ( m.find() ) {
      String digits = m.group( "digits" );
      String plain = digits.replaceAll( "[\u00a0\u202f\u2009]", "" );
      boolean grouped = plain.matches( "\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?" );
      if ( grouped ) {
        plain = plain.replace( ",", "" );
      } else if ( plain.matches( "\\d{1,3}(?:\\.\\d{3}){2,}(?:,\\d+)?|\\d{1,3}(?:\\.\\d{3})+,\\d+" ) ) {
        plain = plain.replace( ".", "" ).replace( ',', '.' );
      } else if ( plain.matches( "\\d+,\\d+" ) ) {
        plain = plain.replace( ',', '.' );
      } else {
        plain = plain.replace( ",", "" );
      }
      if ( !plain.matches( "\\d{1,15}(?:\\.\\d+)?" ) ) {
        // no number anyone can check, such as 1.2.3
        out.add( new Stated( m.start(), m.end(), m.group(), Double.NaN, 0, 1, false, false, false, false, false, false ) );
        continue;
      }
      int dot = plain.indexOf( '.' );
      String s = m.group( "scale" ) != null ? m.group( "scale" ) : m.group( "short" );
      boolean money = m.group( "cur" ) != null;
      boolean percent = m.group( "pct" ) != null;
      boolean bare = !money && !percent && s == null && !grouped && dot < 0 && m.group( "sign" ) == null;
      out.add( new Stated( m.start(), m.end(), m.group(), Double.parseDouble( plain ), dot < 0 ? 0 : plain.length() - dot - 1, scale( s ), percent, money, m.group( "sign" ) != null, bare,
        m.group( "ord" ) != null, false ) );
    }
    m = WORD.matcher( text );
    while ( m.find() ) {
      String word = m.group( "word" ) == null ? null : m.group( "word" ).toLowerCase( Locale.ROOT );
      String s = m.group( "scale" );
      boolean percent = m.group( "pct" ) != null;
      double v;
      if ( word == null ) {
        v = 20 + 10 * TENS.indexOf( m.group( "tens" ).toLowerCase( Locale.ROOT ) ) + ( m.group( "ones" ) == null ? 0 : WORDS.indexOf( m.group( "ones" ).toLowerCase( Locale.ROOT ) ) );
      } else if ( word.startsWith( "half" ) || word.equals( "a" ) || word.equals( "an" ) || word.equals( "one" ) ) {
        if ( s == null && !( percent && word.equals( "one" ) ) ) {
          continue;
        }
        v = word.startsWith( "half" ) ? 0.5 : 1;
      } else {
        v = WORDS.indexOf( word );
        if ( v == 0 && !percent ) {
          continue; // "zero" says there is nothing
        }
      }
      out.add( new Stated( m.start(), m.end(), m.group(), v, word != null && word.startsWith( "half" ) ? 1 : 0, scale( s ), percent, false, false, s == null && !percent, false, true ) );
    }
    return out;
  }

  private static double scale( String s ) {
    return s == null ? 1 : switch ( s.toLowerCase( Locale.ROOT ) ) {
      case "hundred" -> 1e2;
      case "thousand", "k" -> 1e3;
      case "million", "mn", "m" -> 1e6;
      case "billion", "bn", "b" -> 1e9;
      case "trillion", "tn" -> 1e12;
      default -> 1; // "2.5x"
    };
  }

  // ------------------------------------------------------------------ what backs a number

  private static final Pattern ABOUT = Pattern.compile( "(?:about|around|roughly|approximately|approx\\.?|some|circa|close to|~)\\s*$", CI );
  private static final Pattern ABOVE = Pattern.compile( "(?:over|above|more than|exceed(?:s|ed|ing)?|at least|just over)\\s*$", CI );
  private static final Pattern BELOW = Pattern.compile( "(?:nearly|almost|under|below|less than|fewer than|just under|up to|at most)\\s*$", CI );

  /** One of the answer's figures, rounded as the text gives it. */
  private boolean isFigure( Stated n, String text ) {
    String before = text.substring( Math.max( 0, n.at - 16 ), n.at );
    for ( JsonNode f : figures ) {
      Double w = DashboardQuestions.number( Json.text( f, "value", "" ) );
      if ( w == null || n.negative && w >= 0 && !"down".equals( Json.text( f, "direction", "none" ) ) ) {
        continue;
      }
      if ( close( n, Math.abs( w ), before ) ) {
        return true;
      }
      // a ratio measure returns 0.587 for what the text writes as 59%
      boolean inHundreds = Set.of( "percent", "percent_change", "share" ).contains( Json.text( f, "op", "value" ) );
      if ( n.percent && !inHundreds && Math.abs( w ) <= 1 && close( n, 100 * Math.abs( w ), before ) ) {
        return true;
      }
    }
    return false;
  }

  private static boolean close( Stated n, double figure, String before ) {
    double stated = n.full();
    double off = Math.abs( figure - stated );
    double small = 1e-9 * Math.max( 1, figure );
    // "over 1.1 million" for 1,187,402, but not "over 1.2 million"
    if ( ABOVE.matcher( before ).find() ) {
      return figure >= stated - small && figure <= 1.5 * stated;
    }
    if ( BELOW.matcher( before ).find() ) {
      return figure <= stated + small && figure >= 0.9 * stated;
    }
    double step = 0.5 * Math.pow( 10, -n.decimals ) * n.scale;
    if ( off <= step + small && ( n.scale == 1 || off <= 0.05 * figure ) ) {
      return true;
    }
    // 1,190,000 for 1,187,402
    double zeros = 1;
    while ( n.decimals == 0 && stated >= 100 * zeros && stated % ( 10 * zeros ) == 0 ) {
      zeros *= 10;
    }
    return off <= 0.5 * zeros && off <= 0.005 * figure || ABOUT.matcher( before ).find() && off <= 0.03 * figure;
  }

  /** In the question, a filter or a query. */
  private boolean isGiven( Stated n ) {
    return !n.negative && given.stream().anyMatch( g -> g.percent == n.percent && Math.abs( g.value - n.full() ) <= 1e-9 * Math.max( 1, g.value ) );
  }

  /** Part of a name in the results ("the 747" of Boeing 747), recognised by the word beside it. */
  private boolean isName( Stated n, String text ) {
    if ( !n.plain || n.word ) {
      return false;
    }
    String digits = n.text.trim();
    List<String> before = words( text.substring( 0, n.at ) );
    List<String> after = words( text.substring( n.end ) );
    String prev = before.isEmpty() ? "" : before.get( before.size() - 1 );
    String next = after.isEmpty() ? "" : after.get( 0 );
    for ( String label : labels ) {
      List<String> parts = words( label );
      if ( !parts.contains( digits ) ) {
        continue;
      }
      if ( parts.size() == 1 ? countable.contains( stem( prev ) ) && !ENDS.contains( prev ) : prev.equals( "the" ) || besides( parts, digits, prev, -1 ) || besides( parts, digits, next, 1 ) ) {
        return true;
      }
    }
    return false;
  }

  private static boolean besides( List<String> parts, String digits, String word, int step ) {
    for ( int i = 0; i < parts.size(); i++ ) {
      int j = i + step;
      if ( parts.get( i ).equals( digits ) && j >= 0 && j < parts.size() && parts.get( j ).equals( word ) ) {
        return true;
      }
    }
    return false;
  }

  /** "two of the four territories", "the 3 months", "3rd": no more than the results, or the answer, hold. */
  private boolean isCount( Stated n, String text ) {
    if ( n.ordinal || n.word && n.plain ) {
      return n.value <= most;
    }
    if ( !n.plain || n.value < 1 || n.value > most ) {
      return false;
    }
    int others = 0;
    String rest = text.substring( n.end );
    Matcher stop = Pattern.compile( "[.;:!?\\n]" ).matcher( rest );
    for ( String w : words( stop.find() ? rest.substring( 0, stop.start() ) : rest ) ) {
      if ( BETWEEN.contains( w ) || w.chars().allMatch( Character::isDigit ) || WORDS.contains( w ) ) {
        continue;
      }
      String s = stem( w );
      if ( countable.contains( s ) ) {
        // "12 customers" may be a measure's value: then only a count that is exactly a result's size
        return !measured.contains( s ) || sizes.contains( (int) n.value );
      }
      if ( ENDS.contains( w ) || ++others > 2 ) {
        return false;
      }
    }
    return false;
  }

  private static List<String> words( String text ) {
    List<String> out = new ArrayList<>();
    Matcher m = Pattern.compile( "[\\p{L}\\d]+" ).matcher( text.toLowerCase( Locale.ROOT ) );
    while ( m.find() ) {
      out.add( m.group() );
    }
    return out;
  }

  private static final Map<String, String> PLURALS = Map.of( "people", "person", "series", "series" );

  /** "territories" and "territory" alike. */
  private static String stem( String w ) {
    if ( PLURALS.containsKey( w ) ) {
      return PLURALS.get( w );
    }
    return w.endsWith( "ies" ) && w.length() > 4 ? w.substring( 0, w.length() - 3 ) + "y" : w.endsWith( "s" ) && !w.endsWith( "ss" ) && w.length() > 3 ? w.substring( 0, w.length() - 1 ) : w;
  }
}
