package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.common.PluginTables;
import org.pentaho.studio.mdx.CubeModel;
import org.pentaho.studio.render.AlertRule;
import org.pentaho.studio.render.ChartKernel;
import org.pentaho.studio.render.PdfCharts;
import org.pentaho.studio.render.RelativeDates;
import org.pentaho.studio.render.PdfText;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.render.TableRenderer;
import org.pentaho.studio.util.Json;

import java.awt.Color;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders a saved dashboard (.xboard) to PDF on the server, for schedules and "Run in background".
 *
 * <p>Widgets are laid out on the dashboard's 12-column grid, row by row. Analyses become a server
 * chart (when their chart type is supported) or a table, KPI widgets become number tiles, reports
 * become tables and text widgets are printed with their parameter placeholders filled in. Each
 * widget's document is read from the repository at run time, so the PDF reflects the latest saved
 * analyses and reports. An analysis's query is built here from that document, with the widget's filters
 * and period (CWBA-427). Reports wired to dashboard parameters, and analyses that can't be built, use the
 * query snapshot the dashboard editor saved in {@code exec.widgets[<id>]}, which carries the parameter
 * markers.</p>
 */
public class DashboardRenderer {
  private static final Log LOG = LogFactory.getLog( DashboardRenderer.class );
  private static final int COLS = 12;
  private static final int MAX_TABLE_ROWS = 25;
  private static final Color TILE_BG = new Color( 0xF6, 0xF7, 0xFB );
  private static final Pattern PLACEHOLDER = Pattern.compile( "\\{([\\w-]+)\\}" );

  /** Reads Studio documents from the repository; replaceable in tests. */
  public interface FileReader {
    JsonNode read( String path ) throws Exception;
  }

  /**
   * Runs a widget's document (analysis or report) as a table. In the server this is the plugin that owns
   * the document's file type, reached through the cross-plugin bean {@code <ext>.tableData}
   * ({@link PluginTables}); replaceable in tests.
   */
  public interface TableSource {
    TableData run( JsonNode file, StudioParams params ) throws Exception;
  }

  /**
   * The source's last load time (CWBA-189): the latest value of the dashboard's {@code freshness.sourceLoad} column.
   * In the server a report-model query through Studio Reporting's {@code xtable.query} bean; replaceable in tests.
   */
  public interface LoadTimeSource {
    Date loadedAt( JsonNode sourceLoad ) throws Exception;
  }

  /** Document kind to the file extension whose plugin runs it. */
  static final Map<String, String> EXTENSION = Map.of( "analysis", "xview", "report", "xtable" );

  private final TableSource tables;
  private final FileReader files;
  private final LoadTimeSource loadTimes;
  /** The reporting and analytics plugins for widgets built in the dashboard (CWBA-308); replaceable in tests. */
  private final BuilderResource.Reports reports;
  private final BuilderResource.Cubes cubes;
  /** When the source was last loaded, if the dashboard names a load-time column (CWBA-189). */
  private Date sourceLoaded;
  /** When this run's first widget query started: the data's as-of time in the footer (CWBA-143). */
  private Date dataAsOf;
  /** This run's dashboard period and comparison windows (CWBA-196), or null when the dashboard has none. */
  private Periods.Context period;
  /** The administrator's brand themes (CWBA-166); replaceable in tests. */
  java.util.function.Supplier<ArrayNode> brandThemes = () -> BrandThemes.read( BrandThemes.SETTINGS );
  /** This run's theme: the accent of titles and tiles, the heading font and the logo (CWBA-166). */
  private BrandThemes.Pdf theme = BrandThemes.Pdf.DEFAULT;
  /** Where the charts are drawn (as templates the cells place), once the PDF has started. */
  private com.lowagie.text.pdf.PdfContentByte canvas;
  /** The day periods count back from when the dashboard has no "as of" date; replaceable in tests. */
  LocalDate today = LocalDate.now();
  /** The widgets whose rows may not match the screen, by title, once the PDF is made (CWBA-446). */
  final Set<String> oldRows = new LinkedHashSet<>();
  /** The widgets whose table lacks something, by title, once the PDF is made (CWBA-449). */
  final Set<String> incomplete = new LinkedHashSet<>();

  public DashboardRenderer() {
    this( DashboardRenderer::runInOwningPlugin, DashboardRenderer::readRepositoryJson, DashboardRenderer::queryLoadTime );
  }

  public DashboardRenderer( TableSource tables, FileReader files ) {
    this( tables, files, src -> null );
  }

  public DashboardRenderer( TableSource tables, FileReader files, LoadTimeSource loadTimes ) {
    this( tables, files, loadTimes, BuilderResource.PLUGIN, BuilderResource.PLUGIN_CUBES );
  }

  DashboardRenderer( TableSource tables, FileReader files, LoadTimeSource loadTimes, BuilderResource.Reports reports, BuilderResource.Cubes cubes ) {
    this.tables = tables;
    this.files = files;
    this.loadTimes = loadTimes;
    this.reports = reports;
    this.cubes = once( cubes );
  }

  /** A built table or model chart in the PDF: the chart as the browser draws it (CWBA-165), else the table's first rows. */
  private void drawInline( PdfPCell cell, JsonNode w, TableData t, float width, float height, Font soft ) throws Exception {
    if ( t.labelColumns > 0 && PdfCharts.draws( t.view ) ) {
      if ( !hasData( t ) ) {
        cell.addElement( PdfText.paragraph( "No data.", soft ) );
        return;
      }
      JsonNode spec = w.path( "query" ).path( "spec" );
      JsonNode measures = spec.path( "measures" );
      Image img = PdfCharts.image( canvas, t, spec.path( "options" ), null, spec,
        c -> { // a model chart's measure may be added up when it's a sum or a count (aggAdds in modelChart.ts)
          String agg = Json.text( measures.path( c - t.labelColumns ), "agg", "SUM" );
          return "SUM".equals( agg ) || "COUNT".equals( agg );
        }, width, height );
      if ( img != null ) {
        img.setAlignment( Element.ALIGN_CENTER );
        cell.addElement( img );
        return;
      }
      cell.addElement( PdfText.paragraph( TABLE_INSTEAD, soft ) );
    }
    // a built table keeps its formats, colour rules and data bars (CWBA-351)
    cell.addElement( t instanceof InlineTableData inline ? InlineTablePdf.table( inline, MAX_TABLE_ROWS, 7 ) : TableRenderer.table( t, MAX_TABLE_ROWS, 7 ) );
    if ( t.truncated ) {
      cell.addElement( PdfText.paragraph( "More rows than the PDF shows.", soft ) );
    }
  }

  /**
   * The load time for {@code freshness.sourceLoad}: an administrator's named SQL query ({@code kind: "sql"}), or MAX of
   * a report-model column through Studio Reporting's query bean, in the caller's session.
   */
  static Date queryLoadTime( JsonNode src ) throws Exception {
    if ( "sql".equals( Json.text( src, "kind", "" ) ) ) {
      return LoadTimeQueryResource.runById( Json.text( src, "query", "" ), LoadTimeQueries.REPOSITORY, LoadTimeQueries.PENTAHO_CONNECTIONS );
    }
    ObjectNode body = JsonNodeFactory.instance.objectNode();
    body.put( "domain", Json.text( src, "domain", "" ) );
    body.put( "model", Json.text( src, "model", "" ) );
    ObjectNode col = body.putArray( "columns" ).addObject();
    col.put( "column", Json.text( src, "column", "" ) );
    col.put( "aggregation", "MAXIMUM" );
    body.put( "limit", 1 );
    JsonNode cell = Json.parse( PluginQueries.run( "xtable", body.toString() ) ).path( "rows" ).path( 0 ).path( 0 );
    return parseLoadTime( cell );
  }

  /** A load time from a query cell: the reporting plugin's local "yyyy-MM-ddTHH:mm:ss", a date, or ms. */
  static Date parseLoadTime( JsonNode cell ) {
    if ( cell.isNumber() ) {
      return cell.asLong() > 0 ? new Date( cell.asLong() ) : null;
    }
    String v = cell.asText( "" );
    for ( String pattern : new String[] { "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd" } ) {
      if ( v.length() == pattern.replace( "'", "" ).length() ) {
        try {
          SimpleDateFormat f = new SimpleDateFormat( pattern );
          f.setLenient( false );
          return f.parse( v );
        } catch ( java.text.ParseException e ) {
          return null;
        }
      }
    }
    return null;
  }

  /** The load time, or null when none is configured or the query fails (the footer then leaves it out). */
  private Date sourceLoaded( JsonNode dash ) {
    JsonNode src = dash.path( "freshness" ).path( "sourceLoad" );
    boolean sql = "sql".equals( Json.text( src, "kind", "" ) );
    if ( !src.isObject() || Json.text( src, sql ? "query" : "column", "" ).isBlank() ) {
      return null;
    }
    try {
      return loadTimes.loadedAt( src );
    } catch ( Exception e ) {
      LOG.warn( "Couldn't read the source load time for the PDF footer: " + e.getMessage() );
      return null;
    }
  }

  static TableData runInOwningPlugin( JsonNode file, StudioParams params ) throws Exception {
    String ext = EXTENSION.get( Json.text( file, "kind", "" ) );
    if ( ext == null ) {
      throw new Json.BadRequest( "Widgets can show analyses and reports only (got '" + Json.text( file, "kind", "" ) + "')" );
    }
    return PluginTables.run( ext, file.toString(), params );
  }

  /** Dashboard parameter values: each parameter's defaults, overridden by the schedule's values. */
  public static StudioParams effectiveParams( JsonNode dash, StudioParams schedule ) {
    Map<String, List<StudioParams.Value>> defaults = new HashMap<>();
    dash.path( "parameters" ).forEach( p -> {
      List<StudioParams.Value> vals = new ArrayList<>();
      p.path( "defaults" ).forEach( v -> vals.add( new StudioParams.Value( Json.text( v, "u", null ), Json.text( v, "c", null ) ) ) );
      defaults.put( Json.text( p, "name", "" ), vals );
    } );
    return schedule.with( defaults );
  }

  public void pdf( JsonNode dash, StudioParams schedule, OutputStream out ) throws Exception {
    // Read the layout first: a file from a newer build fails here, before any PDF bytes are written
    List<DashboardLayout.Page> pages = DashboardLayout.pages( dash );
    StudioParams params = effectiveParams( dash, schedule );
    Document doc = new Document( PageSize.A4.rotate(), 28, 28, 28, 36 );
    PdfWriter writer = PdfWriter.getInstance( doc, out );
    Date runAt = new Date();
    sourceLoaded = sourceLoaded( dash );
    writer.setPageEvent( new Footer( runAt ) );
    String title = Json.text( dash, "title", "Dashboard" );
    doc.addTitle( title );
    doc.addCreator( "Pentaho Analytics Studio" );
    doc.open();
    canvas = writer.getDirectContent();
    // studio-common's chart kernel (CWBA-805), with this plugin's pdf-chart-* limits
    ChartKernel.configure( SystemResource.SETTINGS );
    String themeId = Json.text( dash, "theme", "light" );
    // the administrator's list is read only for a dashboard that uses a brand theme
    theme = BrandThemes.forPdf( themeId, BrandThemes.BUILT_IN.containsKey( themeId ) ? Json.MAPPER.createArrayNode() : brandThemes.get() );
    String headingFace = theme.serif() ? FontFactory.TIMES_BOLD : FontFactory.HELVETICA_BOLD;
    Font titleFont = FontFactory.getFont( headingFace, 16, Font.NORMAL, theme.accent() );
    Font sub = FontFactory.getFont( FontFactory.HELVETICA, 9, Font.NORMAL, TableRenderer.SOFT );
    if ( theme.logo() != null ) {
      try {
        Image logo = Image.getInstance( theme.logo() );
        logo.scaleToFit( 160, 40 );
        logo.setAlignment( Element.ALIGN_LEFT );
        doc.add( logo );
      } catch ( Exception e ) {
        LOG.warn( "Dashboard PDF: the logo of theme " + theme.name() + " couldn't be drawn", e );
      }
    }
    doc.add( PdfText.paragraph( title, titleFont ) );
    period = Periods.context( dash, params, today );
    if ( period != null ) {
      doc.add( PdfText.paragraph( "Period: " + period.periodText, sub ) );
    }
    List<String> filters = new ArrayList<>();
    dash.path( "parameters" ).forEach( p -> {
      String name = Json.text( p, "name", "" );
      if ( period != null && name.equals( period.param ) ) {
        return;
      }
      List<String> caps = new ArrayList<>();
      List<StudioParams.Value> vals = params.get( name );
      if ( vals != null ) {
        vals.forEach( v -> caps.add( v.c ) );
      }
      filters.add( Json.text( p, "label", name ) + ": " + ( caps.isEmpty() ? "All" : String.join( ", ", caps ) ) );
    } );
    String stamp = new SimpleDateFormat( "yyyy-MM-dd HH:mm" ).format( runAt );
    doc.add( PdfText.paragraph( ( filters.isEmpty() ? "" : String.join( "  ·  ", filters ) + "  ·  " ) + "Generated " + stamp, sub ) );
    doc.add( PdfText.paragraph( " ", sub ) );

    float contentWidth = doc.getPageSize().getWidth() - 56;
    boolean titledPages = pages.size() > 1;
    Font pageFont = FontFactory.getFont( headingFace, 12, Font.NORMAL, theme.accent() );
    boolean any = false;
    for ( int pi = 0; pi < pages.size(); pi++ ) {
      DashboardLayout.Page page = pages.get( pi );
      List<DashboardLayout.Placed> widgets = withoutPrompts( dash, page.widgets );
      if ( widgets.isEmpty() ) {
        continue;
      }
      if ( any ) {
        doc.newPage();
      }
      any = true;
      if ( titledPages ) {
        Paragraph heading = PdfText.paragraph( page.title.isBlank() ? "Page " + ( pi + 1 ) : page.title, pageFont );
        heading.setSpacingAfter( 6 );
        doc.add( heading );
      }
      doc.add( grid( widgets, dash, params, contentWidth ) );
    }
    if ( !any ) {
      doc.add( PdfText.paragraph( "This dashboard has no widgets.", sub ) );
    }
    doc.close();
  }

  /** A widget that can't be shown in an embedding, worded for the reader (CWBA-820). */
  static final class NotShown extends Exception {
    NotShown( String message ) {
      super( message );
    }
  }

  /**
   * CWBA-820: one data widget's rows for the interactive embedded view, as {@link #widget} computes them for the PDF
   * (the same documents, checks and parameter handling), without the PDF's drawing, period comparison or insights.
   * {@code drill}, already checked by {@link EmbedDrill}, is applied to the analysis before its query is built here,
   * so a drilled widget never runs a query that was saved.
   */
  TableData data( JsonNode dash, String widgetId, StudioParams given, JsonNode drill ) throws Exception {
    StudioParams params = effectiveParams( dash, given );
    period = Periods.context( dash, params, today );
    JsonNode w = CommentAnchor.widget( dash, widgetId );
    String type = w == null ? "" : Json.text( w, "type", "" );
    if ( !Set.of( "analysis", "kpi", "report" ).contains( type ) ) {
      throw new NotShown( "This widget has no data." );
    }
    boolean drilled = drill != null && drill.isArray() && drill.size() > 0;
    if ( drilled ) {
      // a step on a level a dashboard parameter is bound to keeps its member through that parameter, for this widget
      // only; otherwise the parameter's own values would replace the step's filter
      Map<String, List<StudioParams.Value>> kept = new HashMap<>();
      for ( JsonNode step : drill ) {
        String level = Json.text( step.path( "from" ), "level", "" );
        for ( JsonNode b : w.path( "bindings" ) ) {
          if ( level.equals( Json.text( b.path( "target" ), "level", "" ) ) ) {
            kept.put( Json.text( b, "parameter", "" ), List.of( new StudioParams.Value( Json.text( step.path( "member" ), "u", "" ),
              Json.text( step.path( "member" ), "c", "" ) ) ) );
          }
        }
      }
      Map<String, List<StudioParams.Value>> rest = new HashMap<>();
      for ( JsonNode d : dash.path( "parameters" ) ) {
        String name = Json.text( d, "name", "" );
        if ( params.has( name ) ) {
          rest.put( name, params.get( name ) );
        }
      }
      params = StudioParams.none().with( kept ).with( rest ); // the step's member first

    }
    String path = Json.text( w, "path", null );
    JsonNode snap = dash.path( "exec" ).path( "widgets" ).path( widgetId );
    String inlineKind = path == null && w.path( "query" ).isObject() ? Json.text( w.path( "query" ), "kind", "" ) : "";
    if ( path == null && inlineKind.isEmpty() ) {
      throw new NotShown( "No document chosen for this widget." );
    }
    if ( drilled && !"analysis".equals( type ) ) {
      throw new NotShown( "This widget can't be drilled into." );
    }
    if ( "report".equals( inlineKind ) || "chart".equals( inlineKind ) ) {
      if ( drilled ) {
        throw new NotShown( "This widget can't be drilled into." );
      }
      try {
        TableData t = "report".equals( inlineKind ) ? InlineWidgets.table( w, params, reports ) : InlineWidgets.modelChart( w, params, reports );
        t.colors = seriesColors( dash );
        t.extras = WidgetExtras.chart( w, dash, params );
        if ( "chart".equals( inlineKind ) && t.labelColumns > 0 && PdfCharts.draws( t.view ) && hasData( t ) ) {
          // the chart as drawInline draws it, from these rows with the browser's chart code (CWBA-837)
          JsonNode spec = w.path( "query" ).path( "spec" );
          JsonNode measures = spec.path( "measures" );
          TableData shown = t;
          t.chartSvg = PdfCharts.svg( t, spec.path( "options" ), null, spec, c -> {
            String agg = Json.text( measures.path( c - shown.labelColumns ), "agg", "SUM" );
            return "SUM".equals( agg ) || "COUNT".equals( agg );
          }, EMBED_CHART_WIDTH, EMBED_CHART_HEIGHT );
        }
        return t;
      } catch ( InlineWidgets.Refused e ) {
        throw new NotShown( e.getMessage() );
      }
    }
    JsonNode file;
    if ( "analysis".equals( inlineKind ) ) {
      try {
        JsonNode built = w;
        if ( drilled ) {
          ObjectNode copy = w.deepCopy();
          ( (ObjectNode) copy.path( "query" ) ).set( "spec", EmbedDrill.apply( w.path( "query" ).path( "spec" ), drill ) );
          built = copy;
        }
        ObjectNode checked = InlineWidgets.cubeChartFile( built, dash, cubes, today );
        snap = checked.path( "exec" );
        file = checked;
      } catch ( InlineWidgets.Refused e ) {
        throw new NotShown( e.getMessage() );
      }
    } else {
      file = files.read( path );
      if ( "analysis".equals( Json.text( file, "kind", "" ) ) ) {
        if ( drilled ) {
          file = EmbedDrill.apply( file, drill );
        }
        JsonNode built = rebuilt( w, file, dash );
        if ( built == null && drilled ) {
          throw new NotShown( "This widget can't be drilled into." );
        }
        snap = built == null ? snap : built;
      } else if ( drilled ) {
        throw new NotShown( "This widget can't be drilled into." );
      }
    }
    boolean kpiTile = "kpi".equals( type ) && !w.path( "kpi" ).path( "measure" ).asText( "" ).isEmpty() && snap.isObject();
    boolean timed = period != null && snap.path( "period" ).isObject();
    JsonNode kpi = timed && snap.path( "period" ).path( "kpi" ).isObject() ? snap.path( "period" ).path( "kpi" ) : w.path( "kpi" );
    if ( snap.isObject() ) {
      ObjectNode copy = file.deepCopy();
      copy.set( "exec", timed ? PeriodRun.apply( snap, period.current ) : snap );
      if ( kpiTile ) {
        copy.set( "rows", kpiRows( kpi ) );
      }
      file = copy;
    }
    if ( file.path( "exec" ).isObject() && !RelativeDates.of( file ).isEmpty() ) {
      ObjectNode copy = file.deepCopy();
      ( (ObjectNode) copy.path( "exec" ) ).put( RelativeDates.RUN_DATE, today.toString() );
      file = copy;
    }
    TableData t = tables.run( "analysis".equals( type ) ? WidgetExtras.withBars( file, w ) : file, params );
    if ( "analysis".equals( type ) ) {
      WidgetExtras.trend( t, w );
    }
    if ( !inlineKind.isEmpty() ) {
      t = InlineWidgets.capCube( t, w );
    }
    String override = Json.text( w, "viewOverride", null );
    if ( override != null ) {
      t.view = override;
    }
    t.colors = seriesColors( dash );
    if ( "analysis".equals( type ) ) {
      t.extras = WidgetExtras.chart( w, dash, params );
      if ( PdfCharts.draws( t.view ) && hasData( t ) ) {
        // the chart as the PDF draws it, from these rows with the browser's chart code (CWBA-837)
        Set<String> additive = SUMS.contains( t.view ) ? additiveColumns( file ) : null;
        TableData shown = t;
        t.chartSvg = PdfCharts.svg( t, file.path( "options" ), file.path( "measures" ), null,
          additive == null ? null : c -> additive.contains( columnKey( shown, c ) ), EMBED_CHART_WIDTH, EMBED_CHART_HEIGHT );
      }
    }
    return t;
  }

  /** The size the interactive embedded view draws a widget's chart at, in points (CWBA-837). */
  static final float EMBED_CHART_WIDTH = 480;
  static final float EMBED_CHART_HEIGHT = 280;

  /** The widgets a PDF draws: no filters, and no filter bars (containers that hold only filters, CWBA-849). */
  private static List<DashboardLayout.Placed> withoutPrompts( JsonNode dash, List<DashboardLayout.Placed> placed ) {
    List<DashboardLayout.Placed> out = new ArrayList<>();
    for ( DashboardLayout.Placed p : placed ) {
      String type = Json.text( p.widget, "type", "" );
      if ( !"prompt".equals( type ) && !( "container".equals( type ) && onlyFilters( dash, p.widget ) ) ) {
        out.add( p );
      }
    }
    return out;
  }

  /** Whether a container holds filters and nothing else, so it has nothing to draw on paper. */
  private static boolean onlyFilters( JsonNode dash, JsonNode container ) {
    boolean any = false;
    for ( DashboardLayout.Tab t : DashboardLayout.tabs( dash, container ) ) {
      for ( DashboardLayout.Placed inner : t.widgets ) {
        if ( !"prompt".equals( Json.text( inner.widget, "type", "" ) ) ) {
          return false;
        }
        any = true;
      }
    }
    return any;
  }

  /** One page's widgets on a 12-column table, in reading order, wrapping to a new row when a widget does not fit. */
  private PdfPTable grid( List<DashboardLayout.Placed> widgets, JsonNode dash, StudioParams params, float contentWidth ) {
    PdfPTable grid = new PdfPTable( COLS );
    grid.setWidthPercentage( 100 );
    grid.setSplitLate( false );
    int used = 0;
    for ( DashboardLayout.Placed p : widgets ) {
      int span = Math.max( 1, Math.min( COLS, p.w ) );
      if ( used + span > COLS ) {
        fill( grid, COLS - used );
        used = 0;
      }
      PdfPCell cell = new PdfPCell();
      cell.setColspan( span );
      cell.setBorder( Rectangle.NO_BORDER );
      cell.setPadding( 6 );
      float width = contentWidth * span / COLS - 12;
      float height = Math.max( 90, Math.min( 360, p.h * dash.path( "rowHeight" ).asInt( 40 ) * 0.72f ) );
      widget( cell, p.widget, dash, params, width, height );
      // arrows, highlights and callouts drawn over the widget (CWBA-167)
      WidgetAnnotations marks = WidgetAnnotations.of( p.widget, 6 );
      if ( marks != null ) {
        cell.setCellEvent( marks );
      }
      grid.addCell( cell );
      used += span;
      if ( used == COLS ) {
        used = 0;
      }
    }
    if ( used > 0 ) {
      fill( grid, COLS - used );
    }
    return grid;
  }

  private static void fill( PdfPTable grid, int span ) {
    if ( span <= 0 ) {
      return;
    }
    PdfPCell empty = new PdfPCell();
    empty.setColspan( span );
    empty.setBorder( Rectangle.NO_BORDER );
    grid.addCell( empty );
  }

  private static String name( JsonNode widget, JsonNode file ) {
    String title = Json.text( widget, "title", "" );
    return title.isBlank() ? Json.text( file, "title", "Analysis" ) : title;
  }

  private void widget( PdfPCell cell, JsonNode w, JsonNode dash, StudioParams params, float width, float height ) {
    String type = Json.text( w, "type", "" );
    Font head = FontFactory.getFont( FontFactory.HELVETICA_BOLD, 10, Font.NORMAL, TableRenderer.INK );
    Font soft = FontFactory.getFont( FontFactory.HELVETICA_OBLIQUE, 8, Font.NORMAL, TableRenderer.SOFT );
    if ( w.path( "showTitle" ).asBoolean( true ) && !Json.text( w, "title", "" ).isBlank() && !"section".equals( type ) ) {
      Paragraph p = PdfText.paragraph( Json.text( w, "title", "" ), head );
      p.setSpacingAfter( 4 );
      cell.addElement( p );
    }
    try {
      switch ( type ) {
        case "analysis":
        case "kpi":
        case "report": {
          String path = Json.text( w, "path", null );
          JsonNode snap = dash.path( "exec" ).path( "widgets" ).path( Json.text( w, "id", "" ) );
          JsonNode file;
          String notice = null;
          String inlineKind = path == null && w.path( "query" ).isObject() ? Json.text( w.path( "query" ), "kind", "" ) : "";
          if ( path == null && inlineKind.isEmpty() ) {
            cell.addElement( PdfText.paragraph( "No document chosen for this widget.", soft ) );
            return;
          }
          if ( "report".equals( inlineKind ) || "chart".equals( inlineKind ) ) {
            // built in the dashboard (CWBA-308): checked, built and run as the schedule's owner, capped
            if ( dataAsOf == null ) {
              dataAsOf = new Date();
            }
            try {
              TableData t = "report".equals( inlineKind ) ? InlineWidgets.table( w, params, reports ) : InlineWidgets.modelChart( w, params, reports );
              if ( "chart".equals( inlineKind ) && t.labelColumns > 0 && !PdfCharts.draws( t.view ) && ModelTablePivot.wanted( w ) ) {
                // a model chart shown as a table, with the widget's trend and data bars: laid out as on screen (CWBA-798)
                t.pivot = ModelTablePivot.layout( t, w.path( "query" ).path( "spec" ), w );
              }
              t.colors = seriesColors( dash );
              t.extras = WidgetExtras.chart( w, dash, params );
              drawInline( cell, w, t, width, height, soft );
            } catch ( InlineWidgets.Refused e ) {
              cell.addElement( PdfText.paragraph( e.getMessage(), soft ) );
            }
            return;
          }
          if ( "analysis".equals( inlineKind ) ) {
            // a cube chart built in the dashboard: the spec is checked against the cube as the owner reads it and the
            // server builds the query itself; what the dashboard saved in exec.widgets is never used (CWBA-350)
            try {
              ObjectNode checked = InlineWidgets.cubeChartFile( w, dash, cubes, today );
              snap = checked.path( "exec" );
              file = checked;
            } catch ( InlineWidgets.Refused e ) {
              cell.addElement( PdfText.paragraph( e.getMessage(), soft ) );
              return;
            }
          } else {
            file = files.read( path );
            if ( "analysis".equals( Json.text( file, "kind", "" ) ) ) {
              // what the widget shows now, not when the analysis or the dashboard was last saved (CWBA-427)
              JsonNode built = rebuilt( w, file, dash );
              notice = built == null ? InlineWidgets.oldRows( w, file, snap ) : null;
              snap = built == null ? snap : built;
            }
          }
          boolean kpiTile = "kpi".equals( type ) && !w.path( "kpi" ).path( "measure" ).asText( "" ).isEmpty() && snap.isObject();
          boolean timed = period != null && snap.path( "period" ).isObject();
          // under the dashboard period a tile shows the period's total (periodKpiConfig in time.ts)
          JsonNode kpi = timed && snap.path( "period" ).path( "kpi" ).isObject() ? snap.path( "period" ).path( "kpi" ) : w.path( "kpi" );
          JsonNode source = file;
          if ( snap.isObject() ) {
            ObjectNode copy = file.deepCopy();
            copy.set( "exec", timed ? PeriodRun.apply( snap, period.current ) : snap );
            if ( kpiTile ) {
              // the KPI query's rows are its time level (kpiSpec in kpi.ts), not the analysis file's rows
              copy.set( "rows", kpiRows( kpi ) );
            }
            file = copy;
          }
          boolean dated = file.path( "exec" ).isObject() && !RelativeDates.of( file ).isEmpty();
          if ( dated ) {
            // its filters relative to today count back from this run's date (CWBA-407)
            ObjectNode copy = file.deepCopy();
            ( (ObjectNode) copy.path( "exec" ) ).put( RelativeDates.RUN_DATE, today.toString() );
            file = copy;
          }
          if ( dataAsOf == null ) {
            dataAsOf = new Date();
          }
          // the widget's data bars and trend column, and its chart's forecast, references and events (CWBA-795)
          TableData t = tables.run( "analysis".equals( type ) ? WidgetExtras.withBars( file, w ) : file, params );
          t.colors = seriesColors( dash );
          if ( "analysis".equals( type ) ) {
            WidgetExtras.trend( t, w );
            t.extras = WidgetExtras.chart( w, dash, params );
          }
          if ( notice != null ) {
            cell.addElement( PdfText.paragraph( notice, FontFactory.getFont( FontFactory.HELVETICA_BOLD, 8, Font.NORMAL, TableRenderer.INK ) ) );
            oldRows.add( name( w, file ) );
          }
          // a number or a chart shows neither the table's totals nor its layout
          if ( t.notice != null && "analysis".equals( type ) && !PdfCharts.draws( override( w, t ) ) ) {
            cell.addElement( PdfText.paragraph( t.notice, FontFactory.getFont( FontFactory.HELVETICA_BOLD, 8, Font.NORMAL, TableRenderer.INK ) ) );
            incomplete.add( name( w, file ) );
          }
          if ( dated && t.subtitle != null && !t.subtitle.isBlank() ) {
            // the periods it covers: "last 3 months" alone doesn't say which
            cell.addElement( PdfText.paragraph( t.subtitle, soft ) );
          }
          if ( !inlineKind.isEmpty() ) {
            t = InlineWidgets.capCube( t, w );
          }
          // insights read the widget's own rows, before a period comparison adds columns
          TableData own = t;
          List<String> totals = new ArrayList<>();
          boolean comparing = timed && period.compare != null && !( kpiTile && "target".equals( kpi.path( "compare" ).asText( "" ) ) );
          if ( comparing ) {
            ObjectNode other = file.deepCopy();
            // (an inline chart's comparison runs the same checked snapshot over the other window)
            ObjectNode exec = PeriodRun.apply( snap, period.compare );
            if ( dated ) {
              exec.put( RelativeDates.RUN_DATE, today.toString() );
            }
            other.set( "exec", exec );
            TableData was = tables.run( other, params );
            boolean olap = "olap".equals( Json.text( snap.path( "period" ), "kind", "" ) );
            if ( kpiTile ) {
              t = PeriodRun.merge( t, was, period.compareShort(), true, false );
              ObjectNode k = kpi.deepCopy();
              k.put( "compare", "previous" ).put( "compareLabel", period.compareLabel() );
              kpi = k;
            } else if ( olap ) {
              boolean chart = "analysis".equals( type ) && PdfCharts.draws( override( w, t ) );
              t = PeriodRun.merge( t, was, period.compareShort(), snap.path( "period" ).path( "onRows" ).asBoolean( false ), !chart );
            } else {
              totals = PeriodRun.reportTotals( source, t, was, period.compareShort() );
            }
          }
          String override = Json.text( w, "viewOverride", null );
          if ( override != null ) {
            t.view = override;
          }
          if ( kpiTile ) {
            cell.addElement( KpiTile.render( t, kpi, width ) );
          } else if ( "kpi".equals( type ) ) {
            cell.addElement( kpiTiles( t, addsRows( t ) ? additiveColumns( file ) : Set.of() ) );
          } else {
            boolean drawn = false;
            if ( "analysis".equals( type ) && PdfCharts.draws( t.view ) ) {
              if ( !hasData( t ) ) {
                cell.addElement( PdfText.paragraph( "No data.", soft ) );
                drawn = true;
              } else {
                // the charts that add values up need to know which measures may be (CWBA-417): ask the cube only for them
                Set<String> additive = SUMS.contains( t.view ) ? additiveColumns( file ) : null;
                TableData shown = t;
                Image img = PdfCharts.image( canvas, t, file.path( "options" ), file.path( "measures" ), null,
                  additive == null ? null : c -> additive.contains( columnKey( shown, c ) ), width, height );
                if ( img != null ) {
                  img.setAlignment( Element.ALIGN_CENTER );
                  cell.addElement( img );
                  drawn = true;
                }
              }
            }
            if ( !drawn ) {
              if ( "analysis".equals( type ) && !"table".equals( t.view ) ) {
                cell.addElement( PdfText.paragraph( TABLE_INSTEAD, soft ) );
              }
              cell.addElement( TableRenderer.table( t, MAX_TABLE_ROWS, 7, width ) );
            }
          }
          if ( !totals.isEmpty() ) {
            Paragraph p = PdfText.paragraph( String.join( "  ·  ", totals ), soft );
            p.setSpacingBefore( 4 );
            cell.addElement( p );
          }
          if ( "analysis".equals( type ) && w.path( "insight" ).path( "show" ).asBoolean( false ) ) {
            String caption = insight( w.path( "insight" ), file, own, additiveColumns( file ) );
            if ( !caption.isEmpty() ) {
              Paragraph p = PdfText.paragraph( caption, FontFactory.getFont( FontFactory.HELVETICA, 8, Font.NORMAL, TableRenderer.SOFT ) );
              p.setSpacingBefore( 4 );
              cell.addElement( p );
            }
          }
          return;
        }
        case "section": {
          // a heading across the page (CWBA-150); folding is for screens, so the PDF shows everything
          Paragraph p = PdfText.paragraph( interpolate( Json.text( w, "title", "" ), params ), FontFactory.getFont( FontFactory.HELVETICA_BOLD, 12, Font.NORMAL, TableRenderer.INK ) );
          cell.addElement( p );
          cell.setBorder( Rectangle.BOTTOM );
          cell.setBorderColor( TableRenderer.LINE );
          return;
        }
        case "container": {
          // its widgets in their own grid, each tab in turn under its title (CWBA-150)
          List<DashboardLayout.Tab> tabs = DashboardLayout.tabs( dash, w );
          boolean titled = "tabs".equals( Json.text( w.path( "container" ), "style", "" ) ) && tabs.size() > 1;
          for ( DashboardLayout.Tab t : tabs ) {
            List<DashboardLayout.Placed> inner = withoutPrompts( dash, t.widgets );
            if ( titled ) {
              Paragraph p = PdfText.paragraph( t.title, FontFactory.getFont( FontFactory.HELVETICA_BOLD, 9, Font.NORMAL, TableRenderer.SOFT ) );
              p.setSpacingBefore( 4 );
              cell.addElement( p );
            }
            if ( !inner.isEmpty() ) {
              cell.addElement( grid( inner, dash, params, width + 12 ) );
            }
          }
          return;
        }
        case "text":
          for ( String block : interpolate( Json.text( w, "text", "" ), params ).split( "\\n{2,}" ) ) {
            text( cell, block );
          }
          return;
        case "embed":
          cell.addElement( PdfText.paragraph( "Embedded content is not included in PDFs.", soft ) );
          return;
        default:
          return;
      }
    } catch ( SecurityException e ) {
      // a refusal, worded for people: what can't be opened and who can give access (CWBA-472)
      LOG.info( "Analytics Studio: dashboard widget '" + Json.text( w, "title", "" ) + "' was refused: " + e.getMessage() );
      cell.addElement( PdfText.paragraph( e.getMessage() == null ? InlineWidgets.NO_ACCESS : e.getMessage(), soft ) );
    } catch ( Exception e ) {
      LOG.warn( "Analytics Studio: dashboard widget '" + Json.text( w, "title", "" ) + "' failed", e );
      cell.addElement( PdfText.paragraph( "Could not render this widget: " + ( e.getMessage() == null ? e.getClass().getSimpleName()
        : e.getMessage() ), soft ) );
    }
  }

  /**
   * A widget's narrative caption (CWBA-153), as the browser shows it: the facts from its rows in the template, or
   * worded by the assistant when the widget asks for it, it's on, and its wording keeps to the facts' numbers.
   */
  static String insight( JsonNode cfg, JsonNode file, TableData t, Set<String> additive ) {
    String unit = Json.text( cfg, "unit", null );
    String measure = Json.text( file.path( "measures" ).path( 0 ), "caption", "" );
    java.util.Set<String> captions = new java.util.HashSet<>();
    file.path( "measures" ).forEach( m -> captions.add( Json.text( m, "caption", "" ) ) );
    boolean adds = !t.truncated && t.labelColumns < t.headers.size() && additive.contains( columnKey( t, Math.max( 0, t.labelColumns ) ) );
    List<Map<String, Object>> facts = Insights.facts( Insights.fromTableData( t, captions ), unit, Insights.addsUp( t ), adds );
    if ( facts.isEmpty() ) {
      return "";
    }
    String template = Insights.phrase( facts, measure, unit );
    if ( !"assistant".equals( Json.text( cfg, "style", "facts" ) ) ) {
      return template;
    }
    try {
      WidgetAssistant.Settings s = WidgetAssistantResource.SETTINGS.trusted()
        ? WidgetAssistant.Settings.parse( WidgetAssistantResource.SETTINGS.read() ) : WidgetAssistant.Settings.parse( null );
      if ( !s.ready() || !s.insightsSendData ) {
        return template;
      }
      String worded = WidgetAssistant.insight( WidgetAssistantResource.model( s ), measure, unit, Json.MAPPER.valueToTree( facts ), template );
      return worded == null ? template : worded;
    } catch ( Exception e ) {
      LOG.warn( "Dashboard PDF: the assistant couldn't word an insight; using the template", e );
      return template;
    }
  }

  /** A chart that can't be drawn says so above its table. */
  static final String TABLE_INSTEAD = "This chart is shown as a table in this PDF.";
  /** The chart types that add a measure's values up (needsSums in chart.ts). */
  private static final Set<String> SUMS = Set.of( "pctColumn", "pctBar", "waterfall" );

  private static boolean hasData( TableData t ) {
    return t.rows.stream().anyMatch( r -> r.kind == TableData.RowKind.DATA );
  }

  /** The chart type the widget shows: its own override, else the document's. */
  /** Okabe–Ito, as PALETTES.colorblind in chart.ts (CWBA-167). */
  static final List<Color> COLORBLIND = List.of( new Color( 0x0072B2 ), new Color( 0xE69F00 ), new Color( 0x009E73 ), new Color( 0xCC79A7 ),
    new Color( 0x56B4E9 ), new Color( 0xD55E00 ), new Color( 0xF0E442 ), new Color( 0x000000 ) );

  /**
   * The series colours of the dashboard's charts, as on screen: the palette the dashboard picks (CWBA-167), else its
   * brand theme's chart colours (CWBA-796); null for each chart's usual ones.
   */
  List<Color> seriesColors( JsonNode dash ) {
    if ( "colorblind".equals( Json.text( dash, "palette", "" ) ) ) {
      return COLORBLIND;
    }
    return theme.chart() == null || theme.chart().isEmpty() ? null : theme.chart();
  }

  private static String override( JsonNode w, TableData t ) {
    String o = Json.text( w, "viewOverride", null );
    return o != null ? o : t.view;
  }

  /** Text widget markdown subset: # / ## headings, bullet lists, **bold** markers dropped. */
  private static void text( PdfPCell cell, String block ) {
    Font body = FontFactory.getFont( FontFactory.HELVETICA, 9, Font.NORMAL, TableRenderer.INK );
    String plain = block.replaceAll( "\\*\\*([^*]+)\\*\\*", "$1" ).replaceAll( "\\*([^*]+)\\*", "$1" );
    if ( plain.startsWith( "# " ) ) {
      cell.addElement( PdfText.paragraph( plain.substring( 2 ), FontFactory.getFont( FontFactory.HELVETICA_BOLD, 14, Font.NORMAL,
        TableRenderer.INK ) ) );
    } else if ( plain.startsWith( "## " ) ) {
      cell.addElement( PdfText.paragraph( plain.substring( 3 ), FontFactory.getFont( FontFactory.HELVETICA_BOLD, 11, Font.NORMAL,
        TableRenderer.INK ) ) );
    } else {
      Paragraph p = PdfText.paragraph( plain.replaceAll( "(?m)^[-*] ", "• " ), body );
      p.setSpacingAfter( 4 );
      cell.addElement( p );
    }
  }

  static String interpolate( String text, StudioParams params ) {
    Matcher m = PLACEHOLDER.matcher( text );
    StringBuilder sb = new StringBuilder();
    while ( m.find() ) {
      List<StudioParams.Value> vals = params.get( m.group( 1 ) );
      List<String> caps = new ArrayList<>();
      if ( vals != null ) {
        vals.forEach( v -> caps.add( v.c ) );
      }
      m.appendReplacement( sb, Matcher.quoteReplacement( caps.isEmpty() ? "All" : String.join( ", ", caps ) ) );
    }
    m.appendTail( sb );
    return sb.toString();
  }

  /** One tile per numeric column: the single row's value, else the grand total, else the sum. */
  /**
   * The text at the foot of every page (CWBA-143): when the PDF ran, how current its data is, when the source was
   * last loaded (CWBA-189, when known), the page number.
   */
  static String footerText( Date runAt, Date dataAsOf, Date sourceLoaded, int page ) {
    SimpleDateFormat f = new SimpleDateFormat( "yyyy-MM-dd HH:mm" );
    return "Run " + f.format( runAt ) + ( dataAsOf == null ? "" : "  ·  Data as of " + f.format( dataAsOf ) )
      + ( sourceLoaded == null ? "" : "  ·  Source loaded " + f.format( sourceLoaded ) ) + "  ·  Page " + page;
  }

  /** Writes {@link #footerText} under each page's content. */
  private final class Footer extends PdfPageEventHelper {
    private final Date runAt;
    private final Font font = FontFactory.getFont( FontFactory.HELVETICA, 7, Font.NORMAL, TableRenderer.SOFT );

    Footer( Date runAt ) {
      this.runAt = runAt;
    }

    @Override
    public void onEndPage( PdfWriter writer, Document document ) {
      Rectangle page = document.getPageSize();
      ColumnText.showTextAligned( writer.getDirectContent(), Element.ALIGN_RIGHT,
        new Phrase( footerText( runAt, dataAsOf, sourceLoaded, writer.getPageNumber() ), font ), page.getRight( 28 ), page.getBottom( 18 ), 0 );
    }
  }

  /** A saved analysis's query built for this widget, or null when the saved one has to do; the log says why. */
  private JsonNode rebuilt( JsonNode w, JsonNode file, JsonNode dash ) {
    String what = "widget " + Json.text( w, "id", "" ) + " runs the query saved for it, because it couldn't be built again";
    try {
      return InlineWidgets.savedAnalysis( w, file, dash, cubes, today );
    } catch ( InlineWidgets.Refused e ) {
      LOG.info( what + ": " + e.getMessage() );
    } catch ( Exception | LinkageError e ) {
      LOG.warn( what, e );
    }
    return null;
  }

  /** The cubes, each described once per run. */
  private static BuilderResource.Cubes once( BuilderResource.Cubes cubes ) {
    Map<List<String>, JsonNode> seen = new HashMap<>();
    return new BuilderResource.Cubes() {
      @Override
      public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
        JsonNode known = seen.get( List.of( catalog, cube ) );
        if ( known == null ) {
          known = cubes.describe( catalog, cube );
          seen.put( List.of( catalog, cube ), known );
        }
        return known;
      }

      @Override
      public JsonNode run( String catalog, String mdx ) throws PluginQueries.Failure {
        return cubes.run( catalog, mdx );
      }
    };
  }

  /**
   * The row axis of a KPI tile's query: its time level, or none for a total. The level asks for captions with their
   * year ("May 2005", CWBA-850), so the tile's period reads as it does in the browser (periodCaption in kpi.ts).
   */
  static ArrayNode kpiRows( JsonNode kpi ) {
    ArrayNode rows = JsonNodeFactory.instance.arrayNode();
    String level = kpi.path( "compareLevel" ).asText( "" );
    int cut = level.lastIndexOf( "].[" );
    if ( cut > 0 ) {
      rows.addObject().put( "level", level ).put( "hierarchy", level.substring( 0, cut + 1 ) ).put( "caption", level.substring( cut + 3, level.length() - 1 ) )
        .put( "withYear", true );
    }
    return rows;
  }

  /**
   * The columns of an analysis whose rows may be added up to a total (CWBA-411): its stored sums and counts, as the
   * owner's cube describes them, under their own name and the one they have when limited to the dashboard period. Empty
   * when the cube can't be read: what isn't known to add up isn't added up.
   */
  private Set<String> additiveColumns( JsonNode file ) {
    Set<String> out = new HashSet<>();
    try {
      CubeModel cube = new CubeModel( cubes.describe( Json.text( file, "catalog", "" ), Json.text( file, "cube", "" ) ) );
      for ( JsonNode m : file.path( "measures" ) ) {
        String base = Json.text( m, "base", "" );
        String aggregator = cube.measureAggregators.getOrDefault( base, "" ).toUpperCase( Locale.ROOT );
        if ( "base".equals( Json.text( m, "kind", "" ) ) && ( "SUM".equals( aggregator ) || "COUNT".equals( aggregator ) ) ) {
          out.add( base );
          out.add( "[Measures].[__" + Json.text( m, "id", "" ).replace( "]", "]]" ) + "]" );
        }
      }
    } catch ( Exception | LinkageError e ) {
      LOG.warn( "the cube " + Json.text( file, "cube", "" ) + " couldn't be described, so its rows aren't added up: " + e );
    }
    return out;
  }

  /** Whether tiles would have to add up rows: several, and no total from the cube. */
  private static boolean addsRows( TableData t ) {
    return t.rows.stream().filter( r -> r.kind == TableData.RowKind.DATA ).count() > 1 && t.rows.stream().noneMatch( r -> r.kind == TableData.RowKind.TOTAL );
  }

  /**
   * One tile per value column: its single row, the cube's total, or the sum of the rows when the column is one of
   * {@code additive} and every row is there; else a dash, since adding up averages or ratios gives a wrong number.
   */
  static PdfPTable kpiTiles( TableData t, Set<String> additive ) {
    List<Integer> cols = new ArrayList<>();
    for ( int i = t.labelColumns; i < t.headers.size(); i++ ) {
      if ( Boolean.TRUE.equals( t.numeric.get( i ) ) ) {
        cols.add( i );
      }
    }
    Font label = FontFactory.getFont( FontFactory.HELVETICA_BOLD, 7, Font.NORMAL, TableRenderer.SOFT );
    Font big = FontFactory.getFont( FontFactory.HELVETICA_BOLD, 18, Font.NORMAL, TableRenderer.INK );
    PdfPTable tiles = new PdfPTable( Math.max( 1, Math.min( 4, cols.size() ) ) );
    tiles.setWidthPercentage( 100 );
    List<TableData.Row> data = new ArrayList<>();
    TableData.Row total = null;
    for ( TableData.Row r : t.rows ) {
      if ( r.kind == TableData.RowKind.DATA ) {
        data.add( r );
      } else if ( r.kind == TableData.RowKind.TOTAL ) {
        total = r;
      }
    }
    for ( int c : cols ) {
      String value;
      if ( data.size() == 1 ) {
        value = data.get( 0 ).cells.get( c );
      } else if ( total != null && c < total.cells.size() && !total.cells.get( c ).isEmpty() ) {
        value = total.cells.get( c );
      } else if ( !data.isEmpty() && !t.truncated && additive.contains( columnKey( t, c ) ) ) {
        double sum = 0;
        for ( TableData.Row r : data ) {
          Object v = c < r.raw.size() ? r.raw.get( c ) : null;
          sum += v instanceof Number ? ( (Number) v ).doubleValue() : 0;
        }
        value = AlertRule.fmt( sum );
      } else {
        value = "—";
      }
      PdfPCell tile = new PdfPCell();
      tile.setBorder( Rectangle.BOX );
      tile.setBorderColor( TableRenderer.LINE );
      tile.setBackgroundColor( TILE_BG );
      tile.setPadding( 8 );
      tile.addElement( PdfText.paragraph( t.headers.get( c ).toUpperCase(), label ) );
      tile.addElement( PdfText.paragraph( value == null || value.isEmpty() ? "—" : value, big ) );
      tiles.addCell( tile );
    }
    tiles.completeRow();
    return tiles;
  }

  /** What a column measures; a comparison column adds up like the one it compares, a change in percent ("delta:") never. */
  private static String columnKey( TableData t, int c ) {
    String key = c < t.keys.size() && t.keys.get( c ) != null ? t.keys.get( c ) : "";
    return key.startsWith( "cmp:" ) ? key.substring( 4 ) : key;
  }

  /** Reads a Studio JSON document from the repository as the current (schedule owner's) session. */
  public static JsonNode readRepositoryJson( String path ) throws Exception {
    if ( path.toLowerCase( java.util.Locale.ROOT ).endsWith( ".prpt" ) ) {
      return readPrpt( path, req -> PluginQueries.run( "prpt", req ) );
    }
    IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class, PentahoSessionHolder.getSession() );
    RepositoryFile f = repo.getFile( path );
    if ( f == null ) {
      throw new Json.BadRequest( path + " was not found (moved, deleted, or not shared with the schedule's owner)" );
    }
    SimpleRepositoryFileData data = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class );
    try ( InputStream in = data.getInputStream() ) {
      return Json.parse( new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    }
  }

  /** What a report widget on a .prpt shows when the report has no Quick settings it can use (as in the browser). */
  static final String NO_QUICK_SETTINGS =
    "This report was made or changed in Designer, so it can't show as a table here. Show it with a Pentaho content widget instead.";

  interface PrptReader {
    String read( String requestJson ) throws PluginQueries.Failure;
  }

  /**
   * A report widget on a .prpt (CWBA-706): its Quick settings, from Studio Reporting's {@code prpt.query} bean, read
   * with the schedule owner's access. They run as a saved .xtable does.
   */
  static JsonNode readPrpt( String path, PrptReader reporting ) {
    try {
      return Json.parse( reporting.read( Json.MAPPER.createObjectNode().put( "path", path ).toString() ) );
    } catch ( PluginQueries.Failure e ) {
      if ( e.status == 501 ) {
        throw new Json.BadRequest( "Studio Reporting isn't installed, so " + path + " can't be shown" );
      }
      if ( e.status == 403 || String.valueOf( e.getMessage() ).startsWith( "No such report" ) ) {
        throw new Json.BadRequest( path + " was not found (moved, deleted, or not shared with the schedule's owner)" );
      }
      throw new Json.BadRequest( NO_QUICK_SETTINGS );
    }
  }
}
