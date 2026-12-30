/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-350: the query the server builds for a cube chart or KPI tile equals the browser's. The golden file is the one the
 * frontend checks against the browser's own code ({@code inlineCubeGolden.test.ts}); here the server's code must give
 * the same, widget by widget, and refuse where the browser gives nothing.
 */
class InlineCubeGoldenTest {

  /** Numbers compared by value: the browser writes 25 where Java may write 25.0. */
  private static final Comparator<JsonNode> BY_VALUE = ( a, b ) -> a.isNumber() && b.isNumber() ? Double.compare( a.asDouble(), b.asDouble() ) : a.equals( b ) ? 0 : 1;

  static JsonNode golden() throws Exception {
    try ( InputStream in = InlineCubeGoldenTest.class.getResourceAsStream( "/inline-cube-golden.json" ) ) {
      return Json.parse( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    }
  }

  /** Equal as JSON, with numbers by value; the first difference's path when not. */
  static String difference( String path, JsonNode expected, JsonNode actual ) {
    if ( expected.isObject() && actual.isObject() ) {
      java.util.TreeSet<String> keys = new java.util.TreeSet<>();
      expected.fieldNames().forEachRemaining( keys::add );
      actual.fieldNames().forEachRemaining( keys::add );
      for ( String k : keys ) {
        if ( !expected.has( k ) || !actual.has( k ) ) {
          return path + "/" + k + ": expected " + expected.get( k ) + ", got " + actual.get( k );
        }
        String d = difference( path + "/" + k, expected.get( k ), actual.get( k ) );
        if ( d != null ) {
          return d;
        }
      }
      return null;
    }
    if ( expected.isArray() && actual.isArray() ) {
      if ( expected.size() != actual.size() ) {
        return path + ": expected " + expected + ", got " + actual;
      }
      for ( int i = 0; i < expected.size(); i++ ) {
        String d = difference( path + "/" + i, expected.get( i ), actual.get( i ) );
        if ( d != null ) {
          return d;
        }
      }
      return null;
    }
    return expected.equals( BY_VALUE, actual ) ? null : path + ": expected " + expected + ", got " + actual;
  }

  /** The cube a case is on. */
  static JsonNode meta( JsonNode golden, JsonNode c ) {
    return c.path( "meta" ).isTextual() ? golden.path( "metas" ).path( c.path( "meta" ).asText() ) : golden.path( "meta" );
  }

  /** What the server makes for one widget of a golden case: the checks, then the snapshot; null when it refuses. */
  static JsonNode server( JsonNode meta, JsonNode dash, String id ) throws Exception {
    JsonNode widget = null;
    for ( JsonNode w : dash.path( "widgets" ) ) {
      if ( id.equals( w.path( "id" ).asText() ) ) {
        widget = w;
      }
    }
    BuilderResource.Cubes cubes = new BuilderResource.Cubes() {
      @Override
      public JsonNode describe( String catalog, String cube ) {
        return meta;
      }

      @Override
      public JsonNode run( String catalog, String mdx ) {
        throw new AssertionError( "building a snapshot runs nothing" );
      }
    };
    try {
      return InlineWidgets.cubeChartFile( widget, dash, cubes, LocalDate.of( 2005, 5, 17 ) ).path( "exec" );
    } catch ( InlineWidgets.Refused e ) {
      return null;
    }
  }

  @Test
  void theServerBuildsTheSnapshotTheBrowserBuilds() throws Exception {
    JsonNode golden = golden();
    int built = 0;
    int refused = 0;
    for ( JsonNode c : golden.path( "cases" ) ) {
      String name = c.path( "name" ).asText();
      for ( JsonNode idNode : c.path( "widgets" ) ) {
        String id = idNode.asText();
        JsonNode expected = c.path( "expected" ).path( id );
        JsonNode actual = server( meta( golden, c ), c.path( "dashboard" ), id );
        if ( expected.isNull() ) {
          assertEquals( null, actual, name + " (" + id + "): the browser makes no snapshot, so the server must refuse" );
          refused++;
        } else {
          assertTrue( actual != null, name + " (" + id + "): the server refused a widget the browser builds" );
          String d = difference( "", expected, actual );
          assertEquals( null, d, name + " (" + id + ") " + d );
          built++;
        }
      }
    }
    assertTrue( built >= 28 && refused >= 7, "built " + built + ", refused " + refused );
  }
}
