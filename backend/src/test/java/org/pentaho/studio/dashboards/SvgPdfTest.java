package org.pentaho.studio.dashboards;

import com.lowagie.text.Document;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Chart SVG into PDF (CWBA-165): untrusted SVG is refused, labels come out as written, every chart type draws. */
class SvgPdfTest {
  private static final String HEAD = "<svg width=\"200\" height=\"100\" xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\">";

  /** The SVGs drawn into a one-page PDF, and that page's text. */
  private static String pdfText( List<String> svgs ) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Document d = new Document( PageSize.A4 );
    PdfWriter w = PdfWriter.getInstance( d, out );
    d.open();
    for ( String svg : svgs ) {
      PdfTemplate tp = SvgPdf.draw( w.getDirectContent(), svg );
      Image img = Image.getInstance( tp );
      img.scaleToFit( 500, 250 );
      d.add( img );
    }
    d.close();
    String keep = System.getProperty( "svgpdf.out" ); // to look at: -Dsvgpdf.out=/path/charts.pdf
    if ( keep != null && svgs.size() > 1 ) {
      Files.write( new File( keep ).toPath(), out.toByteArray() );
    }
    PdfReader r = new PdfReader( out.toByteArray() );
    StringBuilder text = new StringBuilder();
    for ( int p = 1; p <= r.getNumberOfPages(); p++ ) {
      text.append( new PdfTextExtractor( r ).getTextFromPage( p ) ).append( '\n' );
    }
    return text.toString();
  }

  @Test
  void labelsComeOutAsWritten() throws Exception {
    String svg = HEAD + "<rect width=\"200\" height=\"100\" fill=\"#eee\"/>"
      + "<text dominant-baseline=\"central\" text-anchor=\"middle\" style=\"font-size:12px;\" transform=\"translate(100 20)\" fill=\"#333\">Q1 &lt;draft&gt;</text>"
      + "<text text-anchor=\"start\" style=\"font-size:12px;\" x=\"4\" y=\"50\" fill=\"rgba(0,0,0,0.5)\">Q2 &amp; Q3</text>"
      + "<text text-anchor=\"end\" style=\"font-size:12px;font-weight:bold\" transform=\"matrix(0.7 -0.7 0.7 0.7 190 90)\" fill=\"#000\" stroke=\"#fff\" "
      + "stroke-width=\"2\" paint-order=\"stroke\">Q4 ]]&gt;</text></svg>";
    String text = pdfText( List.of( svg ) );
    assertTrue( text.contains( "Q1 <draft>" ), text );
    assertTrue( text.contains( "Q2 & Q3" ), text );
    assertTrue( text.contains( "Q4 ]]>" ), text );
  }

  @Test
  void refusesWhatCouldReachOutside() {
    Function<String, String> svg = body -> HEAD + body + "</svg>";
    List<String> bad = List.of(
      // entities and DTDs, external or not
      "<?xml version=\"1.0\"?><!DOCTYPE svg [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" + svg.apply( "<text>&x;</text>" ),
      "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">" + svg.apply( "" ),
      svg.apply( "<![CDATA[x]]>" ),
      // links and loads
      svg.apply( "<image width=\"10\" height=\"10\" xlink:href=\"http://example.com/x.png\"/>" ),
      svg.apply( "<image width=\"10\" height=\"10\" href=\"file:///etc/passwd\"/>" ),
      svg.apply( "<use xlink:href=\"other.svg#a\"/>" ),
      svg.apply( "<rect width=\"10\" height=\"10\" fill=\"url(http://example.com/p#g)\"/>" ),
      svg.apply( "<rect width=\"10\" height=\"10\" style=\"fill:url('file:///x#g')\"/>" ),
      svg.apply( "<style/><rect width=\"10\" height=\"10\" style=\"fill:url(http://example.com/p#g)\"/>" ),
      svg.apply( "<linearGradient id=\"g\" xlink:href=\"http://example.com/g.svg#h\"/>" ),
      // scripts and foreign content
      svg.apply( "<script>alert(1)</script>" ),
      svg.apply( "<rect width=\"10\" height=\"10\" onload=\"alert(1)\"/>" ),
      svg.apply( "<foreignObject><div xmlns=\"http://www.w3.org/1999/xhtml\">x</div></foreignObject>" ),
      svg.apply( "<x:thing xmlns:x=\"urn:x\"/>" ),
      "<html xmlns=\"http://www.w3.org/1999/xhtml\"/>" );
    for ( String s : bad ) {
      assertThrows( SvgPdf.Refused.class, () -> pdfText( List.of( s ) ), s );
    }
    // style sheets are dropped unread (ECharts' only say what hovering does)
    assertDoesNotThrow( () -> pdfText( List.of( svg.apply( "<style>@import url(http://example.com/x.css); rect { fill: url(http://example.com/p#g) }</style>" ) ) ) );
    // what ECharts writes: gradients and clip paths referenced inside the document
    assertDoesNotThrow( () -> pdfText( List.of( svg.apply( "<defs><linearGradient id=\"g\"><stop offset=\"0\" stop-color=\"#f00\"/></linearGradient>"
      + "<clipPath id=\"c\"><rect width=\"50\" height=\"50\"/></clipPath></defs><rect width=\"100\" height=\"50\" fill=\"url(#g)\" clip-path=\"url(#c)\"/>" ) ) ) );
  }

  @Test
  void everyChartTypeDraws() throws Exception {
    File dir = ChartKernelTest.PARITY;
    Assumptions.assumeTrue( dir.isDirectory(), "the chart kernel isn't built (frontend: node scripts/build-chart-kernel.mjs)" );
    File[] svgs = dir.listFiles( f -> f.getName().endsWith( ".svg" ) );
    Arrays.sort( svgs, Comparator.comparing( File::getName ) );
    List<String> all = new java.util.ArrayList<>();
    for ( File f : svgs ) {
      all.add( Files.readString( f.toPath() ) );
    }
    long t = System.nanoTime();
    String text = pdfText( all );
    System.out.printf( "%d chart SVGs into one PDF: %d ms%n", all.size(), ( System.nanoTime() - t ) / 1_000_000 );
    // the fixtures' labels, escaped in the SVG, come out as written
    assertTrue( text.contains( "Q1 <draft>" ) && text.contains( "Q2 & Q3" ) && text.contains( "Q4 ]]>" ), text );
  }
}
