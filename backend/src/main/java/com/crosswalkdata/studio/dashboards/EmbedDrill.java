/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * CWBA-820: drill-down in an embedded analysis, as the live view does it (applyDrill in drill.ts): each step keeps one
 * member of a level the widget shows and shows the next level of that hierarchy in its place.
 *
 * <p>Only within the widget's own analysis: the level must be on its rows or columns (after the steps before it), and
 * the next level is the cube's, not the caller's. The embedded view sends the caption it shows; the member is found on
 * the cube by {@link Members}, as the token's user, among the members of that level (under the member an earlier step
 * kept), and must be exactly one. So a step can only keep a member the user can see, and no unique name the browser
 * wrote reaches a query.</p>
 */
final class EmbedDrill {
  static final int MAX_STEPS = 4;
  private static final String SEGMENT = "&?\\[(?:[^\\]]|\\]\\]){1,200}\\]";
  static final Pattern UNIQUE = Pattern.compile( SEGMENT + "(?:\\." + SEGMENT + "){1,9}" );

  private EmbedDrill() {
  }

  /** One checked step. */
  record Step( String fromLevel, String hierarchy, String member, String caption, String toLevel, String toCaption ) {
  }

  /** A drill the embedding may not do. */
  static final class Refused extends Exception {
    Refused( String reason ) {
      super( reason );
    }
  }

  /** Finds the one member with this caption at the level, under {@code within} (a member, or null): its unique name. */
  @FunctionalInterface
  interface Members {
    String find( String level, String within, String caption ) throws Exception;
  }

  /**
   * Checks the steps against the analysis and its cube: a level it shows, the cube's next level in the same
   * hierarchy, one member with that caption. Returns the steps with the cube's own names and captions.
   */
  static List<Step> check( JsonNode spec, JsonNode steps, CubeModel cube, Members members ) throws Refused {
    if ( steps == null || steps.isMissingNode() || steps.isNull() ) {
      return List.of();
    }
    if ( !steps.isArray() || steps.size() > MAX_STEPS ) {
      throw new Refused( "drill: not a list of at most " + MAX_STEPS + " steps" );
    }
    List<Step> out = new ArrayList<>();
    JsonNode at = spec;
    for ( JsonNode s : steps ) {
      String from = Json.text( s.path( "from" ), "level", "" );
      String asCaption = Json.text( s.path( "member" ), "c", "" );
      CubeModel.Level level = cube.levels.get( from );
      if ( level == null || !shows( at, from ) ) {
        throw new Refused( "drill: a level the widget doesn't show" );
      }
      CubeModel.Level next = null;
      for ( CubeModel.Level l : cube.levelList ) {
        if ( l.hierarchy.equals( level.hierarchy ) && l.depth > level.depth && ( next == null || l.depth < next.depth ) ) {
          next = l;
        }
      }
      if ( next == null ) {
        throw new Refused( "drill: no level below" );
      }
      String asked = Json.text( s.path( "to" ), "level", next.uniqueName );
      if ( !asked.equals( next.uniqueName ) ) {
        throw new Refused( "drill: not the next level" );
      }
      if ( asCaption.isEmpty() || asCaption.length() > 200 || asCaption.chars().anyMatch( Character::isISOControl ) ) {
        throw new Refused( "drill: no member caption" );
      }
      String within = null;
      for ( Step before : out ) {
        if ( before.hierarchy().equals( level.hierarchy ) ) {
          within = before.member();
        }
      }
      String member;
      try {
        member = members.find( from, within, asCaption );
      } catch ( Exception e ) {
        throw new Refused( "drill: the member couldn't be looked up" );
      }
      if ( member == null || member.length() > 1000 || !UNIQUE.matcher( member ).matches() || !member.startsWith( level.hierarchy + "." ) ) {
        throw new Refused( "drill: not one member the user can see" );
      }
      Step step = new Step( from, level.hierarchy, member, caption( asCaption ), next.uniqueName, next.caption );
      out.add( step );
      at = apply( at, List.of( step ), out.size() - 1 );
    }
    return out;
  }

  /** The analysis with checked steps applied (applyDrill in drill.ts). */
  static JsonNode apply( JsonNode spec, List<Step> steps ) {
    JsonNode out = spec;
    for ( int i = 0; i < steps.size(); i++ ) {
      out = apply( out, List.of( steps.get( i ) ), i );
    }
    return out;
  }

  /** {@link #apply(JsonNode, List)} for steps as the request sent them, once {@link #check} has passed. */
  static JsonNode apply( JsonNode spec, JsonNode steps ) {
    List<Step> list = new ArrayList<>();
    for ( JsonNode s : steps ) {
      list.add( new Step( Json.text( s.path( "from" ), "level", "" ), Json.text( s.path( "from" ), "hierarchy", "" ),
        Json.text( s.path( "member" ), "u", "" ), caption( Json.text( s.path( "member" ), "c", "" ) ),
        Json.text( s.path( "to" ), "level", "" ), Json.text( s.path( "to" ), "caption", "" ) ) );
    }
    return apply( spec, list );
  }

  private static JsonNode apply( JsonNode spec, List<Step> one, int index ) {
    Step s = one.get( 0 );
    ObjectNode out = spec.deepCopy();
    for ( String axis : List.of( "rows", "columns" ) ) {
      JsonNode levels = spec.path( axis );
      boolean hasTo = false;
      for ( JsonNode l : levels ) {
        hasTo |= s.toLevel().equals( Json.text( l, "level", "" ) );
      }
      ArrayNode swapped = out.putArray( axis );
      for ( JsonNode l : levels ) {
        if ( !s.fromLevel().equals( Json.text( l, "level", "" ) ) ) {
          swapped.add( l );
        } else if ( !hasTo ) {
          ObjectNode to = swapped.addObject().put( "level", s.toLevel() ).put( "hierarchy", s.hierarchy() ).put( "caption", s.toCaption() );
          if ( l.has( "sort" ) ) {
            to.set( "sort", l.get( "sort" ) );
          }
        }
      }
    }
    ArrayNode filters = out.putArray( "filters" );
    for ( JsonNode f : spec.path( "filters" ) ) {
      if ( !s.fromLevel().equals( Json.text( f, "level", "" ) ) ) {
        filters.add( f );
      }
    }
    ObjectNode keep = filters.addObject().put( "id", "drill-" + index ).put( "kind", "members" ).put( "mode", "include" )
      .put( "level", s.fromLevel() ).put( "hierarchy", s.hierarchy() ).put( "caption", s.caption() );
    keep.putArray( "members" ).addObject().put( "u", s.member() ).put( "c", s.caption() );
    return out;
  }

  private static boolean shows( JsonNode spec, String level ) {
    for ( String axis : List.of( "rows", "columns" ) ) {
      for ( JsonNode l : spec.path( axis ) ) {
        if ( level.equals( Json.text( l, "level", "" ) ) ) {
          return true;
        }
      }
    }
    return false;
  }

  private static String caption( String c ) {
    String t = c == null ? "" : c.replaceAll( "\\p{Cntrl}", " " ).trim();
    return t.length() > 200 ? t.substring( 0, 200 ) : t;
  }

  /**
   * The query that finds the members with this caption at the level (a level of the cube, from its description), under
   * {@code within} (a member an earlier step found on the cube) or across the level, for the caller's role. The caption
   * is an MDX string: quotes doubled, so it can't end the string.
   */
  static String findMdx( String cube, String level, String hierarchy, String within, String caption ) {
    String set = within == null ? level + ".Members" : "DESCENDANTS(" + within + ", " + level + ")";
    return "SELECT {[Measures].DefaultMember} ON COLUMNS, HEAD(FILTER(" + set + ", " + hierarchy + ".CurrentMember.Caption = " + string( caption )
      + "), 2) ON ROWS FROM " + CommentAnchor.bracket( cube );
  }

  static String string( String text ) {
    return "\"" + text.replace( "\"", "\"\"" ) + "\"";
  }

  /** Steps as the renderer applies them, with the cube's names. */
  static ArrayNode json( List<Step> steps ) {
    ArrayNode out = Json.MAPPER.createArrayNode();
    for ( Step s : steps ) {
      ObjectNode o = out.addObject();
      o.putObject( "from" ).put( "level", s.fromLevel() ).put( "hierarchy", s.hierarchy() );
      o.putObject( "member" ).put( "u", s.member() ).put( "c", s.caption() );
      o.putObject( "to" ).put( "level", s.toLevel() ).put( "caption", s.toCaption() );
    }
    return out;
  }
}
