/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryRequest;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.studio.util.Json;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Which dashboards and saved analyses use each catalog metric (CWBA-803, CWBA-814).
 * <p>
 * A background scan, with system rights, walks {@code /public} and {@code /home} for {@code .xboard} and {@code .xview}
 * files and keeps only metric ids. A dashboard uses a metric through a widget's inline analysis
 * ({@code query.spec.measures[].metric}) or a saved analysis a widget shows ({@code widget.path}); a saved analysis
 * through its own measures. The index holds file ids, never contents; who may see which file is decided per request, as the caller, by
 * {@link MetricsResource}. A scan starts when the index is older than {@code metrics-usage-refresh-minutes} and someone
 * asks; one runs at a time, and files whose modification time hasn't changed aren't read again. A scan stops after
 * {@code metrics-usage-max-files} files or {@code metrics-usage-max-seconds} and marks the index partial. Each
 * scan logs one summary line with counts only: no paths and no file contents.
 */
final class MetricUsage {
  private static final Log LOG = LogFactory.getLog( MetricUsage.class );
  static final String[] ROOTS = { "/public", "/home" };
  static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
  private static final Pattern METRIC_ID = Pattern.compile( "[A-Za-z0-9_-]{1,64}" );

  /** The repository, for the scan only: every call runs inside {@link #asSystem}. */
  interface Repo {
    <T> T asSystem( Callable<T> work ) throws Exception;

    /** A folder's files and folders, hidden ones too; empty when the folder isn't there. */
    List<Item> children( String folder ) throws Exception;

    /** A file by its path, or null. */
    Item file( String path ) throws Exception;

    /** A file's text, or null when it's larger than {@code max} bytes. */
    String read( String id, int max ) throws Exception;
  }

  /** A file or folder as the scan sees it. */
  static final class Item {
    final String id;
    final String path;
    final boolean folder;
    final long modified;

    Item( String id, String path, boolean folder, long modified ) {
      this.id = id;
      this.path = path;
      this.folder = folder;
      this.modified = modified;
    }
  }

  /** One finished scan: metric id to the ids of the dashboards, and of the saved analyses, that use it, in path order. */
  static final class Snapshot {
    final long asOf;
    final boolean partial;
    final Map<String, List<String>> byMetric;
    final Map<String, List<String>> analysesByMetric;

    Snapshot( long asOf, boolean partial, Map<String, List<String>> byMetric, Map<String, List<String>> analysesByMetric ) {
      this.asOf = asOf;
      this.partial = partial;
      this.byMetric = byMetric;
      this.analysesByMetric = analysesByMetric;
    }

    List<String> dashboards( String metric ) {
      return byMetric.getOrDefault( metric, List.of() );
    }

    List<String> analyses( String metric ) {
      return analysesByMetric.getOrDefault( metric, List.of() );
    }
  }

  /** What one file held, kept between scans so an unchanged file isn't read again. */
  private static final class Seen {
    final String id;
    final long modified;
    final Set<String> metrics;
    final Set<String> views;

    Seen( String id, long modified, Set<String> metrics, Set<String> views ) {
      this.id = id;
      this.modified = modified;
      this.metrics = metrics;
      this.views = views;
    }
  }

  /** What the last scan found and did, for the summary line and tests. */
  static final class Counts {
    int dashboards;
    int analyses;
    int read;
    int errors;
    boolean partial;
  }

  private final Repo repo;
  private final LongSupplier clock;
  private final LongSupplier refreshMs;
  private final LongSupplier maxFiles;
  private final LongSupplier maxMs;
  private final Executor runner;
  /** How many dashboards one usage request may check as the caller, see {@link MetricsResource}. */
  final LongSupplier checksPerRequest;
  private final AtomicBoolean running = new AtomicBoolean();
  private volatile Snapshot snapshot;
  private volatile Counts last;
  /** dashboard id to what it held; analysis path to what it held. Only touched by the one running scan. */
  private Map<String, Seen> boards = new HashMap<>();
  private Map<String, Seen> views = new HashMap<>();
  /** Replies already worked out for a user, see {@link MetricsResource}: key to (time, reply). */
  final Map<String, Object[]> replies = new ConcurrentHashMap<>();

  MetricUsage( Repo repo, LongSupplier clock, LongSupplier refreshMs, LongSupplier maxFiles, LongSupplier maxMs, Executor runner ) {
    this( repo, clock, refreshMs, maxFiles, maxMs, runner, () -> 1000 );
  }

  MetricUsage( Repo repo, LongSupplier clock, LongSupplier refreshMs, LongSupplier maxFiles, LongSupplier maxMs, Executor runner, LongSupplier checksPerRequest ) {
    this.checksPerRequest = checksPerRequest;
    this.repo = repo;
    this.clock = clock;
    this.refreshMs = refreshMs;
    this.maxFiles = maxFiles;
    this.maxMs = maxMs;
    this.runner = runner;
  }

  private static volatile MetricUsage server;

  /** The server's index, made on first use. */
  static MetricUsage server() {
    MetricUsage u = server;
    if ( u == null ) {
      synchronized ( MetricUsage.class ) {
        u = server;
        if ( u == null ) {
          u = new MetricUsage( new PlatformRepo(), System::currentTimeMillis,
            () -> UsageStore.setting( "metrics-usage-refresh-minutes", 5 ) * 60_000L,
            () -> UsageStore.setting( "metrics-usage-max-files", 20_000 ),
            () -> UsageStore.setting( "metrics-usage-max-seconds", 60 ) * 1000L,
            work -> {
              Thread t = new Thread( work, "studio-dashboards-metric-usage" );
              t.setDaemon( true );
              t.setPriority( Thread.MIN_PRIORITY );
              t.start();
            },
            () -> UsageStore.setting( "metrics-usage-checks-per-request", 1000 ) );
          server = u;
        }
      }
    }
    return u;
  }

  /**
   * The newest finished index, or null while the first scan runs. Starts a scan when there's none yet or the index is
   * older than the refresh time, unless one is running.
   */
  Snapshot current() {
    Snapshot s = snapshot;
    if ( ( s == null || clock.getAsLong() - s.asOf >= refreshMs.getAsLong() ) && running.compareAndSet( false, true ) ) {
      try {
        runner.execute( () -> {
          try {
            scan();
          } finally {
            running.set( false );
          }
        } );
      } catch ( RuntimeException e ) {
        running.set( false );
        LOG.warn( "Metric usage: couldn't start a scan", e );
      }
    }
    return snapshot;
  }

  Counts lastCounts() {
    return last;
  }

  /** One scan; replaces the index when it finishes. */
  void scan() {
    long start = clock.getAsLong();
    Counts counts = new Counts();
    try {
      Snapshot s = repo.asSystem( () -> build( start, counts ) );
      snapshot = s;
      replies.clear();
    } catch ( Exception e ) {
      counts.errors++;
      LOG.warn( "Metric usage: the scan failed (" + e.getClass().getSimpleName() + ")" );
    }
    last = counts;
    LOG.info( "Metric usage: scan done; dashboards " + counts.dashboards + ", analyses " + counts.analyses + ", files read "
      + counts.read + ", unreadable " + counts.errors + ", " + ( clock.getAsLong() - start ) + " ms"
      + ( counts.partial ? "; stopped early at the file or time limit, the index is partial" : "" ) );
  }

  private Snapshot build( long start, Counts counts ) {
    long limitFiles = maxFiles.getAsLong();
    long limitMs = maxMs.getAsLong();
    Map<String, Seen> nextBoards = new HashMap<>();
    Map<String, Seen> nextViews = new HashMap<>();
    List<Item> found = new ArrayList<>();
    List<Item> saved = new ArrayList<>();
    Deque<String> folders = new ArrayDeque<>();
    for ( String root : ROOTS ) {
      folders.add( root );
    }
    walk:
    while ( !folders.isEmpty() ) {
      List<Item> children;
      try {
        children = repo.children( folders.poll() );
      } catch ( Exception e ) {
        counts.errors++;
        continue;
      }
      for ( Item it : children ) {
        if ( clock.getAsLong() - start > limitMs ) {
          counts.partial = true;
          break walk;
        }
        if ( it.folder ) {
          folders.add( it.path );
        } else {
          String lower = it.path.toLowerCase( Locale.ROOT );
          boolean board = lower.endsWith( ".xboard" );
          if ( board || lower.endsWith( ".xview" ) ) {
            if ( found.size() + saved.size() >= limitFiles ) {
              counts.partial = true;
              break walk;
            }
            ( board ? found : saved ).add( it );
          }
        }
      }
    }
    found.sort( Comparator.comparing( ( Item i ) -> i.path ) );
    saved.sort( Comparator.comparing( ( Item i ) -> i.path ) );
    Map<String, Set<String>> analysesByMetric = new HashMap<>();
    for ( Item it : saved ) {
      Seen prev = views.get( it.path );
      boolean fresh = prev != null && prev.id.equals( it.id ) && prev.modified == it.modified && it.modified > 0;
      if ( !fresh && clock.getAsLong() - start > limitMs ) {
        counts.partial = true;
        break;
      }
      Seen view = view( it, counts );
      nextViews.put( it.path, view );
      if ( view != null ) {
        for ( String m : view.metrics ) {
          analysesByMetric.computeIfAbsent( m, k -> new LinkedHashSet<>() ).add( it.id );
        }
      }
    }
    Map<String, Set<String>> byMetric = new HashMap<>();
    for ( Item board : found ) {
      Seen seen = boards.get( board.id );
      if ( seen == null || seen.modified != board.modified || board.modified <= 0 ) {
        if ( clock.getAsLong() - start > limitMs ) {
          counts.partial = true;
          break;
        }
        seen = readBoard( board, counts );
        if ( seen == null ) {
          continue;
        }
      }
      nextBoards.put( board.id, seen );
      counts.dashboards++;
      Set<String> metrics = new LinkedHashSet<>( seen.metrics );
      for ( String path : seen.views ) {
        Seen view = nextViews.containsKey( path ) ? nextViews.get( path ) : view( path, counts );
        nextViews.put( path, view );
        if ( view != null ) {
          metrics.addAll( view.metrics );
        }
      }
      for ( String m : metrics ) {
        byMetric.computeIfAbsent( m, k -> new LinkedHashSet<>() ).add( board.id );
      }
    }
    nextViews.values().removeIf( v -> v == null );
    counts.analyses = nextViews.size();
    boards = nextBoards;
    views = nextViews;
    return new Snapshot( start, counts.partial, frozen( byMetric ), frozen( analysesByMetric ) );
  }

  private static Map<String, List<String>> frozen( Map<String, Set<String>> by ) {
    Map<String, List<String>> out = new HashMap<>();
    by.forEach( ( m, ids ) -> out.put( m, List.copyOf( ids ) ) );
    return Collections.unmodifiableMap( out );
  }

  private Seen readBoard( Item board, Counts counts ) {
    try {
      String text = repo.read( board.id, MAX_FILE_BYTES );
      counts.read++;
      if ( text == null ) {
        counts.errors++;
        return null;
      }
      Set<String> metrics = new LinkedHashSet<>();
      Set<String> paths = new LinkedHashSet<>();
      boardRefs( Json.parse( text ), metrics, paths );
      return new Seen( board.id, board.modified, metrics, paths );
    } catch ( Exception e ) {
      counts.errors++;
      return null;
    }
  }

  /** An analysis a dashboard shows from outside the scanned folders, by its path; null when it's gone or unreadable. */
  private Seen view( String path, Counts counts ) {
    try {
      Item it = repo.file( path );
      return it == null || it.folder ? null : view( it, counts );
    } catch ( Exception e ) {
      counts.errors++;
      return null;
    }
  }

  /** A saved analysis, read again only when it changed; null when it's unreadable. */
  private Seen view( Item it, Counts counts ) {
    try {
      Seen seen = views.get( it.path );
      if ( seen != null && seen.id.equals( it.id ) && seen.modified == it.modified && it.modified > 0 ) {
        return seen;
      }
      String text = repo.read( it.id, MAX_FILE_BYTES );
      counts.read++;
      if ( text == null ) {
        counts.errors++;
        return null;
      }
      Set<String> metrics = new LinkedHashSet<>();
      specMetrics( Json.parse( text ), metrics );
      return new Seen( it.id, it.modified, metrics, Set.of() );
    } catch ( Exception e ) {
      counts.errors++;
      return null;
    }
  }

  /** The metric ids of a dashboard's inline analyses and model charts, and the paths of the analyses its widgets show. */
  static void boardRefs( JsonNode dash, Set<String> metrics, Set<String> views ) {
    for ( JsonNode w : dash.path( "widgets" ) ) {
      JsonNode q = w.path( "query" );
      String kind = Json.text( q, "kind", "" );
      // inline analyses, and charts on report models with model metrics (CWBA-804)
      if ( "analysis".equals( kind ) || ( "chart".equals( kind ) && "modelChart".equals( Json.text( q.path( "spec" ), "kind", "" ) ) ) ) {
        specMetrics( q.path( "spec" ), metrics );
      }
      String path = Json.text( w, "path", "" );
      if ( path.startsWith( "/" ) && path.length() <= 1024 && path.toLowerCase( Locale.ROOT ).endsWith( ".xview" ) ) {
        views.add( path );
      }
    }
  }

  /** The metric ids of an analysis spec's measures. */
  static void specMetrics( JsonNode spec, Set<String> metrics ) {
    for ( JsonNode m : spec.path( "measures" ) ) {
      String id = Json.text( m, "metric", "" );
      if ( METRIC_ID.matcher( id ).matches() ) {
        metrics.add( id );
      }
    }
  }

  // ---- the platform ----

  /** The server's repository; {@link #asSystem} runs the scan as the system, the only way it sees every dashboard. */
  static final class PlatformRepo implements Repo {
    @Override
    public <T> T asSystem( Callable<T> work ) throws Exception {
      return SecurityHelper.getInstance().runAsSystem( work );
    }

    private static IUnifiedRepository repo() {
      IUnifiedRepository r = PentahoSystem.get( IUnifiedRepository.class );
      if ( r == null ) {
        throw new IllegalStateException( "no repository" );
      }
      return r;
    }

    @Override
    public List<Item> children( String folder ) {
      IUnifiedRepository r = repo();
      RepositoryFile f = r.getFile( folder );
      if ( f == null || !f.isFolder() ) {
        return List.of();
      }
      List<Item> out = new ArrayList<>();
      for ( RepositoryFile c : r.getChildren( new RepositoryRequest( String.valueOf( f.getId() ), true, 0, null ) ) ) {
        out.add( item( c ) );
      }
      return out;
    }

    @Override
    public Item file( String path ) {
      RepositoryFile f = repo().getFile( path );
      return f == null ? null : item( f );
    }

    @Override
    public String read( String id, int max ) throws Exception {
      IUnifiedRepository r = repo();
      RepositoryFile f = r.getFileById( id );
      if ( f == null || f.getFileSize() > max ) {
        return null;
      }
      SimpleRepositoryFileData data = r.getDataForRead( id, SimpleRepositoryFileData.class );
      try ( InputStream in = data.getInputStream() ) {
        byte[] bytes = in.readNBytes( max + 1 );
        return bytes.length > max ? null : new String( bytes, StandardCharsets.UTF_8 );
      }
    }

    private static Item item( RepositoryFile f ) {
      return new Item( String.valueOf( f.getId() ), f.getPath(), f.isFolder(), f.getLastModifiedDate() == null ? 0 : f.getLastModifiedDate().getTime() );
    }
  }
}
