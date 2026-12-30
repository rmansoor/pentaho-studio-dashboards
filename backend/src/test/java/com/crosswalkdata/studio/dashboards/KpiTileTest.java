/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.Document;
import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.PdfWriter;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KpiTileTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  /** The table the server gets for the KPI query: month label, value, value a year earlier. */
  private static TableData monthly( Object[][] rows ) {
    TableData t = new TableData();
    t.labelColumns = 1;
    t.headers.addAll( List.of( "Months", "Sales", "Compared with" ) );
    t.numeric.addAll( List.of( false, true, true ) );
    for ( Object[] r : rows ) {
      t.addRow( TableData.RowKind.DATA,
        Arrays.asList( (String) r[ 0 ], r[ 1 ] == null ? "" : String.format( "%,.0f", (Double) r[ 1 ] ), r[ 2 ] == null ? "" : String.format( "%,.0f", (Double) r[ 2 ] ) ),
        Arrays.asList( r[ 0 ], r[ 1 ], r[ 2 ] ) );
    }
    return t;
  }

  private static final JsonNode YOY = Json.parse( "{\"measure\":\"[Measures].[Sales]\",\"compareLevel\":\"[Time].[Months]\",\"compare\":\"yearAgo\","
    + "\"sparkline\":true,\"thresholds\":{\"good\":0,\"warn\":-5}}" );

  @Test
  void latestPeriodComparedWithAYearEarlierMatchesTheBrowser() {
    // same rows as kpi.test.ts: Mar 80/60, Apr 90/100, May 110/100
    KpiTile.Result r = KpiTile.compute( monthly( new Object[][] { { "Mar", 80d, 60d }, { "Apr", 90d, 100d }, { "May", 110d, 100d } } ), YOY );
    assertEquals( 110d, r.value );
    assertEquals( "110", r.formatted );
    assertEquals( "May", r.period );
    assertEquals( 100d, r.compare );
    assertEquals( "a year earlier", r.compareLabel );
    assertEquals( 10d, r.delta );
    assertEquals( 10d, r.deltaPct, 1e-9 );
    assertEquals( "good", r.status );
    assertEquals( List.of( 80d, 90d, 110d ), r.spark );
    assertEquals( "+10% (+10)", KpiTile.deltaText( r ) );
  }

  @Test
  void skipsATrailingPeriodWithoutItsOwnValueAndKeepsTheLastSparkPoints() {
    // same rows as kpi.test.ts: p0..p19 = 0..19, then a period with only a year-earlier value
    Object[][] rows = new Object[ 21 ][];
    for ( int i = 0; i < 20; i++ ) {
      rows[ i ] = new Object[] { "p" + i, (double) i, null };
    }
    rows[ 20 ] = new Object[] { "next", null, 7d };
    KpiTile.Result r = KpiTile.compute( monthly( rows ), YOY );
    assertEquals( "p19", r.period );
    assertEquals( 19d, r.value );
    assertEquals( KpiTile.SPARK_POINTS, r.spark.size() );
    assertEquals( 8d, r.spark.get( 0 ) );
  }

  @Test
  void targetAndLowerIsBetter() {
    JsonNode kpi = Json.parse( "{\"measure\":\"m\",\"compareLevel\":\"[Time].[Months]\",\"compare\":\"target\",\"target\":100,"
      + "\"thresholds\":{\"good\":0,\"warn\":-5},\"higherIsBetter\":false}" );
    KpiTile.Result r = KpiTile.compute( monthly( new Object[][] { { "May", 110d, null } } ), kpi );
    assertEquals( "target", r.compareLabel );
    assertEquals( "bad", r.status );
    assertTrue( r.spark.isEmpty() );
  }

  @Test
  void noComparisonWithoutEarlierDataAndNoStatusWithoutThresholds() {
    JsonNode kpi = Json.parse( "{\"measure\":\"m\",\"compareLevel\":\"[Time].[Months]\",\"compare\":\"yearAgo\"}" );
    KpiTile.Result r = KpiTile.compute( monthly( new Object[][] { { "Jan", 5d, null } } ), kpi );
    assertEquals( 5d, r.value );
    assertNull( r.compare );
    assertNull( r.delta );
    assertNull( r.status );
  }

  @Test
  void gradesTheChange() {
    JsonNode k = Json.parse( "{\"thresholds\":{\"good\":5,\"warn\":-5}}" );
    assertEquals( "good", KpiTile.status( 10d, k ) );
    assertEquals( "warn", KpiTile.status( 0d, k ) );
    assertEquals( "bad", KpiTile.status( -10d, k ) );
    assertNull( KpiTile.status( null, k ) );
  }

  @Test
  void aTotalWithoutATimeLevel() {
    TableData t = new TableData();
    t.labelColumns = 0;
    t.headers.add( "Quantity" );
    t.numeric.add( true );
    t.addRow( TableData.RowKind.DATA, List.of( "105,331" ), List.of( 105331d ) );
    KpiTile.Result r = KpiTile.compute( t, Json.parse( "{\"measure\":\"m\",\"compare\":\"target\",\"target\":100000}" ) );
    assertEquals( "105,331", r.formatted );
    assertNull( r.period );
    assertEquals( 5.331, r.deltaPct, 1e-9 );
  }

  @Test
  void rendersIntoAPdf() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Document doc = new Document( PageSize.A4 );
    PdfWriter.getInstance( doc, out );
    doc.open();
    Object[][] months = new Object[ 12 ][];
    for ( int i = 0; i < 12; i++ ) {
      months[ i ] = new Object[] { "M" + ( i + 1 ), 1000d + 80 * i + ( i % 3 ) * 120, 950d + 60 * i };
    }
    doc.add( KpiTile.render( monthly( months ), YOY, 260 ) );
    doc.add( KpiTile.render( monthly( new Object[][] { { "May", 80d, 100d } } ), YOY, 260 ) );
    doc.close();
    byte[] pdf = out.toByteArray();
    assertTrue( new String( pdf, 0, 5 ).startsWith( "%PDF" ) );
    String file = System.getProperty( "kpi.pdf.out" );
    if ( file != null ) {
      try ( FileOutputStream f = new FileOutputStream( file ) ) {
        f.write( pdf );
      }
    }
  }
}
