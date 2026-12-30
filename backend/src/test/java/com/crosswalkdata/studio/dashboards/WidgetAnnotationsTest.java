/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-167: a widget's annotations are read safely and drawn over it in the PDF. */
class WidgetAnnotationsTest {
  static {
    System.setProperty( "java.awt.headless", "true" );
  }

  @Test
  void readsKnownMarksAndKeepsThemInsideTheWidget() {
    List<WidgetAnnotations.Mark> marks = WidgetAnnotations.read( Json.parse( "["
      + "{\"id\":\"1\",\"kind\":\"arrow\",\"x\":-1,\"y\":0.5,\"x2\":2,\"y2\":0.25,\"color\":\"#0072b2\"},"
      + "{\"id\":\"2\",\"kind\":\"highlight\",\"x\":0.1,\"y\":0.1,\"w\":0.3,\"h\":0.4,\"color\":\"red; evil\"},"
      + "{\"id\":\"3\",\"kind\":\"script\",\"x\":0,\"y\":0},"
      + "{\"id\":\"4\",\"kind\":\"callout\",\"x\":0.5,\"y\":0.5,\"text\":\"" + "n".repeat( 400 ) + "\"}]" ) );
    assertEquals( 3, marks.size() );
    assertEquals( 0f, marks.get( 0 ).x() );
    assertEquals( 1f, marks.get( 0 ).x2() );
    assertEquals( new Color( 0x00, 0x72, 0xb2 ), marks.get( 0 ).color() );
    assertEquals( WidgetAnnotations.DEFAULT, marks.get( 1 ).color() );
    assertEquals( 280, marks.get( 2 ).text().length() );
    assertNull( WidgetAnnotations.of( Json.parse( "{\"id\":\"w\"}" ), 6 ) );
    assertEquals( 0, WidgetAnnotations.read( Json.parse( "{\"kind\":\"arrow\"}" ) ).size() );
  }

  @Test
  void thePdfShowsTheCalloutText() throws Exception {
    ObjectNode dash = (ObjectNode) Json.parse( "{\"kind\":\"dashboard\",\"title\":\"Story\",\"rowHeight\":40,\"parameters\":[],"
      + "\"widgets\":[{\"id\":\"a\",\"type\":\"analysis\",\"title\":\"By territory\",\"showTitle\":true,\"x\":0,\"y\":0,\"w\":12,\"h\":6,\"path\":\"/a.xview\"}]}" );
    ArrayNode marks = (ArrayNode) Json.parse( "[{\"id\":\"1\",\"kind\":\"callout\",\"x\":0.6,\"y\":0.2,\"x2\":0.3,\"y2\":0.5,\"text\":\"Record quarter\"},"
      + "{\"id\":\"2\",\"kind\":\"highlight\",\"x\":0.1,\"y\":0.1,\"w\":0.3,\"h\":0.4},{\"id\":\"3\",\"kind\":\"arrow\",\"x\":0.9,\"y\":0.9,\"x2\":0.7,\"y2\":0.6}]" );
    ( (ObjectNode) dash.get( "widgets" ).get( 0 ) ).set( "annotations", marks );
    DashboardRenderer.TableSource stub = ( file, params ) -> {
      TableData t = DashboardRendererTest.table();
      t.view = "column";
      return t;
    };
    DashboardRenderer r = new DashboardRenderer( stub, path -> Json.parse( "{\"kind\":\"analysis\",\"exec\":{\"mdx\":\"live\"}}" ) );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), out );
    String page = new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( out.toByteArray() ) ).getTextFromPage( 1 );
    assertTrue( page.contains( "Record quarter" ), page );
    // the same dashboard without annotations has no such text
    ( (ObjectNode) dash.get( "widgets" ).get( 0 ) ).remove( "annotations" );
    ByteArrayOutputStream plain = new ByteArrayOutputStream();
    r.pdf( dash, StudioParams.none(), plain );
    assertTrue( !new com.lowagie.text.pdf.parser.PdfTextExtractor( new com.lowagie.text.pdf.PdfReader( plain.toByteArray() ) ).getTextFromPage( 1 ).contains( "Record quarter" ) );
  }
}
