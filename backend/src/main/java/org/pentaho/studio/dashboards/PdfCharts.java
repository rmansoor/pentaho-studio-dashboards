package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lowagie.text.Image;
import com.lowagie.text.pdf.PdfContentByte;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.render.ChartExtras;
import org.pentaho.studio.render.PivotLayout;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;

/**
 * A widget's chart in the dashboard PDF (CWBA-165), drawn by {@link ChartKernel} with the browser's chart code: the
 * widget's rows become the pivot model the browser draws from, with the chart's options, series colours and extras
 * (forecast, references, events), and the SVG it gives is drawn into the PDF by {@link SvgPdf}. Null whenever the
 * chart isn't drawn, and the caller shows the table.
 */
final class PdfCharts {
  private static final Log LOG = LogFactory.getLog( PdfCharts.class );

  /** The chart types the kernel draws: every one the browser has but the table and KPI tiles. */
  static final Set<String> TYPES = Set.of( "column", "stackedColumn", "pctColumn", "bar", "stackedBar", "pctBar", "combo", "waterfall", "line", "area",
    "stackedArea", "radar", "pie", "donut", "treemap", "sunburst", "funnel", "scatter", "bubble", "heatmap", "boxplot", "geomap", "usmap", "regionmap",
    "pointmap", "gauge" );

  private static final float SCREEN = 1.5f;
  private static final Map<String, JsonNode> MAPS = new ConcurrentHashMap<>();

  private PdfCharts() {
  }

  static boolean draws( String view ) {
    return view != null && TYPES.contains( view );
  }

  /**
   * The chart, scaled to fit {@code width} × {@code height}; null when it isn't drawn.
   *
   * @param options  the chart's options as the browser has them (an analysis's {@code options}, a model chart's
   *                 {@code spec.options}); may be missing
   * @param measures the analysis's measures, for their number formats; may be missing
   * @param model    a model chart's spec, whose colour dimension becomes series as in the browser; null otherwise
   * @param adds     whether a column (by its index in the table) may be added up, for the charts that add values up
   */
  static Image image( PdfContentByte canvas, TableData t, JsonNode options, JsonNode measures, JsonNode model, IntPredicate adds, float width,
                      float height ) {
    if ( canvas == null || !draws( t.view ) || t.labelColumns < 0 ) {
      return null;
    }
    try {
      ObjectNode input = input( t, options, measures, model, adds, width, height );
      if ( input == null ) {
        return null;
      }
      long cells = (long) input.path( "model" ).path( "rows" ).size() * Math.max( 1, input.path( "model" ).path( "columns" ).size() );
      String svg = ChartKernel.get().render( Json.MAPPER.writeValueAsString( input ), cells );
      if ( svg == null || svg.isEmpty() ) {
        return null;
      }
      Image img = Image.getInstance( SvgPdf.draw( canvas, svg ) );
      img.scaleToFit( width, height );
      return img;
    } catch ( SvgPdf.Refused e ) {
      LOG.warn( "A dashboard PDF shows a chart as a table: " + e.getMessage() );
      return null;
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "A dashboard PDF shows a chart as a table: it couldn't be drawn", e );
      return null;
    }
  }

  /** The kernel's input (kernel.ts KernelInput); null when there's nothing to draw. */
  static ObjectNode input( TableData t, JsonNode options, JsonNode measures, JsonNode model, IntPredicate adds, float width, float height )
    throws Exception {
    IntPredicate a = adds == null ? c -> true : adds;
    ObjectNode pivot = model != null && model.path( "encoding" ).path( "color" ).isTextual() ? reshaped( t, model, a ) : pivot( t, measures, a );
    if ( pivot == null || pivot.path( "rows" ).isEmpty() ) {
      return null;
    }
    ObjectNode in = Json.MAPPER.createObjectNode();
    in.put( "view", t.view );
    in.set( "model", pivot );
    ObjectNode opts = Json.MAPPER.createObjectNode();
    opts.put( "showEmpty", false ).put( "grandTotalRows", false ).put( "grandTotalCols", false ).put( "legend", "bottom" ).put( "dataLabels", false )
      .put( "palette", "studio" ).put( "emptyCellText", "" ).put( "autoRefresh", false );
    if ( options != null && options.isObject() ) {
      for ( String k : List.of( "legend", "dataLabels", "palette", "mapCountry" ) ) {
        if ( options.has( k ) ) {
          opts.set( k, options.get( k ) );
        }
      }
    }
    if ( t.colors != null && !t.colors.isEmpty() ) {
      ArrayNode colors = opts.putArray( "colors" );
      t.colors.forEach( c -> colors.add( hex( c ) ) );
    }
    in.set( "options", opts );
    ObjectNode extras = extras( t.extras );
    if ( extras != null ) {
      in.set( "extras", extras );
    }
    // drawn at the size a screen shows the widget at (about 1.5 px a point), then scaled into the cell, so its 12 px
    // texts come out at the size of the PDF's other small print
    in.put( "width", Math.max( 120, Math.round( width * SCREEN ) ) );
    in.put( "height", Math.max( 80, Math.round( height * SCREEN ) ) );
    in.put( "language", "en" );
    in.putObject( "separators" ).put( "decimal", "." ).put( "group", "," );
    ObjectNode map = map( t.view, Json.text( opts, "mapCountry", "" ) );
    if ( map != null ) {
      in.set( "map", map );
    } else if ( Set.of( "geomap", "usmap", "pointmap" ).contains( t.view ) ) {
      return null;
    }
    return in;
  }

  /** The map a map chart needs, read once from the plugin. */
  private static ObjectNode map( String view, String country ) throws Exception {
    String kind = switch ( view ) {
      case "geomap", "pointmap" -> "world";
      case "usmap" -> "us";
      case "regionmap" -> "region";
      default -> null;
    };
    if ( kind == null ) {
      return null;
    }
    String cc = "region".equals( kind ) ? country.toUpperCase( java.util.Locale.ROOT ) : null;
    if ( "region".equals( kind ) && ( cc == null || !cc.matches( "[A-Z]{2}" ) ) ) {
      return null; // the chart says to choose a country
    }
    String key = kind + ( cc == null ? "" : ":" + cc );
    JsonNode topology = MAPS.get( key );
    if ( topology == null ) {
      String json = ChartKernel.mapTopology( kind, cc );
      if ( json == null ) {
        return null;
      }
      topology = Json.MAPPER.readTree( json );
      MAPS.put( key, topology );
    }
    ObjectNode m = Json.MAPPER.createObjectNode();
    m.put( "kind", kind );
    if ( cc != null ) {
      m.put( "country", cc );
    }
    m.set( "topology", topology );
    return m;
  }

  static String hex( Color c ) {
    return String.format( "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue() );
  }

  /** The extras as chartExtras.ts has them; null for none. */
  static ObjectNode extras( ChartExtras x ) {
    if ( x == null || x.isEmpty() ) {
      return null;
    }
    ObjectNode o = Json.MAPPER.createObjectNode();
    if ( x.forecastPeriods > 0 ) {
      ObjectNode f = o.putObject( "forecast" ).put( "periods", x.forecastPeriods );
      if ( x.season > 0 ) {
        f.put( "season", x.season );
      }
    }
    if ( !x.references.isEmpty() ) {
      ArrayNode refs = o.putArray( "references" );
      for ( ChartExtras.Reference r : x.references ) {
        ObjectNode n = refs.addObject().put( "label", r.label() ).put( "value", r.value() );
        if ( r.to() != null ) {
          n.put( "to", r.to() );
        }
        if ( r.color() != null ) {
          n.put( "color", hex( r.color() ) );
        }
      }
    }
    if ( !x.events.isEmpty() ) {
      ArrayNode events = o.putArray( "events" );
      x.events.forEach( e -> events.addObject().put( "at", e.at() ).put( "label", e.label() ) );
    }
    return o;
  }

  // ---------- the pivot model (pivot.ts PivotModel) ----------

  private static ObjectNode level( String caption ) {
    return Json.MAPPER.createObjectNode().put( "level", caption ).put( "hierarchy", caption ).put( "caption", caption );
  }

  private static Double number( TableData.Row r, int c ) {
    Object v = c < r.raw.size() ? r.raw.get( c ) : null;
    return v instanceof Number n && Double.isFinite( n.doubleValue() ) ? n.doubleValue() : null;
  }

  private static ObjectNode model( List<String> levels ) {
    ObjectNode m = Json.MAPPER.createObjectNode();
    ArrayNode rl = m.putArray( "rowLevels" );
    levels.forEach( l -> rl.add( level( l ) ) );
    m.putArray( "columnLevels" );
    m.putArray( "columns" );
    m.putArray( "rows" );
    m.putArray( "stats" );
    return m;
  }

  private static void column( ObjectNode m, String key, List<String> path, String measure, int measureIndex, JsonNode format, boolean additive ) {
    ObjectNode c = ( (ArrayNode) m.get( "columns" ) ).addObject();
    c.put( "key", key );
    ArrayNode p = c.putArray( "path" );
    path.forEach( s -> p.addObject().put( "caption", s ) );
    ObjectNode me = c.putObject( "measure" ).put( "id", measure ).put( "kind", "base" ).put( "caption", measure );
    if ( format != null && format.isObject() ) {
      me.set( "format", format );
      c.set( "format", format );
    }
    c.put( "measureIndex", measureIndex );
    c.put( "additive", additive );
    ( (ArrayNode) m.get( "stats" ) ).addObject().put( "min", 0 ).put( "max", 0 );
  }

  private static void row( ObjectNode m, String kind, List<String> captions, List<String> levels, List<Double> values ) {
    ArrayNode rows = (ArrayNode) m.get( "rows" );
    ObjectNode r = rows.addObject();
    r.put( "key", "r" + rows.size() );
    r.put( "kind", kind );
    if ( "total".equals( kind ) ) {
      r.put( "totalType", "AGG" );
    }
    ArrayNode h = r.putArray( "headers" );
    for ( int i = 0; i < captions.size(); i++ ) {
      h.addObject().put( "caption", captions.get( i ) ).set( "level", level( levels.get( i ) ) );
    }
    ArrayNode v = r.putArray( "values" );
    ArrayNode f = r.putArray( "formatted" );
    values.forEach( x -> {
      if ( x == null ) {
        v.addNull();
      } else {
        v.add( x );
      }
      f.addNull();
    } );
  }

  private static void finish( ObjectNode m ) {
    m.put( "rowCount", m.path( "rows" ).size() );
    m.put( "colCount", m.path( "columns" ).size() );
  }

  /**
   * The rows as the browser's pivot has them: the label columns as row levels and each value column a column. An
   * analysis's column levels (its PivotLayout headings) become the columns' paths, its measures their measures.
   */
  static ObjectNode pivot( TableData t, JsonNode measures, IntPredicate adds ) {
    int labels = Math.max( 0, t.labelColumns );
    int values = t.headers.size() - labels;
    if ( values <= 0 ) {
      return null;
    }
    List<String> levels = new ArrayList<>( t.headers.subList( 0, labels ) );
    ObjectNode m = model( levels );
    PivotLayout p = t.pivot != null && t.pivot.names.size() == values ? t.pivot : null;
    Map<String, Integer> measureIndex = new LinkedHashMap<>();
    for ( int j = 0; j < values; j++ ) {
      List<String> path = new ArrayList<>();
      String measure = t.headers.get( labels + j );
      if ( p != null ) {
        for ( List<PivotLayout.Head> heads : p.heads ) {
          int at = 0;
          for ( PivotLayout.Head h : heads ) {
            if ( j < at + Math.max( 1, h.span ) ) {
              path.add( h.caption );
              break;
            }
            at += Math.max( 1, h.span );
          }
        }
        measure = p.measures != null && j < p.measures.size() ? p.measures.get( j ) : singleMeasure( measures, measure );
      }
      int mi = measureIndex.computeIfAbsent( measure, k -> measureIndex.size() );
      boolean total = p != null && p.totalColumns != null && p.totalColumns.contains( j );
      column( m, ( total ? "coltotal-" : "c" ) + j, path, measure, mi, format( measures, measure ), adds.test( labels + j ) );
    }
    for ( TableData.Row r : t.rows ) {
      if ( r.kind == TableData.RowKind.GROUP ) {
        continue;
      }
      boolean total = r.kind == TableData.RowKind.TOTAL;
      List<String> captions = new ArrayList<>();
      for ( int i = 0; i < labels && !total; i++ ) {
        captions.add( i < r.cells.size() && r.cells.get( i ) != null ? r.cells.get( i ) : "" );
      }
      List<Double> v = new ArrayList<>();
      for ( int j = 0; j < values; j++ ) {
        v.add( number( r, labels + j ) );
      }
      row( m, total ? "total" : "data", captions, total ? List.of() : levels, v );
    }
    finish( m );
    return m;
  }

  /** The measure's caption when the analysis has just one (the layout names no measures then). */
  private static String singleMeasure( JsonNode measures, String fallback ) {
    return measures != null && measures.size() == 1 ? Json.text( measures.get( 0 ), "caption", fallback ) : fallback;
  }

  private static JsonNode format( JsonNode measures, String caption ) {
    if ( measures == null ) {
      return null;
    }
    for ( JsonNode me : measures ) {
      if ( caption.equals( Json.text( me, "caption", null ) ) && me.path( "format" ).isObject() ) {
        return me.get( "format" );
      }
    }
    return null;
  }

  /**
   * A model chart with a colour dimension, reshaped as modelChart.ts reshape() does: rows by x (and any further
   * dimension), columns by colour × measure.
   */
  static ObjectNode reshaped( TableData t, JsonNode spec, IntPredicate adds ) {
    JsonNode dims = spec.path( "dimensions" );
    int labels = t.labelColumns;
    if ( dims.size() != labels || labels < 2 ) {
      return pivot( t, null, adds );
    }
    String xCol = Json.text( spec.path( "encoding" ), "x", "" );
    String colorCol = Json.text( spec.path( "encoding" ), "color", "" );
    int x = 0;
    int color = -1;
    for ( int i = 0; i < labels; i++ ) {
      if ( xCol.equals( Json.text( dims.get( i ), "column", "" ) ) ) {
        x = i;
      }
    }
    for ( int i = 0; i < labels; i++ ) {
      if ( i != x && colorCol.equals( Json.text( dims.get( i ), "column", "" ) ) ) {
        color = i;
      }
    }
    if ( color < 0 ) {
      return pivot( t, null, adds );
    }
    List<Integer> rowDims = new ArrayList<>( List.of( x ) );
    for ( int i = 0; i < labels; i++ ) {
      if ( i != x && i != color ) {
        rowDims.add( i );
      }
    }
    List<String> levels = rowDims.stream().map( t.headers::get ).toList();
    int measures = t.headers.size() - labels;
    Map<List<String>, Map<String, Double[]>> byRow = new LinkedHashMap<>();
    List<String> series = new ArrayList<>();
    for ( TableData.Row r : t.rows ) {
      if ( r.kind != TableData.RowKind.DATA ) {
        continue;
      }
      List<String> key = rowDims.stream().map( i -> i < r.cells.size() && r.cells.get( i ) != null ? r.cells.get( i ) : "" ).toList();
      String s = color < r.cells.size() && r.cells.get( color ) != null ? r.cells.get( color ) : "";
      if ( !series.contains( s ) ) {
        series.add( s );
      }
      Double[] v = new Double[ measures ];
      for ( int mi = 0; mi < measures; mi++ ) {
        v[ mi ] = number( r, labels + mi );
      }
      byRow.computeIfAbsent( key, k -> new LinkedHashMap<>() ).put( s, v );
    }
    ObjectNode m = model( levels );
    for ( String s : series ) {
      for ( int mi = 0; mi < measures; mi++ ) {
        column( m, "c" + s + "#" + mi, List.of( s ), t.headers.get( labels + mi ), mi, null, adds.test( labels + mi ) );
      }
    }
    byRow.forEach( ( key, cells ) -> {
      List<Double> v = new ArrayList<>();
      for ( String s : series ) {
        Double[] c = cells.get( s );
        for ( int mi = 0; mi < measures; mi++ ) {
          v.add( c == null ? null : c[ mi ] );
        }
      }
      row( m, "data", key, levels, v );
    } );
    finish( m );
    return m;
  }
}
