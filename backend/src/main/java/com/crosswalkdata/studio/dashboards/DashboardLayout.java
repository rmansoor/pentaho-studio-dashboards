/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where each widget of a saved dashboard sits, for both .xboard formats.
 * <ul>
 * <li>Version 1: one page; positions are the widgets' own <code>x</code>, <code>y</code>, <code>w</code>,
 * <code>h</code>.</li>
 * <li>Version 2: <code>pages[]</code>, each with <code>layouts.lg</code> items <code>{i, x, y, w, h}</code> keyed by
 * widget id. A widget is placed on the first page that holds it; widgets on no page go to the bottom of the first.</li>
 * </ul>
 * This mirrors <code>migrateDashboard</code> in the frontend (spec.ts), so server output and the editor agree.
 */
public final class DashboardLayout {

  /** The newest .xboard format this build reads. */
  public static final int VERSION = 2;

  /** A widget and its place, in 12-column grid units. */
  public static final class Placed {
    public final JsonNode widget;
    public final int x;
    public final int y;
    public final int w;
    public final int h;

    Placed( JsonNode widget, int x, int y, int w, int h ) {
      this.widget = widget;
      this.x = x;
      this.y = y;
      this.w = w;
      this.h = h;
    }
  }

  /** One page: its title and its widgets in reading order (top to bottom, then left to right). */
  public static final class Page {
    public final String title;
    public final List<Placed> widgets;

    Page( String title, List<Placed> widgets ) {
      this.title = title;
      this.widgets = widgets;
    }
  }

  /** One tab of a container widget: its title and its widgets in reading order. */
  public static final class Tab {
    public final String title;
    public final List<Placed> widgets;

    Tab( String title, List<Placed> widgets ) {
      this.title = title;
      this.widgets = widgets;
    }
  }

  /**
   * A container widget's tabs with their widgets (CWBA-150), in each tab's 12-column layout. Mirrors repair() in
   * spec.ts: a widget is held once, by the first container that lists it, and never a container or section.
   */
  public static List<Tab> tabs( JsonNode dash, JsonNode container ) {
    Map<String, JsonNode> byId = new HashMap<>();
    dash.path( "widgets" ).forEach( w -> byId.putIfAbsent( Json.text( w, "id", "" ), w ) );
    Set<String> claimed = new HashSet<>();
    for ( JsonNode w : dash.path( "widgets" ) ) {
      if ( w == container || Json.text( w, "id", "" ).equals( Json.text( container, "id", "" ) ) ) {
        break;
      }
      tabs( w, byId, claimed );
    }
    return tabs( container, byId, claimed );
  }

  private static List<Tab> tabs( JsonNode w, Map<String, JsonNode> byId, Set<String> claimed ) {
    List<Tab> out = new ArrayList<>();
    if ( w == null || !"container".equals( Json.text( w, "type", "" ) ) ) {
      return out;
    }
    for ( JsonNode t : w.path( "container" ).path( "tabs" ) ) {
      List<Placed> placed = new ArrayList<>();
      for ( JsonNode it : t.path( "layout" ) ) {
        JsonNode child = byId.get( Json.text( it, "i", "" ) );
        String type = child == null ? "" : Json.text( child, "type", "" );
        if ( child == null || "container".equals( type ) || "section".equals( type ) || !claimed.add( Json.text( it, "i", "" ) ) ) {
          continue;
        }
        placed.add( new Placed( child, it.path( "x" ).asInt( 0 ), it.path( "y" ).asInt( 0 ), it.path( "w" ).asInt( 6 ), it.path( "h" ).asInt( 6 ) ) );
      }
      placed.sort( READING_ORDER );
      out.add( new Tab( Json.text( t, "title", "" ), placed ) );
    }
    return out;
  }

  private static final Comparator<Placed> READING_ORDER =
    Comparator.<Placed>comparingInt( p -> p.y ).thenComparingInt( p -> p.x );

  private DashboardLayout() {
  }

  /**
   * The dashboard's pages with their placed widgets.
   *
   * @throws Json.BadRequest when the document was written by a newer build (format above {@link #VERSION})
   */
  public static List<Page> pages( JsonNode dash ) {
    int version = dash.path( "version" ).asInt( 1 );
    if ( version > VERSION ) {
      throw new Json.BadRequest( "This dashboard was saved by a newer version of Studio Dashboards (format " + version
        + "). Update the plugin to render it." );
    }
    return version >= 2 ? fromPages( dash ) : List.of( new Page( "", fromWidgets( dash ) ) );
  }

  private static List<Placed> fromWidgets( JsonNode dash ) {
    List<Placed> placed = new ArrayList<>();
    dash.path( "widgets" ).forEach( w -> placed.add(
      new Placed( w, w.path( "x" ).asInt( 0 ), w.path( "y" ).asInt( 0 ), w.path( "w" ).asInt( 6 ), w.path( "h" ).asInt( 6 ) ) ) );
    placed.sort( READING_ORDER );
    return placed;
  }

  private static List<Page> fromPages( JsonNode dash ) {
    Map<String, JsonNode> byId = new HashMap<>();
    List<String> order = new ArrayList<>();
    dash.path( "widgets" ).forEach( w -> {
      String id = Json.text( w, "id", "" );
      if ( !id.isEmpty() && !byId.containsKey( id ) ) {
        byId.put( id, w );
        order.add( id );
      }
    } );
    Set<String> placedIds = new HashSet<>();
    // widgets held by containers (CWBA-150) are drawn inside them, not on a page
    for ( String id : order ) {
      for ( Tab t : tabs( byId.get( id ), byId, new HashSet<>() ) ) {
        t.widgets.forEach( p -> placedIds.add( Json.text( p.widget, "id", "" ) ) );
      }
    }
    List<String> titles = new ArrayList<>();
    List<List<Placed>> lists = new ArrayList<>();
    dash.path( "pages" ).forEach( p -> {
      List<Placed> placed = new ArrayList<>();
      p.path( "layouts" ).path( "lg" ).forEach( it -> {
        String id = Json.text( it, "i", "" );
        JsonNode w = byId.get( id );
        if ( w != null && placedIds.add( id ) ) {
          placed.add( new Placed( w, it.path( "x" ).asInt( 0 ), it.path( "y" ).asInt( 0 ), it.path( "w" ).asInt( 6 ),
            it.path( "h" ).asInt( 6 ) ) );
        }
      } );
      titles.add( Json.text( p, "title", "" ) );
      lists.add( placed );
    } );
    if ( lists.isEmpty() ) {
      titles.add( "" );
      lists.add( new ArrayList<>() );
    }
    List<Placed> first = lists.get( 0 );
    int bottom = first.stream().mapToInt( p -> p.y + p.h ).max().orElse( 0 );
    for ( String id : order ) {
      if ( placedIds.add( id ) ) {
        first.add( new Placed( byId.get( id ), 0, bottom, 6, 6 ) );
        bottom += 6;
      }
    }
    List<Page> pages = new ArrayList<>();
    for ( int i = 0; i < lists.size(); i++ ) {
      lists.get( i ).sort( READING_ORDER );
      pages.add( new Page( titles.get( i ), lists.get( i ) ) );
    }
    return pages;
  }
}
