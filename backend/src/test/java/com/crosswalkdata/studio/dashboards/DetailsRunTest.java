/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.olap4j.CellSet;
import org.olap4j.OlapStatement;
import org.olap4j.Position;
import org.olap4j.metadata.Member;
import org.pentaho.studio.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * CWBA-420: the rows behind a number in a dashboard are the ones it is made of, whatever the viewer filtered. Runs what
 * the browser asks for (details-golden.json, checked by details.test.ts) on the server's Mondrian.
 */
class DetailsRunTest {
  private static final Path GOLDEN = Path.of( "src/test/resources/details-golden.json" );
  private static final boolean UPDATE = Boolean.getBoolean( "update.golden" );

  @BeforeAll
  static void start() throws Exception {
    FilterOrderTest.start();
  }

  @AfterAll
  static void stop() throws Exception {
    FilterOrderTest.stop();
  }

  /** The members a lookup finds, as the browser reads them. */
  private static ArrayNode members( String mdx ) throws Exception {
    ArrayNode rows = Json.MAPPER.createArrayNode();
    try ( OlapStatement st = FilterOrderTest.olap.createStatement() ) {
      for ( Position p : st.executeOlapQuery( mdx ).getAxes().get( 1 ).getPositions() ) {
        ArrayNode row = rows.addArray();
        for ( Member m : p.getMembers() ) {
          row.addObject().put( "u", m.getUniqueName() ).put( "c", m.getCaption() );
        }
      }
    }
    return rows;
  }

  @TestFactory
  List<DynamicTest> theRowsMakeTheNumber() throws Exception {
    ObjectNode golden = (ObjectNode) Json.parse( Files.readString( GOLDEN ) );
    List<DynamicTest> tests = new ArrayList<>();
    for ( JsonNode c : golden.path( "cases" ) ) {
      ArrayNode found = Json.MAPPER.createArrayNode();
      for ( JsonNode q : c.path( "lookups" ) ) {
        found.add( members( q.asText() ) );
      }
      if ( UPDATE ) {
        ( (ObjectNode) c ).set( "found", found );
        continue;
      }
      tests.add( DynamicTest.dynamicTest( c.path( "name" ).asText(), () -> {
        assertEquals( c.path( "found" ), found );
        String mdx = c.path( "query" ).asText();
        assertFalse( mdx.isEmpty(), "run details.test.ts with UPDATE_GOLDEN=1" );
        List<Double> expected = new ArrayList<>();
        c.path( "rows" ).forEach( r -> expected.add( r.asDouble() ) );
        List<Double> rows = new ArrayList<>();
        try ( OlapStatement st = FilterOrderTest.olap.createStatement() ) {
          CellSet cs = st.executeOlapQuery( mdx );
          assertEquals( expected.stream().mapToDouble( x -> x ).sum(), ( (Number) cs.getCell( 0 ).getValue() ).doubleValue(), 1e-9, mdx );
        }
        try ( OlapStatement st = FilterOrderTest.olap.createStatement(); ResultSet rs = st.executeQuery( "DRILLTHROUGH MAXROWS 500 " + mdx ) ) {
          while ( rs.next() ) {
            rows.add( rs.getDouble( rs.getMetaData().getColumnCount() ) );
          }
        }
        rows.sort( null );
        assertEquals( expected, rows, mdx );
      } ) );
    }
    if ( UPDATE ) {
      Files.writeString( GOLDEN, Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString( golden ) + "\n" );
    }
    return tests;
  }
}
