/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import org.pentaho.studio.render.PdfText;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.render.TableRenderer;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * A KPI tile in the dashboard PDF (CWBA-139), from the query the browser saved in the dashboard's exec snapshot: rows of
 * [period label,] value[, comparison value], oldest first, for every period with data. Mirrors kpiResult in the frontend (kpi.ts), so the tile
 * reads the same on screen and on paper.
 */
public final class KpiTile {

  static final Color GOOD = new Color( 0x1a, 0x7f, 0x37 );
  static final Color WARN = new Color( 0xb4, 0x53, 0x09 );
  static final Color BAD = new Color( 0xc6, 0x28, 0x28 );
  private static final Color TILE_BG = new Color( 0xf7, 0xf8, 0xfb );
  private static final Color SPARK = new Color( 0x2f, 0x6f, 0xde );
  /** Periods in the sparkline, as SPARK_POINTS in kpi.ts. */
  static final int SPARK_POINTS = 12;

  /** What the tile shows. */
  public static final class Result {
    public Double value;
    public String formatted = "—";
    public String period;
    public Double compare;
    public String compareFormatted;
    public String compareLabel;
    public Double delta;
    public Double deltaPct;
    /** good, warn, bad or null. */
    public String status;
    public final List<Double> spark = new ArrayList<>();
  }

  private KpiTile() {
  }

  /** Value, comparison, change, status and sparkline from the query rows and the widget's kpi settings. */
  public static Result compute( TableData t, JsonNode kpi ) {
    Result r = new Result();
    List<TableData.Row> rows = new ArrayList<>();
    for ( TableData.Row row : t.rows ) {
      if ( row.kind == TableData.RowKind.DATA ) {
        rows.add( row );
      }
    }
    int vc = t.labelColumns;
    if ( vc >= t.headers.size() ) {
      return r;
    }
    // The query has every period with data; a trailing one with only a year-earlier value isn't the latest period.
    int end = rows.size();
    while ( end > 0 && number( rows.get( end - 1 ), vc ) == null ) {
      end--;
    }
    rows = rows.subList( Math.max( 0, end - SPARK_POINTS ), end );
    if ( rows.isEmpty() ) {
      return r;
    }
    TableData.Row last = rows.get( rows.size() - 1 );
    r.value = number( last, vc );
    if ( r.value != null ) {
      String f = vc < last.cells.size() ? last.cells.get( vc ) : null;
      r.formatted = f == null || f.isEmpty() ? fmt( r.value ) : f;
    }
    boolean timed = !kpi.path( "compareLevel" ).asText( "" ).isEmpty();
    if ( timed && vc > 0 ) {
      r.period = last.cells.get( vc - 1 );
    }
    String compare = kpi.path( "compare" ).asText( "none" );
    if ( "target".equals( compare ) && kpi.path( "target" ).isNumber() ) {
      r.compare = kpi.path( "target" ).asDouble();
      r.compareFormatted = fmt( r.compare );
      r.compareLabel = "target";
    } else if ( ( "previous".equals( compare ) || "yearAgo".equals( compare ) ) && t.headers.size() > vc + 1 ) {
      r.compare = number( last, vc + 1 );
      if ( r.compare != null ) {
        String f = vc + 1 < last.cells.size() ? last.cells.get( vc + 1 ) : null;
        r.compareFormatted = f == null || f.isEmpty() ? fmt( r.compare ) : f;
        // a dashboard-period tile names its comparison window ("same period last year")
        String named = kpi.path( "compareLabel" ).asText( "" );
        r.compareLabel = !named.isEmpty() ? named : "previous".equals( compare ) ? "previous period" : "a year earlier";
      }
    }
    if ( r.value != null && r.compare != null ) {
      r.delta = r.value - r.compare;
      r.deltaPct = r.compare != 0 ? r.delta / Math.abs( r.compare ) * 100 : null;
    }
    r.status = status( r.deltaPct, kpi );
    if ( kpi.path( "sparkline" ).asBoolean( false ) ) {
      for ( TableData.Row row : rows ) {
        Double v = number( row, vc );
        if ( v != null ) {
          r.spark.add( v );
        }
      }
    }
    return r;
  }

  /** good / warn / bad from the % change, flipped when lower is better; null without thresholds or a comparison. */
  static String status( Double deltaPct, JsonNode kpi ) {
    JsonNode th = kpi.path( "thresholds" );
    if ( deltaPct == null || !th.path( "good" ).isNumber() || !th.path( "warn" ).isNumber() ) {
      return null;
    }
    double change = kpi.path( "higherIsBetter" ).asBoolean( true ) ? deltaPct : -deltaPct;
    if ( change >= th.path( "good" ).asDouble() ) {
      return "good";
    }
    return change >= th.path( "warn" ).asDouble() ? "warn" : "bad";
  }

  /** The tile as a one-cell table, `width` points wide. */
  public static PdfPTable render( TableData t, JsonNode kpi, float width ) {
    Result r = compute( t, kpi );
    String caption = kpi.path( "label" ).asText( "" );
    if ( caption.isEmpty() && t.labelColumns < t.headers.size() ) {
      caption = t.headers.get( t.labelColumns );
    }
    Color tone = color( r.status );
    Font label = FontFactory.getFont( FontFactory.HELVETICA_BOLD, 7, Font.NORMAL, TableRenderer.SOFT );
    Font big = FontFactory.getFont( FontFactory.HELVETICA_BOLD, 20, Font.NORMAL, TableRenderer.INK );
    Font delta = FontFactory.getFont( FontFactory.HELVETICA, 8, Font.NORMAL, tone == null ? TableRenderer.SOFT : tone );
    Font soft = FontFactory.getFont( FontFactory.HELVETICA, 8, Font.NORMAL, TableRenderer.SOFT );

    PdfPCell tile = new PdfPCell();
    tile.setBorder( Rectangle.BOX );
    tile.setBorderColor( TableRenderer.LINE );
    if ( tone != null ) {
      tile.setBorderWidthLeft( 3 );
      tile.setBorderColorLeft( tone );
    }
    tile.setBackgroundColor( TILE_BG );
    tile.setPadding( 8 );
    tile.addElement( PdfText.paragraph( caption.toUpperCase() + ( r.period == null ? "" : " · " + r.period ), label ) );
    tile.addElement( PdfText.paragraph( r.formatted, big ) );
    if ( r.compare != null ) {
      Paragraph p = new Paragraph();
      p.add( PdfText.phrase( deltaText( r ), delta ) );
      p.add( PdfText.phrase( " vs " + r.compareLabel + " (" + r.compareFormatted + ")", soft ) );
      tile.addElement( p );
    }
    if ( r.spark.size() > 1 ) {
      try {
        Image img = Image.getInstance( sparkline( r.spark, tone == null ? SPARK : tone ) );
        img.scaleToFit( Math.max( 40, width - 20 ), 24 );
        img.setAlignment( Element.ALIGN_LEFT );
        tile.addElement( img );
      } catch ( Exception e ) {
        // a missing sparkline shouldn't lose the tile
      }
    }
    PdfPTable table = new PdfPTable( 1 );
    table.setWidthPercentage( 100 );
    table.addCell( tile );
    return table;
  }

  /**
   * "+12.3% (+1,234)": the browser's text without its arrow, since the PDF's built-in Helvetica has no ▲/▼ glyphs.
   * The sign and the status colour carry the direction.
   */
  static String deltaText( Result r ) {
    if ( r.delta == null ) {
      return "";
    }
    String abs = ( r.delta > 0 ? "+" : "" ) + fmt( r.delta );
    if ( r.deltaPct == null ) {
      return abs;
    }
    String pct = ( r.deltaPct > 0 ? "+" : "" ) + new DecimalFormat( "#,##0.#" ).format( r.deltaPct ) + "%";
    return pct + " (" + abs + ")";
  }

  static Color color( String status ) {
    if ( status == null ) {
      return null;
    }
    switch ( status ) {
      case "good":
        return GOOD;
      case "warn":
        return WARN;
      default:
        return BAD;
    }
  }

  /** A small line image of the values, oldest left. */
  static byte[] sparkline( List<Double> values, Color color ) throws java.io.IOException {
    int w = 400;
    int h = 48;
    BufferedImage img = new BufferedImage( w, h, BufferedImage.TYPE_INT_ARGB );
    Graphics2D g = img.createGraphics();
    g.setRenderingHint( RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON );
    g.setColor( color );
    g.setStroke( new BasicStroke( 3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND ) );
    double min = values.stream().mapToDouble( Double::doubleValue ).min().orElse( 0 );
    double max = values.stream().mapToDouble( Double::doubleValue ).max().orElse( 1 );
    double span = max - min == 0 ? 1 : max - min;
    int[] xs = new int[ values.size() ];
    int[] ys = new int[ values.size() ];
    for ( int i = 0; i < values.size(); i++ ) {
      xs[ i ] = 3 + (int) Math.round( i * ( w - 6.0 ) / ( values.size() - 1 ) );
      ys[ i ] = h - 3 - (int) Math.round( ( values.get( i ) - min ) / span * ( h - 6 ) );
    }
    g.drawPolyline( xs, ys, values.size() );
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write( img, "png", out );
    return out.toByteArray();
  }

  private static Double number( TableData.Row row, int col ) {
    Object v = col < row.raw.size() ? row.raw.get( col ) : null;
    return v instanceof Number && Double.isFinite( ( (Number) v ).doubleValue() ) ? ( (Number) v ).doubleValue() : null;
  }

  /** As fmtNumber in kpi.ts: up to 2 decimals for small numbers, whole numbers from 100 up. */
  private static String fmt( double v ) {
    return new DecimalFormat( Math.abs( v ) >= 100 ? "#,##0" : "#,##0.##" ).format( v );
  }
}
