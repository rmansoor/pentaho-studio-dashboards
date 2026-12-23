package org.pentaho.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.mozilla.javascript.Callable;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Draws a dashboard PDF's charts as the browser does (CWBA-165): the chart code and the ECharts the browser runs,
 * bundled into one script (frontend/src/pdfcharts/kernel.ts, built by scripts/build-chart-kernel.mjs), run here by
 * Rhino, give the chart as SVG; {@link SvgPdf} draws that into the PDF.
 *
 * <p>The script sees nothing of the server. Rhino runs it interpreted, so the instruction observer really fires, with
 * the safe standard objects only (no {@code java}, {@code Packages} or {@code importPackage}) and a class shutter that
 * lets no Java class be reached. Each render gets a fresh scope that is dropped afterwards, so nothing one chart
 * leaves behind is seen by the next, whoever it is for. A render stops after a set number of instructions or a set
 * time, whichever comes first; at most a set number run at once, and a PDF that waits too long for its turn, or whose
 * chart has too many cells, gets the table instead. Every way of not drawing returns {@code null} and the caller shows
 * the table.
 */
public final class ChartKernel {
  private static final Log LOG = LogFactory.getLog( ChartKernel.class );
  static final String RESOURCE = "/org/pentaho/studio/dashboards/kernel/chart-kernel.js";
  static final String MAPS = "/org/pentaho/studio/dashboards/kernel/maps/";

  /** The settings (settings.xml), with their defaults. */
  public static final class Limits {
    public final int engines;
    public final long waitMillis;
    public final long timeoutMillis;
    public final long instructions;
    public final long maxCells;

    public Limits( int engines, long waitMillis, long timeoutMillis, long instructions, long maxCells ) {
      this.engines = Math.max( 1, engines );
      this.waitMillis = Math.max( 0, waitMillis );
      this.timeoutMillis = Math.max( 100, timeoutMillis );
      this.instructions = Math.max( 1_000_000, instructions );
      this.maxCells = Math.max( 1, maxCells );
    }

    static Limits defaults() {
      return new Limits( 2, 10_000, 10_000, 2_000_000_000L, 50_000 );
    }

    static Limits fromSettings() {
      Limits d = defaults();
      return new Limits( (int) setting( "pdf-chart-engines", d.engines ), setting( "pdf-chart-wait-seconds", d.waitMillis / 1000 ) * 1000,
        setting( "pdf-chart-timeout-seconds", d.timeoutMillis / 1000 ) * 1000, setting( "pdf-chart-max-instructions", d.instructions ),
        setting( "pdf-chart-max-cells", d.maxCells ) );
    }

    private static long setting( String key, long fallback ) {
      try {
        return Long.parseLong( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, key, String.valueOf( fallback ) ).trim() );
      } catch ( RuntimeException | LinkageError e ) { // (no platform: tests)
        return fallback;
      }
    }
  }

  /** Why a chart wasn't drawn; each is logged once per server run, then only at debug level. */
  enum Skip { TOO_MANY_CELLS, BUSY, TOO_SLOW, FAILED }

  private static volatile ChartKernel shared;

  /** The server's kernel, made on first use with the settings as they are then. */
  public static ChartKernel get() {
    ChartKernel k = shared;
    if ( k == null ) {
      synchronized ( ChartKernel.class ) {
        if ( shared == null ) {
          shared = new ChartKernel( Limits.fromSettings(), System::nanoTime );
        }
        k = shared;
      }
    }
    return k;
  }

  private final Limits limits;
  private final Semaphore turns;
  private final Factory factory;
  private final Set<Skip> logged = ConcurrentHashMap.newKeySet();
  private volatile Script script;
  private volatile String echartsVersion;

  ChartKernel( Limits limits, LongSupplier clock ) {
    this.limits = limits;
    this.turns = new Semaphore( limits.engines, true );
    this.factory = new Factory( limits, clock );
  }

  Limits limits() {
    return limits;
  }

  /** The kernel's ECharts version ("6.1.0"), once it has been loaded; null before. */
  public String echartsVersion() {
    return echartsVersion;
  }

  /**
   * The chart as SVG, or null when it isn't drawn (and the caller shows the table).
   *
   * @param input the kernel's input as JSON (kernel.ts KernelInput)
   * @param cells how many cells the chart's data has, checked against the limit before anything runs
   */
  public String render( String input, long cells ) {
    if ( cells > limits.maxCells ) {
      skip( Skip.TOO_MANY_CELLS, cells + " cells, more than pdf-chart-max-cells (" + limits.maxCells + ")", null );
      return null;
    }
    boolean turn;
    try {
      turn = turns.tryAcquire( limits.waitMillis, TimeUnit.MILLISECONDS );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      return null;
    }
    if ( !turn ) {
      skip( Skip.BUSY, "no chart engine was free within pdf-chart-wait-seconds (" + limits.waitMillis / 1000 + ")", null );
      return null;
    }
    try {
      return run( input );
    } catch ( Limit e ) {
      skip( Skip.TOO_SLOW, e.getMessage(), null );
      return null;
    } catch ( RuntimeException | IOException | StackOverflowError e ) {
      skip( Skip.FAILED, "the chart script failed", e );
      return null;
    } finally {
      turns.release();
    }
  }

  private void skip( Skip why, String detail, Throwable e ) {
    String msg = "A dashboard PDF shows a chart as a table: " + detail;
    if ( logged.add( why ) ) {
      LOG.warn( msg + ( why == Skip.FAILED ? "" : " (logged once; later ones at debug level)" ), e );
    } else if ( LOG.isDebugEnabled() ) {
      LOG.debug( msg, e );
    }
  }

  private String run( String input ) throws IOException {
    Context cx = factory.enterContext();
    try {
      Script s = script( cx );
      factory.start( cx );
      // A fresh scope per render: the standard objects (the safe ones: no Java), then the kernel itself
      ScriptableObject scope = cx.initSafeStandardObjects();
      s.exec( cx, scope );
      Scriptable charts = (Scriptable) ScriptableObject.getProperty( scope, "HelixCharts" );
      Callable fn = (Callable) ScriptableObject.getProperty( charts, "render" );
      Object out = fn.call( cx, scope, charts, new Object[] { input } );
      if ( echartsVersion == null ) {
        echartsVersion = Context.toString( ScriptableObject.getProperty( charts, "echartsVersion" ) );
      }
      return Context.toString( out );
    } finally {
      Context.exit();
    }
  }

  /** Runs a script as a render runs the kernel: same limits, fresh safe scope (the sandbox tests). */
  Object evaluate( String source ) {
    Context cx = factory.enterContext();
    try {
      factory.start( cx );
      ScriptableObject scope = cx.initSafeStandardObjects();
      return Context.toString( cx.evaluateString( scope, source, "test", 1, null ) );
    } finally {
      Context.exit();
    }
  }

  Semaphore turns() {
    return turns;
  }

  /** The kernel, compiled once; a script compiled for the interpreter runs in any scope, on any thread. */
  private Script script( Context cx ) throws IOException {
    Script s = script;
    if ( s == null ) {
      synchronized ( this ) {
        if ( script == null ) {
          try ( InputStream in = ChartKernel.class.getResourceAsStream( RESOURCE ) ) {
            if ( in == null ) {
              throw new IOException( "The chart kernel is missing from the plugin: " + RESOURCE );
            }
            script = cx.compileString( new String( in.readAllBytes(), StandardCharsets.UTF_8 ), "chart-kernel.js", 1, null );
          }
        }
        s = script;
      }
    }
    return s;
  }

  /** A map's topology, as the browser loads it: world, us, or a country's regions by ISO code; null if there's none. */
  static String mapTopology( String kind, String country ) throws IOException {
    String path;
    if ( "world".equals( kind ) || "us".equals( kind ) ) {
      path = MAPS + kind + ".json";
    } else if ( "region".equals( kind ) && country != null && country.matches( "[A-Z]{2}" ) ) {
      path = MAPS + "admin1/" + country + ".json";
    } else {
      return null;
    }
    try ( InputStream in = ChartKernel.class.getResourceAsStream( path ) ) {
      return in == null ? null : new String( in.readAllBytes(), StandardCharsets.UTF_8 );
    }
  }

  /**
   * A render that ran out of instructions or time. An Error, not an exception: Rhino lets a script neither catch it nor
   * run its finally blocks, so the script can't carry on past the limit.
   */
  static final class Limit extends Error {
    Limit( String message ) {
      super( message, null, false, false );
    }
  }

  /** Rhino as the kernel runs: interpreted, no Java reachable, and stopped at the limits. */
  static final class Factory extends ContextFactory {
    /** No Java class is visible to scripts. */
    static final org.mozilla.javascript.ClassShutter NO_CLASSES = name -> false;
    private static final int EVERY = 100_000;
    private final Limits limits;
    private final LongSupplier clock;

    Factory( Limits limits, LongSupplier clock ) {
      this.limits = limits;
      this.clock = clock;
    }

    @Override
    protected Context makeContext() {
      Context cx = super.makeContext();
      cx.setLanguageVersion( Context.VERSION_ES6 );
      cx.setOptimizationLevel( -1 );
      cx.setMaximumInterpreterStackDepth( 10_000 );
      cx.setInstructionObserverThreshold( EVERY );
      cx.setClassShutter( NO_CLASSES );
      return cx;
    }

    void start( Context cx ) {
      cx.putThreadLocal( Budget.class, new Budget( clock.getAsLong() + limits.timeoutMillis * 1_000_000L ) );
    }

    @Override
    protected void observeInstructionCount( Context cx, int count ) {
      Budget b = (Budget) cx.getThreadLocal( Budget.class );
      if ( b == null ) {
        return;
      }
      b.used += count;
      if ( b.used > limits.instructions ) {
        throw new Limit( "the chart took more than pdf-chart-max-instructions (" + limits.instructions + ")" );
      }
      if ( clock.getAsLong() > b.deadline ) {
        throw new Limit( "the chart took longer than pdf-chart-timeout-seconds (" + limits.timeoutMillis / 1000 + ")" );
      }
    }

    @Override
    protected boolean hasFeature( Context cx, int featureIndex ) {
      // No E4X, and a script may not catch the Java errors that stop it (Limit); the rest as Rhino's defaults
      if ( featureIndex == Context.FEATURE_E4X || featureIndex == Context.FEATURE_ENHANCED_JAVA_ACCESS ) {
        return false;
      }
      return super.hasFeature( cx, featureIndex );
    }
  }

  private static final class Budget {
    final long deadline;
    long used;

    Budget( long deadline ) {
      this.deadline = deadline;
    }
  }
}
