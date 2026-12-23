package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The PDF chart kernel (CWBA-165): its sandbox and limits, and the same SVG from Rhino as from Node for every type. */
class ChartKernelTest {
  static final File PARITY = new File( "../frontend/dist-kernel-parity" );
  private static final ObjectMapper JSON = new ObjectMapper();

  private static ChartKernel kernel() {
    return new ChartKernel( ChartKernel.Limits.defaults(), System::nanoTime );
  }

  private static boolean built() {
    return ChartKernel.class.getResource( ChartKernel.RESOURCE ) != null;
  }

  @Test
  void scriptsReachNoJava() {
    ChartKernel k = kernel();
    for ( String name : new String[] { "java", "javax", "Packages", "importPackage", "importClass", "JavaImporter", "JavaAdapter", "getClass", "org",
      "com", "load", "print", "readFile", "runCommand" } ) {
      assertEquals( "undefined", k.evaluate( "typeof " + name ), name );
    }
    // nor through the back doors scripts use to get at the global object
    assertEquals( "undefined", k.evaluate( "typeof (function(){ return this; })().java" ) );
    assertEquals( "undefined", k.evaluate( "typeof Function('return this')().Packages" ) );
    assertThrows( RuntimeException.class, () -> k.evaluate( "java.lang.Runtime.getRuntime()" ) );
    assertThrows( RuntimeException.class, () -> k.evaluate( "importPackage(java.io)" ) );
    assertThrows( RuntimeException.class, () -> k.evaluate( "Packages.java.lang.System.exit(1)" ) );
    // and no Java class is visible even to Rhino itself
    ChartKernel.Factory f = new ChartKernel.Factory( ChartKernel.Limits.defaults(), System::nanoTime );
    org.mozilla.javascript.Context cx = f.enterContext();
    try {
      assertTrue( !ChartKernel.Factory.NO_CLASSES.visibleToScripts( "java.lang.Runtime" ) );
      assertTrue( !ChartKernel.Factory.NO_CLASSES.visibleToScripts( "java.lang.String" ) );
      // the shutter is set (Rhino refuses to replace one)
      assertThrows( SecurityException.class, () -> cx.setClassShutter( name -> true ) );
      assertEquals( -1, cx.getOptimizationLevel() );
    } finally {
      org.mozilla.javascript.Context.exit();
    }
  }

  @Test
  void eachRunHasAFreshScope() {
    ChartKernel k = kernel();
    k.evaluate( "globalThis.leak = 'secret'; Object.prototype.polluted = 1; Array.prototype.push = null;" );
    assertEquals( "undefined", k.evaluate( "typeof leak" ) );
    assertEquals( "undefined", k.evaluate( "typeof ({}).polluted" ) );
    assertEquals( "function", k.evaluate( "typeof [].push" ) );
  }

  @Test
  void stopsAtTheInstructionLimitEvenWhenTheScriptCatches() {
    ChartKernel k = new ChartKernel( new ChartKernel.Limits( 1, 0, 60_000, 1_000_000, 50_000 ), System::nanoTime );
    ChartKernel.Limit e = assertThrows( ChartKernel.Limit.class, () -> k.evaluate( "for (;;) { try { for (;;) {} } catch (e) {} finally { } }" ) );
    assertTrue( e.getMessage().contains( "pdf-chart-max-instructions" ) );
  }

  @Test
  void stopsAtTheTimeLimit() {
    AtomicLong now = new AtomicLong();
    // every look at the clock is a second later
    ChartKernel k = new ChartKernel( new ChartKernel.Limits( 1, 0, 3_000, 4_000_000_000L, 50_000 ), () -> now.addAndGet( 1_000_000_000L ) );
    ChartKernel.Limit e = assertThrows( ChartKernel.Limit.class, () -> k.evaluate( "while (true) {}" ) );
    assertTrue( e.getMessage().contains( "pdf-chart-timeout-seconds" ) );
  }

  @Test
  void tooManyCellsOrNoFreeEngineGiveTheTable() throws Exception {
    ChartKernel k = new ChartKernel( new ChartKernel.Limits( 1, 0, 10_000, 2_000_000_000L, 50_000 ), System::nanoTime );
    long t = System.nanoTime();
    assertNull( k.render( "{}", 50_001 ) );
    k.turns().acquire();
    try {
      assertNull( k.render( "{}", 10 ) );
    } finally {
      k.turns().release();
    }
    assertTrue( System.nanoTime() - t < 2_000_000_000L, "neither waits" );
    assertEquals( ChartKernel.Limits.defaults().maxCells, 50_000 );
  }

  @Test
  void aBrokenInputGivesTheTable() {
    Assumptions.assumeTrue( built(), "the chart kernel isn't built (frontend: node scripts/build-chart-kernel.mjs)" );
    ChartKernel k = kernel();
    assertNull( k.render( "not json", 1 ) );
    assertEquals( 2, k.turns().availablePermits(), "the engine is given back" );
  }

  /** Rhino draws each chart type exactly as Node does from the same kernel; the timings go into the PR. */
  @Test
  void everyChartTypeAsInNode() throws Exception {
    Assumptions.assumeTrue( built() && PARITY.isDirectory(), "the chart kernel isn't built (frontend: node scripts/build-chart-kernel.mjs)" );
    File[] inputs = PARITY.listFiles( f -> f.getName().endsWith( ".json" ) );
    assertNotNull( inputs );
    Arrays.sort( inputs, Comparator.comparing( File::getName ) );
    assertTrue( inputs.length >= 26, "one fixture per chart type" );
    ChartKernel k = kernel();
    StringBuilder table = new StringBuilder( "| type | cold ms | warm ms | SVG KB |\n|---|---:|---:|---:|\n" );
    for ( File in : inputs ) {
      String type = in.getName().replace( ".json", "" );
      String input = withMap( Files.readString( in.toPath() ) );
      long t0 = System.nanoTime();
      String svg = k.render( input, 100 );
      long cold = System.nanoTime() - t0;
      assertNotNull( svg, type );
      String node = Files.readString( new File( PARITY, type + ".svg" ).toPath() );
      if ( !rounded( node ).equals( rounded( svg ) ) ) {
        Files.writeString( new File( "target", "rhino-" + type + ".svg" ).toPath(), svg );
      }
      assertEquals( rounded( node ), rounded( svg ), type + ": Rhino's SVG differs from Node's (target/rhino-" + type + ".svg)" );
      long warm = Long.MAX_VALUE;
      for ( int i = 0; i < 3; i++ ) {
        long t = System.nanoTime();
        k.render( input, 100 );
        warm = Math.min( warm, System.nanoTime() - t );
      }
      table.append( String.format( "| %s | %d | %d | %.1f |%n", type, cold / 1_000_000, warm / 1_000_000, svg.length() / 1024.0 ) );
    }
    assertEquals( "6.1.0", k.echartsVersion() );
    System.out.println( "PDF chart timings (CWBA-165), ECharts " + k.echartsVersion() + ":\n" + table );
  }

  /** Numbers to 6 decimals: Java's and V8's Math.sin and the like can differ in the last digit of a double. */
  static String rounded( String svg ) {
    return java.util.regex.Pattern.compile( "(\\d+\\.\\d{6})\\d+" ).matcher( svg ).replaceAll( "$1" );
  }

  /** The fixture with the map it names, as DashboardRenderer adds it. */
  static String withMap( String fixture ) throws Exception {
    ObjectNode o = (ObjectNode) JSON.readTree( fixture );
    String needs = o.path( "needs" ).asText( "" );
    o.remove( "needs" );
    if ( !needs.isEmpty() ) {
      String kind = needs.startsWith( "region:" ) ? "region" : needs;
      String country = needs.startsWith( "region:" ) ? needs.substring( 7 ) : null;
      ObjectNode map = o.putObject( "map" );
      map.put( "kind", kind );
      if ( country != null ) {
        map.put( "country", country );
      }
      map.set( "topology", JSON.readTree( ChartKernel.mapTopology( kind, country ) ) );
    }
    return JSON.writeValueAsString( o );
  }
}
