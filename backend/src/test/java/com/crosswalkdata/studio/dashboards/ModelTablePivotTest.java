/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.pdf.PdfPTable;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.PivotLayout;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.render.TableRenderer;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-798: a model chart shown as a table gets its widget's trend and data bars in the PDF, laid out as on screen. */
class ModelTablePivotTest {
  private static JsonNode json( String s ) {
    return Json.parse( s.replace( '\'', '"' ) );
  }

  /** Sales by region (x) and month (colour), flat, as the model query returns them: dimensions in the spec's order. */
  private static TableData flat() {
    TableData t = new TableData();
    t.headers.addAll( List.of( "Month", "Region", "Sales" ) );
    t.numeric.addAll( List.of( false, false, true ) );
    t.labelColumns = 2;
    t.view = "table";
    Object[][] rows = { { "Jan", "East", 10d }, { "Jan", "West", 40d }, { "Feb", "East", 20d }, { "Feb", "West", 30d }, { "Mar", "East", 30d } };
    for ( Object[] r : rows ) {
      t.addRow( TableData.RowKind.DATA, List.of( (String) r[ 0 ], (String) r[ 1 ], String.valueOf( r[ 2 ] ) ), new ArrayList<>( List.of( r[ 0 ], r[ 1 ], r[ 2 ] ) ) );
    }
    return t;
  }

  private static final JsonNode SPEC = json( "{'dimensions':[{'column':'MONTH'},{'column':'REGION'}],'encoding':{'x':'REGION','color':'MONTH'}}" );

  @Test
  void onlyAWidgetWithTableExtrasGetsTheLayout() {
    assertTrue( ModelTablePivot.wanted( json( "{'tableExtras':{'trend':'line'}}" ) ) );
    assertTrue( ModelTablePivot.wanted( json( "{'tableExtras':{'bars':'bar-blue'}}" ) ) );
    assertFalse( ModelTablePivot.wanted( json( "{'tableExtras':{'bars':'bar-pink'}}" ) ) );
    assertFalse( ModelTablePivot.wanted( json( "{}" ) ) );
  }

  @Test
  void xOnRowsColourAcrossAsTheScreenReshapesIt() {
    PivotLayout p = ModelTablePivot.layout( flat(), SPEC, json( "{'tableExtras':{'trend':'line','bars':'bar-green'}}" ) );
    assertEquals( List.of( "Region" ), p.labels );
    assertEquals( List.of( "Jan", "Feb", "Mar" ), p.heads.get( 0 ).stream().map( h -> h.caption ).toList() );
    assertNull( p.measures ); // one measure under the months
    assertEquals( 2, p.rows.size() );
    assertEquals( List.of( "East" ), p.rows.get( 0 ).labels );
    assertEquals( List.of( 10d, 20d, 30d ), p.rows.get( 0 ).cells.stream().map( c -> c.value ).toList() );
    // West has no March: an empty cell
    assertNull( p.rows.get( 1 ).cells.get( 2 ).value );
    // the trend runs across the months; bars are scaled per column, as on screen
    assertEquals( "line", p.trend );
    assertEquals( List.of( 0, 1, 2 ), p.trendColumns() );
    assertEquals( "#a8dbb5", p.rows.get( 1 ).cells.get( 0 ).bar );
    assertEquals( 100d, p.rows.get( 1 ).cells.get( 0 ).pct );
    assertEquals( 25d, p.rows.get( 0 ).cells.get( 0 ).pct );
  }

  @Test
  void thePdfTableHasTheTrendColumn() {
    TableData t = flat();
    t.pivot = ModelTablePivot.layout( t, SPEC, json( "{'tableExtras':{'trend':'bar'}}" ) );
    PdfPTable table = TableRenderer.table( t, 50, 7 );
    // Region, three months, Trend
    assertEquals( 5, table.getNumberOfColumns() );
  }

  @Test
  void withoutAColourEachMeasureIsAColumnAndThereIsNoTrend() {
    TableData t = flat();
    PivotLayout p = ModelTablePivot.layout( t, json( "{'dimensions':[{'column':'MONTH'},{'column':'REGION'}],'encoding':{'x':'MONTH'}}" ),
      json( "{'tableExtras':{'trend':'line'}}" ) );
    assertEquals( List.of( "Month", "Region" ), p.labels );
    assertEquals( List.of( "Sales" ), p.measures );
    assertEquals( List.of(), p.trendColumns() );
  }
}
