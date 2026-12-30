/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfGState;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPCellEvent;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.Phrase;
import com.lowagie.text.Font;
import com.lowagie.text.Element;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A widget's annotations (CWBA-167) drawn over its cell in the PDF: arrows, highlights and callouts, placed in
 * fractions of the widget (0–1 from the top left), as the dashboard draws them on screen.
 */
final class WidgetAnnotations implements PdfPCellEvent {

  static final Color DEFAULT = new Color( 0xd9, 0x77, 0x06 );
  private static final Pattern HEX = Pattern.compile( "#[0-9a-fA-F]{6}" );
  private static final int MAX = 50;
  private static final int MAX_TEXT = 280;

  /** One mark, already checked: coordinates kept inside the widget, text cut to a note's length. */
  record Mark( String kind, float x, float y, float x2, float y2, float w, float h, String text, Color color ) {
  }

  private final List<Mark> marks;
  private final float padding;

  private WidgetAnnotations( List<Mark> marks, float padding ) {
    this.marks = marks;
    this.padding = padding;
  }

  /** The cell event for a widget's annotations, or null when it has none. */
  static WidgetAnnotations of( JsonNode widget, float padding ) {
    List<Mark> marks = read( widget.path( "annotations" ) );
    return marks.isEmpty() ? null : new WidgetAnnotations( marks, padding );
  }

  /** The marks a widget's spec holds, skipping any that aren't a known kind; at most 50. */
  static List<Mark> read( JsonNode list ) {
    List<Mark> out = new ArrayList<>();
    if ( !list.isArray() ) {
      return out;
    }
    for ( JsonNode a : list ) {
      String kind = a.path( "kind" ).asText( "" );
      if ( !kind.equals( "arrow" ) && !kind.equals( "highlight" ) && !kind.equals( "callout" ) ) {
        continue;
      }
      String text = a.path( "text" ).asText( "" ).strip();
      if ( text.length() > MAX_TEXT ) {
        text = text.substring( 0, MAX_TEXT );
      }
      String hex = a.path( "color" ).asText( "" );
      Color color = HEX.matcher( hex ).matches() ? Color.decode( hex ) : DEFAULT;
      out.add( new Mark( kind, unit( a, "x", 0 ), unit( a, "y", 0 ), unit( a, "x2", -1 ), unit( a, "y2", -1 ),
        unit( a, "w", 0.2f ), unit( a, "h", 0.2f ), text, color ) );
      if ( out.size() == MAX ) {
        break;
      }
    }
    return out;
  }

  private static float unit( JsonNode a, String key, float otherwise ) {
    JsonNode v = a.path( key );
    if ( !v.isNumber() ) {
      return otherwise;
    }
    return (float) Math.max( 0, Math.min( 1, v.asDouble() ) );
  }

  @Override
  public void cellLayout( PdfPCell cell, Rectangle box, PdfContentByte[] canvases ) {
    PdfContentByte cb = canvases[ PdfPTable.TEXTCANVAS ];
    float left = box.getLeft() + padding;
    float top = box.getTop() - padding;
    float width = box.getWidth() - 2 * padding;
    float height = box.getHeight() - 2 * padding;
    for ( Mark m : marks ) {
      float x = left + m.x() * width;
      float y = top - m.y() * height;
      cb.saveState();
      switch ( m.kind() ) {
        case "highlight" -> {
          float w = Math.min( m.w(), 1 - m.x() ) * width;
          float h = Math.min( m.h(), 1 - m.y() ) * height;
          PdfGState soft = new PdfGState();
          soft.setFillOpacity( 0.18f );
          cb.setGState( soft );
          cb.setColorFill( m.color() );
          cb.rectangle( x, y - h, w, h );
          cb.fill();
          cb.restoreState();
          cb.saveState();
          cb.setColorStroke( m.color() );
          cb.setLineWidth( 1.5f );
          cb.rectangle( x, y - h, w, h );
          cb.stroke();
        }
        case "arrow" -> {
          if ( m.x2() >= 0 && m.y2() >= 0 ) {
            arrow( cb, x, y, left + m.x2() * width, top - m.y2() * height, m.color() );
          }
        }
        default -> callout( cb, m, x, y, left, top, width, height );
      }
      cb.restoreState();
    }
  }

  private static void arrow( PdfContentByte cb, float x1, float y1, float x2, float y2, Color color ) {
    cb.setColorStroke( color );
    cb.setColorFill( color );
    cb.setLineWidth( 2f );
    cb.moveTo( x1, y1 );
    cb.lineTo( x2, y2 );
    cb.stroke();
    double angle = Math.atan2( y2 - y1, x2 - x1 );
    float head = 8;
    cb.moveTo( x2, y2 );
    cb.lineTo( (float) ( x2 - head * Math.cos( angle - Math.PI / 7 ) ), (float) ( y2 - head * Math.sin( angle - Math.PI / 7 ) ) );
    cb.lineTo( (float) ( x2 - head * Math.cos( angle + Math.PI / 7 ) ), (float) ( y2 - head * Math.sin( angle + Math.PI / 7 ) ) );
    cb.closePath();
    cb.fill();
  }

  private static void callout( PdfContentByte cb, Mark m, float x, float y, float left, float top, float width, float height ) {
    if ( m.x2() >= 0 && m.y2() >= 0 ) {
      arrow( cb, x, y, left + m.x2() * width, top - m.y2() * height, m.color() );
    }
    if ( m.text().isEmpty() ) {
      return;
    }
    Font font = new Font( Font.HELVETICA, 8, Font.NORMAL, Color.BLACK );
    float boxWidth = Math.min( 150, Math.max( 40, left + width - x ) );
    // the note's box: white with the mark's colour as its border, as on screen; the text wraps inside it
    ColumnText probe = new ColumnText( null );
    probe.setSimpleColumn( new Phrase( m.text(), font ), 0, 0, boxWidth - 8, 1000, 10, Element.ALIGN_LEFT );
    float textHeight;
    try {
      probe.go( true );
      textHeight = 1000 - probe.getYLine();
    } catch ( Exception e ) {
      textHeight = 12;
    }
    float boxHeight = Math.min( textHeight + 6, Math.max( 14, y - ( top - height ) ) );
    cb.setColorFill( Color.WHITE );
    cb.setColorStroke( m.color() );
    cb.setLineWidth( 1f );
    cb.rectangle( x, y - boxHeight, boxWidth, boxHeight );
    cb.fillStroke();
    ColumnText ct = new ColumnText( cb );
    ct.setSimpleColumn( new Phrase( m.text(), font ), x + 4, y - boxHeight + 2, x + boxWidth - 4, y - 2, 10, Element.ALIGN_LEFT );
    try {
      ct.go();
    } catch ( Exception e ) {
      // a note that can't be laid out is left out, not the page
    }
  }
}
