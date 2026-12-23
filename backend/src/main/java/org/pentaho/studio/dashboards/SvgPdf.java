package org.pentaho.studio.dashboards;

import com.lowagie.text.Chunk;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfGState;
import com.lowagie.text.pdf.PdfTemplate;
import org.apache.batik.anim.dom.SVGDOMImplementation;
import org.apache.batik.bridge.BridgeContext;
import org.apache.batik.bridge.DocumentLoader;
import org.apache.batik.bridge.EmbededExternalResourceSecurity;
import org.apache.batik.bridge.ExternalResourceSecurity;
import org.apache.batik.bridge.GVTBuilder;
import org.apache.batik.bridge.NoLoadScriptSecurity;
import org.apache.batik.bridge.ScriptSecurity;
import org.apache.batik.bridge.UserAgentAdapter;
import org.apache.batik.gvt.GraphicsNode;
import org.apache.batik.util.ParsedURL;
import org.pentaho.studio.render.PdfText;
import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.AffineTransform;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Draws a chart's SVG (from {@link ChartKernel}) into a PDF as vectors (CWBA-165): Batik draws the shapes, and the
 * texts are written as PDF text in the PDFs' own fonts ({@link PdfText}: Liberation Sans, then the Japanese, Chinese
 * and Korean fonts), so they are sharp, searchable and in any script, whatever fonts the server has.
 *
 * <p>The SVG holds labels from user data, so it is read as untrusted: no DOCTYPE, entities, comments or CDATA (ECharts
 * writes none outside its hover style sheets, which are dropped), no scripts or foreign content, and every link and {@code url(...)} must point inside the document or
 * be a {@code data:} URL; anything else and the chart is not drawn. Batik loads nothing either: its user agent only
 * allows embedded ({@code data:}) resources and no scripts.
 */
public final class SvgPdf {
  static final String SVG_NS = "http://www.w3.org/2000/svg";
  private static final Set<String> REFUSED = Set.of( "script", "foreignObject", "iframe", "animate", "animateMotion", "animateTransform", "set",
    "image", "feImage", "a", "use" );
  private static final Pattern URL = Pattern.compile( "url\\(\\s*['\"]?([^'\")]*)" );
  private static final Pattern STYLE = Pattern.compile( "<style\\b[^>]*>.*?</style>", Pattern.DOTALL );
  private static final Pattern IMPORT = Pattern.compile( "@import", Pattern.CASE_INSENSITIVE );
  private static final Pattern NUMBER = Pattern.compile( "-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?" );
  private static final Pattern FUNCTION = Pattern.compile( "(matrix|translate|scale|rotate)\\s*\\(([^)]*)\\)" );

  private SvgPdf() {
  }

  /** An SVG that may not be drawn. */
  static final class Refused extends Exception {
    Refused( String message ) {
      super( message );
    }
  }

  /** A text of the chart, taken out of the SVG to be written as PDF text. */
  record Text( String text, double x, double y, AffineTransform transform, String anchor, String baseline, float size, boolean bold, Color fill,
               Color stroke, float strokeWidth ) {
  }

  /** The SVG as a template of its own size (its width and height in points); the caller scales it into place. */
  public static PdfTemplate draw( PdfContentByte cb, String svg ) throws Refused {
    Document doc = parse( svg );
    org.w3c.dom.Element root = doc.getDocumentElement();
    float w = (float) length( root.getAttribute( "width" ) );
    float h = (float) length( root.getAttribute( "height" ) );
    if ( !( w > 0 && h > 0 && w < 20_000 && h < 20_000 ) ) {
      throw new Refused( "the chart has no size" );
    }
    List<Text> texts = new ArrayList<>();
    check( root, new AffineTransform(), texts );

    PdfTemplate tp = cb.createTemplate( w, h );
    Graphics2D g = tp.createGraphicsShapes( w, h );
    try {
      shapes( doc ).paint( g );
    } finally {
      g.dispose();
    }
    for ( Text t : texts ) {
      write( tp, t, h );
    }
    return tp;
  }

  /**
   * Parsed with DOCTYPEs and external entities off; only the SVG element at the root. ECharts' style sheets only say
   * what hovering does (in a CDATA section), which a PDF has no use for, so they are left out first.
   */
  static Document parse( String input ) throws Refused {
    String svg = input == null ? null : STYLE.matcher( input ).replaceAll( "" );
    if ( svg == null || svg.contains( "<!" ) || svg.contains( "<?xml-stylesheet" ) ) {
      throw new Refused( "the chart's SVG has a DOCTYPE, comment or CDATA" );
    }
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setNamespaceAware( true );
      f.setFeature( XMLConstants.FEATURE_SECURE_PROCESSING, true );
      f.setFeature( "http://apache.org/xml/features/disallow-doctype-decl", true );
      f.setFeature( "http://xml.org/sax/features/external-general-entities", false );
      f.setFeature( "http://xml.org/sax/features/external-parameter-entities", false );
      f.setFeature( "http://apache.org/xml/features/nonvalidating/load-external-dtd", false );
      f.setXIncludeAware( false );
      f.setExpandEntityReferences( false );
      DocumentBuilder b = f.newDocumentBuilder();
      b.setEntityResolver( ( publicId, systemId ) -> {
        throw new org.xml.sax.SAXException( "no external entities" );
      } );
      b.setErrorHandler( null );
      Document d = b.parse( new InputSource( new StringReader( svg ) ) );
      org.w3c.dom.Element root = d.getDocumentElement();
      if ( !"svg".equals( root.getLocalName() ) || !SVG_NS.equals( root.getNamespaceURI() ) ) {
        throw new Refused( "not an SVG" );
      }
      return d;
    } catch ( Refused e ) {
      throw e;
    } catch ( Exception e ) {
      throw new Refused( "the chart's SVG can't be read: " + e.getMessage() );
    }
  }

  /**
   * Walks the document: refuses what may not be drawn (links out, scripts, foreign content), and takes the texts out
   * (with the transforms of the groups around them), which {@link #write} draws.
   */
  static void check( Node node, AffineTransform outer, List<Text> texts ) throws Refused {
    Node child = node.getFirstChild();
    while ( child != null ) {
      Node next = child.getNextSibling();
      if ( child.getNodeType() == Node.ELEMENT_NODE ) {
        org.w3c.dom.Element e = (org.w3c.dom.Element) child;
        String name = e.getLocalName();
        if ( !SVG_NS.equals( e.getNamespaceURI() ) || REFUSED.contains( name ) ) {
          throw new Refused( "the chart's SVG has a " + name + " element" );
        }
        checkAttributes( e );
        plainColors( e );
        if ( "style".equals( name ) ) {
          checkCss( e.getTextContent() );
        }
        AffineTransform at = new AffineTransform( outer );
        at.concatenate( transform( e.getAttribute( "transform" ) ) );
        if ( "text".equals( name ) ) {
          Text t = text( e, at );
          if ( t != null ) {
            texts.add( t );
          }
          node.removeChild( e );
        } else {
          check( e, at, texts );
        }
      } else if ( child.getNodeType() == Node.PROCESSING_INSTRUCTION_NODE || child.getNodeType() == Node.ENTITY_REFERENCE_NODE ) {
        throw new Refused( "the chart's SVG has a processing instruction or entity" );
      }
      child = next;
    }
  }

  private static void checkAttributes( org.w3c.dom.Element e ) throws Refused {
    NamedNodeMap attrs = e.getAttributes();
    for ( int i = 0; i < attrs.getLength(); i++ ) {
      Node a = attrs.item( i );
      String name = a.getLocalName() == null ? a.getNodeName() : a.getLocalName();
      String value = a.getNodeValue();
      if ( name.startsWith( "on" ) ) {
        throw new Refused( "the chart's SVG has an event handler" );
      }
      if ( "href".equals( name ) && !local( value ) ) {
        throw new Refused( "the chart's SVG links outside itself" );
      }
      checkCss( value );
    }
  }

  /** Colors with alpha (#rrggbbaa, #rgba, rgba()), which Batik can't read, as a color and an opacity. */
  private static void plainColors( org.w3c.dom.Element e ) {
    for ( String[] p : new String[][] { { "fill", "fill-opacity" }, { "stroke", "stroke-opacity" }, { "stop-color", "stop-opacity" } } ) {
      String v = e.getAttribute( p[ 0 ] ).trim().toLowerCase( Locale.ROOT );
      boolean hexAlpha = v.startsWith( "#" ) && ( v.length() == 5 || v.length() == 9 );
      if ( !hexAlpha && !v.startsWith( "rgba" ) ) {
        continue;
      }
      Color c = color( hexAlpha ? hexAlpha( v ) : v, null );
      if ( c == null ) {
        continue;
      }
      e.setAttribute( p[ 0 ], String.format( "#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue() ) );
      double before = e.hasAttribute( p[ 1 ] ) ? Math.max( 0, Math.min( 1, length( e.getAttribute( p[ 1 ] ) ) ) ) : 1;
      e.setAttribute( p[ 1 ], String.valueOf( before * c.getAlpha() / 255.0 ) );
    }
  }

  /** #rgba or #rrggbbaa as rgba(). */
  private static String hexAlpha( String v ) {
    String h = v.length() == 5 ? "" + v.charAt( 1 ) + v.charAt( 1 ) + v.charAt( 2 ) + v.charAt( 2 ) + v.charAt( 3 ) + v.charAt( 3 ) + v.charAt( 4 )
      + v.charAt( 4 ) : v.substring( 1 );
    try {
      return "rgba(" + Integer.parseInt( h.substring( 0, 2 ), 16 ) + "," + Integer.parseInt( h.substring( 2, 4 ), 16 ) + ","
        + Integer.parseInt( h.substring( 4, 6 ), 16 ) + "," + Integer.parseInt( h.substring( 6, 8 ), 16 ) / 255.0 + ")";
    } catch ( NumberFormatException e ) {
      return v;
    }
  }

  private static void checkCss( String css ) throws Refused {
    if ( css == null ) {
      return;
    }
    if ( IMPORT.matcher( css ).find() ) {
      throw new Refused( "the chart's SVG imports a style sheet" );
    }
    Matcher m = URL.matcher( css );
    while ( m.find() ) {
      if ( !local( m.group( 1 ) ) ) {
        throw new Refused( "the chart's SVG links outside itself" );
      }
    }
  }

  /** A reference inside the document, or a data: URL. */
  private static boolean local( String ref ) {
    String r = ref == null ? "" : ref.trim();
    return r.startsWith( "#" ) || r.regionMatches( true, 0, "data:", 0, 5 );
  }

  /** The shapes, drawn by Batik with a user agent that loads nothing from outside the document and runs no scripts. */
  private static GraphicsNode shapes( Document parsed ) throws Refused {
    org.w3c.dom.DOMImplementation impl = SVGDOMImplementation.getDOMImplementation();
    Document svg = impl.createDocument( SVG_NS, "svg", null );
    svg.replaceChild( svg.importNode( parsed.getDocumentElement(), true ), svg.getDocumentElement() );
    UserAgentAdapter ua = new UserAgentAdapter() {
      @Override
      public ExternalResourceSecurity getExternalResourceSecurity( ParsedURL resourceURL, ParsedURL docURL ) {
        return new EmbededExternalResourceSecurity( resourceURL );
      }

      @Override
      public ScriptSecurity getScriptSecurity( String scriptType, ParsedURL scriptURL, ParsedURL docURL ) {
        return new NoLoadScriptSecurity( scriptType );
      }

      @Override
      public void checkLoadExternalResource( ParsedURL resourceURL, ParsedURL docURL ) {
        new EmbededExternalResourceSecurity( resourceURL ).checkLoadExternalResource();
      }

      @Override
      public void checkLoadScript( String scriptType, ParsedURL scriptURL, ParsedURL docURL ) {
        throw new SecurityException( "no scripts" );
      }

      @Override
      public void displayError( Exception ex ) {
        throw new IllegalStateException( ex );
      }
    };
    BridgeContext ctx = new BridgeContext( ua, new DocumentLoader( ua ) );
    ctx.setDynamicState( BridgeContext.STATIC );
    try {
      return new GVTBuilder().build( ctx, svg );
    } catch ( RuntimeException e ) {
      throw new Refused( "the chart's SVG can't be drawn: " + e.getMessage() );
    } finally {
      ctx.dispose();
    }
  }

  // ---------- texts ----------

  private static Text text( org.w3c.dom.Element e, AffineTransform at ) {
    String s = e.getTextContent();
    if ( s == null || s.isBlank() ) {
      return null;
    }
    String style = e.getAttribute( "style" );
    float size = (float) styleLength( style, "font-size", 12 );
    String weight = styleValue( style, "font-weight" );
    boolean bold = weight != null && ( weight.equals( "bold" ) || weight.equals( "bolder" ) || weight.matches( "[6-9]00" ) );
    Color fill = color( attr( e, "fill", "#000" ), attr( e, "fill-opacity", null ) );
    Color stroke = "stroke".equals( e.getAttribute( "paint-order" ) ) || e.hasAttribute( "stroke" ) ? color( attr( e, "stroke", "none" ), null ) : null;
    float strokeWidth = (float) length( attr( e, "stroke-width", "1" ) );
    return new Text( s, length( e.getAttribute( "x" ) ), length( e.getAttribute( "y" ) ), at, attr( e, "text-anchor", "start" ),
      attr( e, "dominant-baseline", "alphabetic" ), size, bold, fill, stroke, strokeWidth );
  }

  private static String attr( org.w3c.dom.Element e, String name, String dflt ) {
    String v = e.getAttribute( name );
    return v == null || v.isEmpty() ? dflt : v;
  }

  /** Writes a text as PDF text, in runs of the fonts that have its characters. */
  static void write( PdfContentByte cb, Text t, float height ) {
    if ( t.fill() == null && t.stroke() == null ) {
      return;
    }
    List<Chunk> runs = new ArrayList<>();
    for ( Element el : PdfText.phrase( t.text(), new Font( Font.HELVETICA, t.size(), t.bold() ? Font.BOLD : Font.NORMAL ) ) ) {
      if ( el instanceof Chunk c && !c.getContent().isEmpty() ) {
        runs.add( c );
      }
    }
    if ( runs.isEmpty() ) {
      return;
    }
    float width = 0;
    float ascent = 0;
    float descent = 0;
    for ( Chunk c : runs ) {
      BaseFont bf = c.getFont().getCalculatedBaseFont( false );
      width += bf.getWidthPoint( c.getContent(), t.size() );
      ascent = Math.max( ascent, bf.getFontDescriptor( BaseFont.ASCENT, t.size() ) );
      descent = Math.min( descent, bf.getFontDescriptor( BaseFont.DESCENT, t.size() ) );
    }
    double dx = switch ( t.anchor() ) {
      case "middle" -> -width / 2;
      case "end" -> -width;
      default -> 0;
    };
    // SVG's y grows downwards, so the baseline is below the middle (central) or the top (hanging) of the text
    double dy = switch ( t.baseline() ) {
      case "central", "middle" -> ( ascent + descent ) / 2;
      case "hanging", "text-before-edge" -> ascent;
      case "text-after-edge", "ideographic" -> descent;
      default -> 0;
    };
    AffineTransform m = new AffineTransform( 1, 0, 0, -1, 0, height ); // the template's y grows upwards
    m.concatenate( t.transform() );
    m.translate( t.x() + dx, t.y() + dy );
    m.scale( 1, -1 ); // letters the right way up
    cb.saveState();
    Color alpha = t.fill() != null ? t.fill() : t.stroke();
    if ( alpha.getAlpha() < 255 ) {
      PdfGState gs = new PdfGState();
      gs.setFillOpacity( alpha.getAlpha() / 255f );
      gs.setStrokeOpacity( alpha.getAlpha() / 255f );
      cb.setGState( gs );
    }
    if ( t.stroke() != null && t.strokeWidth() > 0 ) {
      // the halo ECharts puts behind data labels (paint-order: stroke), then the letters over it
      show( cb, runs, t, m, PdfContentByte.TEXT_RENDER_MODE_STROKE, t.stroke(), t.strokeWidth() );
    }
    if ( t.fill() != null ) {
      boolean fakeBold = t.bold() && runs.stream().anyMatch( c -> c.getFont().getBaseFont() != null );
      show( cb, runs, t, m, fakeBold ? PdfContentByte.TEXT_RENDER_MODE_FILL_STROKE : PdfContentByte.TEXT_RENDER_MODE_FILL, t.fill(),
        fakeBold ? t.size() * 0.04f : 0 );
    }
    cb.restoreState();
  }

  private static void show( PdfContentByte cb, List<Chunk> runs, Text t, AffineTransform m, int mode, Color color, float lineWidth ) {
    cb.beginText();
    cb.setTextRenderingMode( mode );
    if ( mode != PdfContentByte.TEXT_RENDER_MODE_FILL ) {
      cb.setLineWidth( lineWidth );
      cb.setColorStroke( color );
    }
    cb.setColorFill( color );
    cb.setTextMatrix( (float) m.getScaleX(), (float) m.getShearY(), (float) m.getShearX(), (float) m.getScaleY(), (float) m.getTranslateX(),
      (float) m.getTranslateY() );
    for ( Chunk c : runs ) {
      cb.setFontAndSize( c.getFont().getCalculatedBaseFont( false ), t.size() );
      cb.showText( c.getContent() );
    }
    cb.endText();
  }

  // ---------- small parsers ----------

  static AffineTransform transform( String s ) {
    AffineTransform at = new AffineTransform();
    if ( s == null || s.isBlank() ) {
      return at;
    }
    Matcher f = FUNCTION.matcher( s );
    while ( f.find() ) {
      double[] n = numbers( f.group( 2 ) );
      switch ( f.group( 1 ) ) {
        case "matrix" -> {
          if ( n.length == 6 ) {
            at.concatenate( new AffineTransform( n[ 0 ], n[ 1 ], n[ 2 ], n[ 3 ], n[ 4 ], n[ 5 ] ) );
          }
        }
        case "translate" -> at.translate( n.length > 0 ? n[ 0 ] : 0, n.length > 1 ? n[ 1 ] : 0 );
        case "scale" -> at.scale( n.length > 0 ? n[ 0 ] : 1, n.length > 1 ? n[ 1 ] : n.length > 0 ? n[ 0 ] : 1 );
        case "rotate" -> {
          if ( n.length >= 3 ) {
            at.rotate( Math.toRadians( n[ 0 ] ), n[ 1 ], n[ 2 ] );
          } else if ( n.length == 1 ) {
            at.rotate( Math.toRadians( n[ 0 ] ) );
          }
        }
        default -> {
        }
      }
    }
    return at;
  }

  private static double[] numbers( String s ) {
    Matcher m = NUMBER.matcher( s );
    List<Double> out = new ArrayList<>();
    while ( m.find() ) {
      out.add( Double.parseDouble( m.group() ) );
    }
    return out.stream().mapToDouble( Double::doubleValue ).toArray();
  }

  /** A length in px or plain numbers; 0 for none. */
  static double length( String s ) {
    if ( s == null ) {
      return 0;
    }
    Matcher m = NUMBER.matcher( s );
    return m.find() ? Double.parseDouble( m.group() ) : 0;
  }

  private static String styleValue( String style, String key ) {
    if ( style == null ) {
      return null;
    }
    for ( String part : style.split( ";" ) ) {
      int colon = part.indexOf( ':' );
      if ( colon > 0 && part.substring( 0, colon ).trim().equalsIgnoreCase( key ) ) {
        return part.substring( colon + 1 ).trim().toLowerCase( Locale.ROOT );
      }
    }
    return null;
  }

  private static double styleLength( String style, String key, double dflt ) {
    String v = styleValue( style, key );
    double d = v == null ? 0 : length( v );
    return d > 0 ? d : dflt;
  }

  /** #rgb, #rrggbb, rgb(), rgba() and a few names; null for none or what can't be read. */
  static Color color( String s, String opacity ) {
    if ( s == null ) {
      return null;
    }
    String v = s.trim().toLowerCase( Locale.ROOT );
    if ( v.startsWith( "#" ) && ( v.length() == 5 || v.length() == 9 ) ) {
      v = hexAlpha( v );
    }
    Color c = null;
    try {
      if ( v.startsWith( "#" ) && v.length() == 4 ) {
        c = new Color( Integer.parseInt( v.substring( 1, 2 ).repeat( 2 ), 16 ), Integer.parseInt( v.substring( 2, 3 ).repeat( 2 ), 16 ),
          Integer.parseInt( v.substring( 3, 4 ).repeat( 2 ), 16 ) );
      } else if ( v.startsWith( "#" ) && v.length() == 7 ) {
        c = new Color( Integer.parseInt( v.substring( 1 ), 16 ) );
      } else if ( v.startsWith( "rgb" ) ) {
        double[] n = numbers( v );
        if ( n.length >= 3 ) {
          int a = n.length >= 4 ? (int) Math.round( Math.max( 0, Math.min( 1, n[ 3 ] ) ) * 255 ) : 255;
          c = new Color( clamp( n[ 0 ] ), clamp( n[ 1 ] ), clamp( n[ 2 ] ), a );
        }
      } else if ( v.equals( "black" ) ) {
        c = Color.BLACK;
      } else if ( v.equals( "white" ) ) {
        c = Color.WHITE;
      }
    } catch ( NumberFormatException e ) {
      return null;
    }
    if ( c != null && opacity != null && !opacity.isBlank() ) {
      double o = Math.max( 0, Math.min( 1, length( opacity ) ) );
      c = new Color( c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round( c.getAlpha() * o ) );
    }
    return c;
  }

  private static int clamp( double v ) {
    return (int) Math.max( 0, Math.min( 255, Math.round( v ) ) );
  }
}
