/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.ChartExtras;
import org.pentaho.studio.render.PivotLayout;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** CWBA-795: a widget's chart and table extras reach the PDF as the screen draws them. */
class WidgetExtrasTest {
  private static final ObjectMapper M = new ObjectMapper();

  private static JsonNode json( String s ) throws Exception {
    return M.readTree( s.replace( '\'', '"' ) );
  }

  @Test
  void chartExtrasFollowTheScreen() throws Exception {
    JsonNode w = json( "{'chartExtras':{'forecast':{'periods':3,'season':12},'references':["
      + "{'id':'a','label':'Target','value':100},"
      + "{'id':'b','label':'Goal','parameter':'goal','color':'#1fa28a'},"
      + "{'id':'c','label':'Range','value':10,'to':20},"
      + "{'id':'d','label':'Unset','parameter':'missing'}]}}" );
    JsonNode dash = json( "{'events':[{'id':'e1','at':'2026-03','label':'Price change'},{'id':'e2','at':'','label':'No period'}]}" );
    ChartExtras x = WidgetExtras.chart( w, dash, StudioParams.parse( "{\"goal\":[{\"u\":\"250\",\"c\":\"250\"}]}" ) );
    assertEquals( 3, x.forecastPeriods );
    assertEquals( 12, x.season );
    // the parameter's value is the line's; a parameter with no number leaves its line out
    assertEquals( 3, x.references.size() );
    assertEquals( 250, x.references.get( 1 ).value() );
    assertEquals( new Color( 0x1F, 0xA2, 0x8A ), x.references.get( 1 ).color() );
    assertEquals( 20d, x.references.get( 2 ).to() );
    assertEquals( 1, x.events.size() );
    assertEquals( "2026-03", x.events.get( 0 ).at() );
  }

  @Test
  void eventsCanBeHiddenAndNothingMeansNoExtras() throws Exception {
    JsonNode dash = json( "{'events':[{'id':'e1','at':'2026-03','label':'Price change'}]}" );
    assertNull( WidgetExtras.chart( json( "{'chartExtras':{'events':false}}" ), dash, StudioParams.none() ) );
    assertNull( WidgetExtras.chart( json( "{}" ), json( "{}" ), StudioParams.none() ) );
    assertEquals( 1, WidgetExtras.chart( json( "{}" ), dash, StudioParams.none() ).events.size() );
  }

  @Test
  void dataBarsGoOnEveryMeasureOfACopy() throws Exception {
    JsonNode file = json( "{'kind':'analysis','measures':[{'id':'s'},{'id':'u','conditional':'scale-gyr'}]}" );
    JsonNode barred = WidgetExtras.withBars( file, json( "{'tableExtras':{'bars':'bar-green'}}" ) );
    assertEquals( "bar-green", barred.path( "measures" ).path( 0 ).path( "conditional" ).asText() );
    assertEquals( "bar-green", barred.path( "measures" ).path( 1 ).path( "conditional" ).asText() );
    assertEquals( "scale-gyr", file.path( "measures" ).path( 1 ).path( "conditional" ).asText() );
    assertSame( file, WidgetExtras.withBars( file, json( "{'tableExtras':{'bars':'bar-pink'}}" ) ) );
    assertSame( file, WidgetExtras.withBars( file, json( "{}" ) ) );
  }

  @Test
  void theTrendIsSetOnTheTablesLayout() throws Exception {
    TableData t = new TableData();
    t.pivot = new PivotLayout();
    WidgetExtras.trend( t, json( "{'tableExtras':{'trend':'bar'}}" ) );
    assertEquals( "bar", t.pivot.trend );
    TableData plain = new TableData();
    plain.pivot = new PivotLayout();
    WidgetExtras.trend( plain, json( "{'tableExtras':{'trend':'pie'}}" ) );
    assertNull( plain.pivot.trend );
  }
}
