package org.pentaho.studio.dashboards;

import java.util.Locale;
import java.util.Set;

/**
 * The check on a calculated measure's formula (CWBA-350). The server writes the formula into a {@code WITH MEMBER ... AS
 * <formula>} line of the query it builds, so it has to be one expression and nothing else: it can't end the line early
 * (a comment, a semicolon), add a second property or member (a comma outside brackets), close the member's own
 * parentheses, start another statement, or read another cube ({@code LookupCube}).
 *
 * <p>The text is read the way MDX reads it: {@code [names]} (a closing bracket is doubled to be a literal one) and
 * {@code "strings"} / {@code 'strings'} (a quote is doubled) are taken whole, and everything else is checked.
 * Parameter markers ({@code /*@p:...*}{@code /}) are written by the server only, so the text of a formula, quoted or
 * not, may never hold a comment opener or closer.</p>
 */
final class MdxFormula {
  private MdxFormula() {
  }

  /** Words that begin another statement or clause, or reach another cube. Compared without regard to case. */
  static final Set<String> FORBIDDEN_WORDS = Set.of( "LOOKUPCUBE", "SELECT", "WITH", "MEMBER", "SET", "FROM", "WHERE", "DRILLTHROUGH", "CREATE", "UPDATE", "SCOPE", "CALCULATION" );

  /** Throws with the reason the text isn't a single expression. */
  static void check( String formula ) throws InlineTables.Invalid {
    String f = formula == null ? "" : formula;
    if ( f.isBlank() ) {
      throw new InlineTables.Invalid( "A calculated measure needs a formula." );
    }
    if ( f.length() > InlineCharts.MAX_EXPRESSION ) {
      throw new InlineTables.Invalid( "A calculated measure's formula is too long." );
    }
    // markers are the server's own; no comment opener or closer may appear anywhere, even inside a name or a string
    if ( f.contains( "/*" ) || f.contains( "*/" ) ) {
      throw new InlineTables.Invalid( "A calculated measure's formula can't hold comments." );
    }
    int depth = 0;
    int i = 0;
    int n = f.length();
    while ( i < n ) {
      char c = f.charAt( i );
      if ( c < 0x20 && c != '\n' && c != '\r' && c != '\t' ) {
        throw new InlineTables.Invalid( "A calculated measure's formula can't hold control characters." );
      }
      if ( c == '[' ) {
        i = skipQuoted( f, i, ']', "a name that isn't closed with ]" );
        continue;
      }
      if ( c == '"' || c == '\'' ) {
        i = skipQuoted( f, i, c, "a string that isn't closed" );
        continue;
      }
      if ( c == '/' && i + 1 < n && f.charAt( i + 1 ) == '/' || c == '-' && i + 1 < n && f.charAt( i + 1 ) == '-' ) {
        throw new InlineTables.Invalid( "A calculated measure's formula can't hold comments." );
      }
      if ( c == ';' ) {
        throw new InlineTables.Invalid( "A calculated measure's formula must be one expression, not several statements." );
      }
      if ( c == '(' || c == '{' ) {
        depth++;
      } else if ( c == ')' || c == '}' ) {
        if ( --depth < 0 ) {
          throw new InlineTables.Invalid( "A calculated measure's formula has a closing bracket with no opening one." );
        }
      } else if ( c == ',' && depth == 0 ) {
        throw new InlineTables.Invalid( "A calculated measure's formula must be one expression: a comma is only allowed inside brackets." );
      }
      if ( Character.isLetter( c ) || c == '_' ) {
        int j = i;
        while ( j < n && ( Character.isLetterOrDigit( f.charAt( j ) ) || f.charAt( j ) == '_' ) ) {
          j++;
        }
        String word = f.substring( i, j ).toUpperCase( Locale.ROOT );
        if ( FORBIDDEN_WORDS.contains( word ) ) {
          throw new InlineTables.Invalid( "LOOKUPCUBE".equals( word ) ? "A calculated measure's formula can't read another cube (LookupCube)."
            : "A calculated measure's formula must be one expression: " + word + " isn't allowed in it." );
        }
        i = j;
        continue;
      }
      i++;
    }
    if ( depth != 0 ) {
      throw new InlineTables.Invalid( "A calculated measure's formula has an opening bracket that isn't closed." );
    }
  }

  /** The index after the quoted text starting at {@code start}; a doubled closing character is part of the text. */
  private static int skipQuoted( String f, int start, char close, String unclosed ) throws InlineTables.Invalid {
    int i = start + 1;
    while ( i < f.length() ) {
      if ( f.charAt( i ) == close ) {
        if ( i + 1 < f.length() && f.charAt( i + 1 ) == close ) {
          i += 2;
          continue;
        }
        return i + 1;
      }
      i++;
    }
    throw new InlineTables.Invalid( "A calculated measure's formula has " + unclosed + "." );
  }
}
