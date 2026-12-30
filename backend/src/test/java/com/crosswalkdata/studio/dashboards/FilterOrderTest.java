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
import org.olap4j.Cell;
import org.olap4j.CellSet;
import org.olap4j.CellSetAxis;
import org.olap4j.OlapConnection;
import org.olap4j.OlapStatement;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-409: filters give the same rows in whatever order they were added, and rankings see the other filters. The golden
 * file's cases on the lab cubes run here on the server's own Mondrian, over the facts below, with their filters in every
 * order. Each must show the rows and the total the case names, which come from the facts and not from a query.
 * InlineCubeGoldenTest and inlineCubeGolden.test.ts check that both builders make these same queries.
 */
class FilterOrderTest {
  private static final String DB = "jdbc:hsqldb:mem:filters";
  private static Connection db;
  private static URLClassLoader mondrian;
  private static ClassLoader before;
  static OlapConnection olap;

  @BeforeAll
  static void start() throws Exception {
    db = DriverManager.getConnection( DB, "sa", "" );
    try ( Statement s = db.createStatement() ) {
      for ( String sql : new String[] { "create table M (MID int, T varchar(20), C varchar(20))", "create table P (PID int, L varchar(20), H varchar(20))", "create table D (TID int, YY int, MM int)",
        "create table F (MID int, PID int, TID int, AMT double, COST double)",
        "insert into M values (1,'EMEA','France'),(2,'EMEA','Spain'),(3,'EMEA','Italy'),(4,'NA','USA'),(5,'NA','Canada')",
        "insert into P values (1,'Cars','Shop'),(2,'Planes','Web'),(3,'Ships','Agent')", "insert into D values (1,2003,1),(2,2003,2),(3,2004,1),(4,2004,2)",
        "insert into F values (1,1,1,150,100),(1,1,2,1000,900),(1,2,3,300,150),(2,1,1,80,70),(2,3,3,20,10),(3,1,3,500,100),"
          + "(4,1,1,700,600),(4,2,3,10,5),(4,3,3,90,30),(5,1,1,40,39),(5,1,3,60,30),(5,3,4,200,190)" } ) {
        s.execute( sql );
      }
    }
    File[] jars = new File( System.getProperty( "pentaho.lib" ) ).listFiles( f -> f.getName().endsWith( ".jar" ) );
    assertTrue( jars != null && jars.length > 0, "no jars in pentaho.lib" );
    List<URL> urls = new ArrayList<>();
    for ( File j : jars ) {
      urls.add( j.toURI().toURL() );
    }
    before = Thread.currentThread().getContextClassLoader();
    mondrian = new URLClassLoader( urls.toArray( new URL[0] ), FilterOrderTest.class.getClassLoader() );
    Thread.currentThread().setContextClassLoader( mondrian );
    Driver driver = (Driver) Class.forName( "mondrian.olap4j.MondrianOlap4jDriver", true, mondrian ).getDeclaredConstructor().newInstance();
    olap = driver.connect( "jdbc:mondrian:Jdbc=" + DB + ";JdbcUser=sa;JdbcPassword=;Catalog=" + new File( "src/test/resources/filter-lab.xml" ).toURI() + ";", new Properties() )
      .unwrap( OlapConnection.class );
  }

  @AfterAll
  static void stop() throws Exception {
    Thread.currentThread().setContextClassLoader( before );
    if ( olap != null ) {
      olap.close();
    }
    try ( Statement s = db.createStatement() ) {
      // another test may make its own database by this name
      s.execute( "SHUTDOWN" );
    }
    db.close();
    if ( mondrian != null ) {
      mondrian.close();
    }
  }

  @TestFactory
  List<DynamicTest> filtersInEveryOrderShowTheSameRows() throws Exception {
    JsonNode golden = InlineCubeGoldenTest.golden();
    List<DynamicTest> tests = new ArrayList<>();
    for ( JsonNode c : golden.path( "cases" ) ) {
      if ( !c.has( "shows" ) ) {
        continue;
      }
      List<JsonNode> filters = new ArrayList<>();
      c.path( "dashboard" ).path( "widgets" ).path( 0 ).path( "query" ).path( "spec" ).path( "filters" ).forEach( filters::add );
      for ( List<JsonNode> order : orders( filters ) ) {
        StringBuilder name = new StringBuilder( c.path( "name" ).asText() );
        order.forEach( f -> name.append( " | " ).append( f.path( "kind" ).asText() ) );
        tests.add( DynamicTest.dynamicTest( name.toString(), () -> {
          JsonNode dash = c.path( "dashboard" ).deepCopy();
          ArrayNode put = ( (ObjectNode) dash.path( "widgets" ).path( 0 ).path( "query" ).path( "spec" ) ).putArray( "filters" );
          order.forEach( put::add );
          JsonNode exec = InlineCubeGoldenTest.server( InlineCubeGoldenTest.meta( golden, c ), dash, "w1" );
          assertEquals( text( c.path( "shows" ) ), run( period( c, exec.path( "mdx" ).asText() ) ), exec.path( "mdx" ).asText() );
          if ( c.has( "total" ) ) {
            assertEquals( "[" + text( c.path( "total" ) ) + "]", run( period( c, exec.path( "totalsMdx" ).asText() ) ), exec.path( "totalsMdx" ).asText() );
          }
        } ) );
      }
    }
    assertTrue( tests.size() >= 30, tests.size() + " runs" );
    return tests;
  }

  /** The query as a run sends it: the dashboard period's marker filled in (PeriodRun.apply). */
  private static String period( JsonNode c, String mdx ) {
    return c.has( "period" ) ? mdx.replaceAll( "/\\*@p:period\\*/.*?/\\*@/p\\*/", java.util.regex.Matcher.quoteReplacement( c.path( "period" ).asText() ) ) : mdx;
  }

  private static List<List<JsonNode>> orders( List<JsonNode> of ) {
    if ( of.isEmpty() ) {
      return List.of( List.of() );
    }
    List<List<JsonNode>> out = new ArrayList<>();
    for ( int i = 0; i < of.size(); i++ ) {
      List<JsonNode> rest = new ArrayList<>( of );
      JsonNode first = rest.remove( i );
      for ( List<JsonNode> tail : orders( rest ) ) {
        List<JsonNode> one = new ArrayList<>( List.of( first ) );
        one.addAll( tail );
        out.add( one );
      }
    }
    return out;
  }

  private static String text( JsonNode v ) {
    if ( v.isArray() ) {
      List<String> parts = new ArrayList<>();
      v.forEach( x -> parts.add( text( x ) ) );
      return "[" + String.join( ", ", parts ) + "]";
    }
    return v.isNull() ? "-" : v.isNumber() ? number( v.asDouble() ) : v.asText();
  }

  private static String number( double d ) {
    return String.valueOf( Math.round( d * 1e6 ) / 1e6 );
  }

  /** Each row: the innermost member's caption (when there are rows), then its values. */
  private static String run( String mdx ) throws Exception {
    List<String> rows = new ArrayList<>();
    try ( OlapStatement st = olap.createStatement() ) {
      CellSet cs = st.executeOlapQuery( mdx );
      CellSetAxis cols = cs.getAxes().get( 0 );
      CellSetAxis down = cs.getAxes().size() > 1 ? cs.getAxes().get( 1 ) : null;
      for ( int r = 0; r < ( down == null ? 1 : down.getPositionCount() ); r++ ) {
        List<String> row = new ArrayList<>();
        if ( down != null ) {
          List<org.olap4j.metadata.Member> tuple = down.getPositions().get( r ).getMembers();
          row.add( tuple.get( tuple.size() - 1 ).getCaption() );
        }
        for ( int c = 0; c < cols.getPositionCount(); c++ ) {
          Cell cell = down == null ? cs.getCell( c ) : cs.getCell( cols.getPositions().get( c ), down.getPositions().get( r ) );
          assertEquals( false, cell.isError(), cell.getFormattedValue() );
          row.add( cell.isNull() ? "-" : number( ( (Number) cell.getValue() ).doubleValue() ) );
        }
        rows.add( "[" + String.join( ", ", row ) + "]" );
      }
    }
    return "[" + String.join( ", ", rows ) + "]";
  }
}
