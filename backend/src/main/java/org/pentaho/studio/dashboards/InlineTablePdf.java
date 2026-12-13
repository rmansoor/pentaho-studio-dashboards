package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPCellEvent;
import com.lowagie.text.pdf.PdfPTable;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.render.TableRenderer;
import org.pentaho.studio.util.Json;

import java.awt.Color;

/**
 * A table built in the dashboard, in its PDF (CWBA-351), as the browser shows it: each column's own style, and each
 * cell's conditional formatting (text colour, background, bold, italic, a data bar behind the value, a trend icon).
 * The layout is {@link TableRenderer#table}'s, so it sits with the dashboard's other tables. Icons are drawn as small
 * triangles: the PDF's built-in fonts have no glyphs for ▲ ► ▼.
 */
final class InlineTablePdf {
  private InlineTablePdf() {
  }

  /** TableRenderer's header background (private there). */
  static final Color HEAD_BG = new Color( 0xE8, 0xEC, 0xFF );
  private static final float ICON = 4.5f;

  static PdfPTable table( InlineTableData t, int maxRows, float size ) {
    int n = Math.max( 1, t.headers.size() );
    Font head = FontFactory.getFont( FontFactory.HELVETICA_BOLD, size, Font.NORMAL, TableRenderer.INK );
    Font soft = FontFactory.getFont( FontFactory.HELVETICA_OBLIQUE, size, Font.NORMAL, TableRenderer.SOFT );
    PdfPTable table = new PdfPTable( n );
    table.setWidthPercentage( 100 );
    table.setHeaderRows( 1 );
    for ( int i = 0; i < n; i++ ) {
      PdfPCell c = TableRenderer.cell( i < t.headers.size() ? t.headers.get( i ) : "", head, HEAD_BG );
      c.setHorizontalAlignment( align( t, i ) );
      table.addCell( c );
    }
    int shown = 0;
    for ( int r = 0; r < t.rows.size(); r++ ) {
      TableData.Row row = t.rows.get( r );
      if ( shown >= maxRows ) {
        break;
      }
      shown++;
      for ( int i = 0; i < n; i++ ) {
        table.addCell( cell( t, r, i, row, size ) );
      }
    }
    int hidden = t.rows.size() - shown;
    if ( hidden > 0 ) {
      PdfPCell more = TableRenderer.cell( "… " + hidden + " more row" + ( hidden == 1 ? "" : "s" ), soft, null );
      more.setColspan( n );
      table.addCell( more );
    }
    return table;
  }

  /** A data cell: the column's style, then the cell's conditional formatting over it (as the browser merges them). */
  static PdfPCell cell( InlineTableData t, int r, int i, TableData.Row row, float size ) {
    JsonNode st = i < t.styles.size() ? t.styles.get( i ) : null;
    InlineTableStyle.Effect fx = t.effects.get( r + ":" + i );
    boolean bold = fx != null && fx.bold() || st != null && st.path( "bold" ).asBoolean( false );
    boolean italic = fx != null && fx.italic() || st != null && st.path( "italic" ).asBoolean( false );
    Color ink = color( fx != null && fx.color() != null ? fx.color() : st == null ? null : Json.text( st, "color", null ), TableRenderer.INK );
    // a data bar takes the place of the background, as on screen
    Color bg = fx != null && fx.barLength() != null ? null
      : color( fx != null && fx.background() != null ? fx.background() : st == null ? null : Json.text( st, "background", null ), null );
    String font = bold && italic ? FontFactory.HELVETICA_BOLDOBLIQUE : bold ? FontFactory.HELVETICA_BOLD : italic ? FontFactory.HELVETICA_OBLIQUE : FontFactory.HELVETICA;
    String text = i < row.cells.size() && row.cells.get( i ) != null ? row.cells.get( i ) : "";
    PdfPCell c = TableRenderer.cell( text, FontFactory.getFont( font, size, Font.NORMAL, ink ), bg );
    c.setHorizontalAlignment( align( t, i ) );
    if ( fx != null && ( fx.barLength() != null || fx.icon() != null ) ) {
      if ( fx.icon() != null ) {
        c.setPaddingLeft( c.getPaddingLeft() + ICON + 2 );
      }
      c.setCellEvent( new Marks( fx.barLength(), color( fx.barColor(), null ), fx.icon(), ink ) );
    }
    return c;
  }

  /** The column's alignment: its own, else right for numbers. */
  static int align( InlineTableData t, int i ) {
    JsonNode st = i < t.styles.size() ? t.styles.get( i ) : null;
    String a = st == null ? "" : Json.text( st, "align", "" );
    if ( "right".equals( a ) ) {
      return Element.ALIGN_RIGHT;
    }
    if ( "center".equals( a ) ) {
      return Element.ALIGN_CENTER;
    }
    if ( "left".equals( a ) ) {
      return Element.ALIGN_LEFT;
    }
    return i < t.numeric.size() && Boolean.TRUE.equals( t.numeric.get( i ) ) ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT;
  }

  static Color color( String c, Color fallback ) {
    int[] rgb = InlineTableStyle.rgb( c );
    return rgb == null ? fallback : new Color( rgb[0], rgb[1], rgb[2] );
  }

  /** Draws a cell's data bar behind its text, and its icon in the left padding. */
  static final class Marks implements PdfPCellEvent {
    final Double bar;
    final Color barColor;
    final String icon;
    final Color iconColor;

    Marks( Double bar, Color barColor, String icon, Color iconColor ) {
      this.bar = bar;
      this.barColor = barColor == null ? new Color( 0x9e, 0xca, 0xe1 ) : barColor;
      this.icon = icon;
      this.iconColor = iconColor;
    }

    @Override
    public void cellLayout( PdfPCell cell, Rectangle pos, PdfContentByte[] canvases ) {
      if ( bar != null ) {
        PdfContentByte bg = canvases[ PdfPTable.BACKGROUNDCANVAS ];
        float w = ( pos.getRight() - pos.getLeft() ) * (float) Math.max( 0, Math.min( 1, bar ) );
        bg.saveState();
        bg.setColorFill( barColor );
        bg.rectangle( pos.getLeft(), pos.getBottom() + 1, w, pos.getHeight() - 2 );
        bg.fill();
        bg.restoreState();
      }
      if ( icon != null ) {
        PdfContentByte cb = canvases[ PdfPTable.TEXTCANVAS ];
        float x = pos.getLeft() + 2.5f;
        float y = pos.getBottom() + pos.getHeight() / 2;
        float h = ICON / 2;
        cb.saveState();
        cb.setColorFill( iconColor );
        switch ( icon ) {
          case "▲":
            cb.moveTo( x, y - h );
            cb.lineTo( x + ICON, y - h );
            cb.lineTo( x + ICON / 2, y + h );
            break;
          case "▼":
            cb.moveTo( x, y + h );
            cb.lineTo( x + ICON, y + h );
            cb.lineTo( x + ICON / 2, y - h );
            break;
          default: // ►
            cb.moveTo( x, y - h );
            cb.lineTo( x, y + h );
            cb.lineTo( x + ICON, y );
            break;
        }
        cb.closePath();
        cb.fill();
        cb.restoreState();
      }
    }
  }
}
