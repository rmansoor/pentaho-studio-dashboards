/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** CWBA-411: a PDF's KPI tiles add up sums and counts only; a tile whose total isn't known shows a dash. */
class KpiTilesTest {
  private static final String DASH = "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"T\",\"rowHeight\":40,\"parameters\":[],"
    + "\"pages\":[{\"id\":\"p1\",\"title\":\"P\",\"layouts\":{\"lg\":[{\"i\":\"k\",\"x\":0,\"y\":0,\"w\":12,\"h\":4}]}}],"
    + "\"widgets\":[{\"id\":\"k\",\"type\":\"kpi\",\"title\":\"\",\"showTitle\":false,\"path\":\"/a.xview\"}]}";
  private static final String FILE = "{\"kind\":\"analysis\",\"title\":\"A\",\"catalog\":\"c\",\"cube\":\"Sales\",\"rows\":[],\"measures\":["
    + "{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Amount]\"},{\"id\":\"m2\",\"kind\":\"base\",\"base\":\"[Measures].[Average]\"},{\"id\":\"m3\",\"kind\":\"base\",\"base\":\"[Measures].[Buyers]\"}]}";
  private static final String CUBE = "{\"measures\":[{\"uniqueName\":\"[Measures].[Amount]\",\"aggregator\":\"SUM\"},{\"uniqueName\":\"[Measures].[Average]\",\"aggregator\":\"AVG\"},"
    + "{\"uniqueName\":\"[Measures].[Buyers]\",\"aggregator\":\"UNKNOWN\"}],\"dimensions\":[]}";

  private static TableData table( String amountKey, double[]... rows ) {
    TableData t = new TableData();
    t.headers.addAll( List.of( "Territory", "AMT", "AVERAGE", "BUYERS", "CHANGE" ) );
    t.keys.add( null );
    t.keys.addAll( List.of( amountKey, "[Measures].[Average]", "[Measures].[Buyers]", "delta:[Measures].[Amount]" ) );
    t.numeric.addAll( List.of( false, true, true, true, true ) );
    t.labelColumns = 1;
    for ( double[] r : rows ) {
      t.addRow( TableData.RowKind.DATA, List.of( "x", "" + (int) r[0], "" + (int) r[1], "" + (int) r[2], "" + (int) r[3] ), List.of( "x", r[0], r[1], r[2], r[3] ) );
    }
    return t;
  }

  /** The tiles' values, in order. */
  private static String tiles( TableData t, boolean cubeReadable ) throws Exception {
    BuilderResource.Cubes cubes = new BuilderResource.Cubes() {
      @Override
      public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
        if ( !cubeReadable ) {
          throw new PluginQueries.Failure( 403, "no" );
        }
        return Json.parse( CUBE );
      }

      @Override
      public JsonNode run( String catalog, String mdx ) {
        throw new AssertionError( "nothing to run" );
      }
    };
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    new DashboardRenderer( ( file, p ) -> t, path -> Json.parse( FILE ), src -> null, new BuilderResourceTest.FakeReports(), cubes ).pdf( Json.parse( DASH ), StudioParams.none(), out );
    String page = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    StringBuilder values = new StringBuilder();
    for ( String h : List.of( "AMT", "AVERAGE", "BUYERS", "CHANGE" ) ) {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile( h + "\\s+(\\S+)" ).matcher( page );
      values.append( values.length() == 0 ? "" : " " ).append( m.find() ? m.group( 1 ) : "?" );
    }
    return values.toString();
  }

  @Test
  void addsUpSumsOnly() throws Exception {
    assertEquals( "30 — — —", tiles( table( "[Measures].[Amount]", new double[] { 10, 4, 3, 5 }, new double[] { 20, 6, 3, 7 } ), true ) );
  }

  @Test
  void aSumLimitedToTheDashboardPeriodStillAddsUp() throws Exception {
    assertEquals( "30 — — —", tiles( table( "[Measures].[__m1]", new double[] { 10, 4, 3, 5 }, new double[] { 20, 6, 3, 7 } ), true ) );
  }

  @Test
  void oneRowIsShownAsItIs() throws Exception {
    assertEquals( "10 4 3 5", tiles( table( "[Measures].[Amount]", new double[] { 10, 4, 3, 5 } ), true ) );
  }

  @Test
  void theCubesTotalWins() throws Exception {
    TableData t = table( "[Measures].[Amount]", new double[] { 10, 4, 3, 5 }, new double[] { 20, 6, 3, 7 } );
    t.addRow( TableData.RowKind.TOTAL, List.of( "Grand total", "31", "5", "4", "" ), List.of( "", 31.0, 5.0, 4.0, "" ) );
    assertEquals( "31 5 4 —", tiles( t, true ) );
  }

  @Test
  void nothingIsAddedUpWhenTheCubeCantBeReadOrRowsAreMissing() throws Exception {
    TableData t = table( "[Measures].[Amount]", new double[] { 10, 4, 3, 5 }, new double[] { 20, 6, 3, 7 } );
    assertEquals( "— — — —", tiles( t, false ) );
    t.truncated = true;
    assertEquals( "— — — —", tiles( t, true ) );
  }
}
