/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What smart alerts remember between runs (CWBA-158), and their limits.
 *
 * <p>The file {@code pentaho-solutions/system/studio-dashboards-alerts/state.json} keeps, per schedule (its lineage
 * id): its owner, when it last ran, and which period each series was last flagged for. So an unusual value is sent
 * once, and a run that finds nothing clears it. It is read and written under a lock (in this JVM and on the file) and
 * replaced atomically. Entries of schedules that no longer exist are dropped ({@link #sweep}), and entries not touched
 * for {@link #KEEP_DAYS} days go.</p>
 *
 * <p>Limits on evaluations, kept in memory: per user per hour (scheduled runs and Test runs), Test runs per user per
 * hour on their own, and one run per schedule per {@link #MIN_GAP}.</p>
 */
final class AlertState {
  private static final Log LOG = LogFactory.getLog( AlertState.class );
  static final String FILE = "system/studio-dashboards-alerts/state.json";
  static final int KEEP_DAYS = 90;
  static final int MAX_SERIES_PER_JOB = 20;
  static final Duration MIN_GAP = Duration.ofMinutes( 15 );

  /** Limits from settings.xml (alert-*). */
  static final class Limits {
    final int alertsPerUser;
    final int evaluationsPerHour;
    final int previewsPerHour;

    Limits( int alertsPerUser, int evaluationsPerHour, int previewsPerHour ) {
      this.alertsPerUser = alertsPerUser;
      this.evaluationsPerHour = evaluationsPerHour;
      this.previewsPerHour = previewsPerHour;
    }

    static final Limits DEFAULTS = new Limits( 20, 60, 20 );
  }

  private static volatile AlertState server;

  static AlertState server() {
    AlertState s = server;
    if ( s == null ) {
      synchronized ( AlertState.class ) {
        s = server;
        if ( s == null ) {
          s = new AlertState( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( FILE ) ), Clock.systemUTC() );
          server = s;
        }
      }
    }
    return s;
  }

  private final Supplier<Path> file;
  private final Clock clock;
  private final Map<String, Deque<Instant>> evaluations = new HashMap<>();
  private final Map<String, Deque<Instant>> previews = new HashMap<>();

  AlertState( Supplier<Path> file, Clock clock ) {
    this.file = file;
    this.clock = clock;
  }

  // ---- hourly limits ----

  /** Counts one evaluation for the user; false (and nothing counted) when the hour's limit is reached. */
  synchronized boolean evaluation( String user, Limits limits ) {
    return take( evaluations, user, limits.evaluationsPerHour );
  }

  /** The key under which a group alert keeps one member's findings (CWBA-809): the schedule's, then the member. */
  static String memberKey( String job, String member ) {
    return job + "\n" + member;
  }

  /** The schedule a key belongs to: the key itself, or the schedule's part of a member's key. */
  static String jobOf( String key ) {
    int at = key.indexOf( '\n' );
    return at < 0 ? key : key.substring( 0, at );
  }

  private static final String SERVER = "\u0000group-alerts";

  /** Counts one group-alert evaluation server-wide (CWBA-809); false (and nothing counted) at the hour's limit. */
  synchronized boolean groupEvaluation( int perHour ) {
    return take( evaluations, SERVER, perHour );
  }

  /** Counts one Test run: within its own limit and the user's evaluations. */
  synchronized boolean preview( String user, Limits limits ) {
    if ( !room( previews, user, limits.previewsPerHour ) || !room( evaluations, user, limits.evaluationsPerHour ) ) {
      return false;
    }
    take( previews, user, limits.previewsPerHour );
    take( evaluations, user, limits.evaluationsPerHour );
    return true;
  }

  private boolean room( Map<String, Deque<Instant>> counts, String user, int limit ) {
    Deque<Instant> q = counts.computeIfAbsent( user, k -> new ArrayDeque<>() );
    Instant hourAgo = clock.instant().minus( Duration.ofHours( 1 ) );
    while ( !q.isEmpty() && q.peekFirst().isBefore( hourAgo ) ) {
      q.pollFirst();
    }
    return q.size() < limit;
  }

  private boolean take( Map<String, Deque<Instant>> counts, String user, int limit ) {
    if ( !room( counts, user, limit ) ) {
      return false;
    }
    counts.get( user ).addLast( clock.instant() );
    return true;
  }

  // ---- the file ----

  /** The result of recording a run: which flags are new (not sent for that period before). */
  static final class Recorded {
    final List<AnomalyDetector.Flag> fresh;
    final boolean tooSoon;

    Recorded( List<AnomalyDetector.Flag> fresh, boolean tooSoon ) {
      this.fresh = fresh;
      this.tooSoon = tooSoon;
    }
  }

  /** Whether the schedule ran less than {@link #MIN_GAP} ago; when not, marks it as running now. */
  boolean tooSoon( String job, String owner ) throws IOException {
    boolean[] soon = { false };
    update( state -> {
      ObjectNode jobs = jobs( state );
      JsonNode j = jobs.path( job );
      long last = j.path( "ran" ).asLong( 0 );
      if ( last > 0 && clock.millis() - last < MIN_GAP.toMillis() ) {
        soon[0] = true;
        return false;
      }
      ObjectNode e = j.isObject() ? (ObjectNode) j : jobs.putObject( job );
      e.put( "owner", owner ).put( "ran", clock.millis() );
      return true;
    } );
    return soon[0];
  }

  /**
   * Keeps this run's flags and answers those not sent before: a series flagged for the same period last time is not
   * sent again; a series no longer flagged is forgotten, so a later unusual period is sent.
   */
  List<AnomalyDetector.Flag> fresh( String job, String owner, List<AnomalyDetector.Flag> flags ) throws IOException {
    List<AnomalyDetector.Flag> out = new java.util.ArrayList<>();
    update( state -> {
      ObjectNode jobs = jobs( state );
      ObjectNode e = jobs.path( job ).isObject() ? (ObjectNode) jobs.path( job ) : jobs.putObject( job );
      e.put( "owner", owner ).put( "ran", clock.millis() );
      ObjectNode before = e.path( "flagged" ).isObject() ? (ObjectNode) e.path( "flagged" ) : Json.MAPPER.createObjectNode();
      ObjectNode now = Json.MAPPER.createObjectNode();
      for ( AnomalyDetector.Flag f : flags ) {
        if ( !f.period.equals( Json.text( before, f.series, null ) ) ) {
          out.add( f );
        }
        if ( now.size() < MAX_SERIES_PER_JOB ) {
          now.put( f.series, f.period );
        }
      }
      e.set( "flagged", now );
      return true;
    } );
    return out;
  }

  /**
   * Drops the entries of schedules that no longer exist. {@code exists} answers for the jobs it knows (all of them, or
   * one owner's); {@code owner} limits the sweep to that owner's entries, null for every entry. Old entries go too.
   */
  void sweep( String owner, Function<String, Boolean> exists ) throws IOException {
    update( state -> {
      ObjectNode jobs = jobs( state );
      long old = clock.millis() - Duration.ofDays( KEEP_DAYS ).toMillis();
      boolean changed = false;
      for ( Iterator<Map.Entry<String, JsonNode>> it = jobs.fields(); it.hasNext(); ) {
        Map.Entry<String, JsonNode> e = it.next();
        boolean mine = owner == null || owner.equals( Json.text( e.getValue(), "owner", "" ) );
        if ( ( mine && !Boolean.TRUE.equals( exists.apply( jobOf( e.getKey() ) ) ) ) || e.getValue().path( "ran" ).asLong( 0 ) < old ) {
          it.remove();
          changed = true;
        }
      }
      return changed;
    } );
  }

  // ---- group alerts: members who stopped them (CWBA-809) ----

  static final int MAX_OPT_OUTS = 1000;

  /**
   * Records that a member stopped (or restarted) a group alert. Kept in the schedule's entry, so it goes when the
   * schedule does. The member is always the signed-in user; see {@link AlertsResource}.
   */
  void optOut( String job, String owner, String member, boolean stop ) throws IOException {
    update( state -> {
      ObjectNode jobs = jobs( state );
      ObjectNode e = jobs.path( job ).isObject() ? (ObjectNode) jobs.path( job ) : jobs.putObject( job );
      if ( !e.has( "ran" ) ) {
        // not run yet: kept as long as a schedule that ran now
        e.put( "ran", clock.millis() );
      }
      e.put( "owner", owner );
      ArrayNode before = e.path( "optedOut" ).isArray() ? (ArrayNode) e.path( "optedOut" ) : e.putArray( "optedOut" );
      boolean has = false;
      for ( int i = before.size() - 1; i >= 0; i-- ) {
        if ( member.equals( before.get( i ).asText() ) ) {
          has = true;
          if ( !stop ) {
            before.remove( i );
          }
        }
      }
      if ( stop && !has ) {
        if ( before.size() >= MAX_OPT_OUTS ) {
          return false;
        }
        before.add( member );
      }
      return stop != has;
    } );
  }

  /** The members who stopped this group alert. */
  Set<String> optedOut( String job ) throws IOException {
    synchronized ( this ) {
      Set<String> out = new java.util.TreeSet<>();
      jobs( read() ).path( job ).path( "optedOut" ).forEach( n -> out.add( n.asText() ) );
      return out;
    }
  }

  /** The schedules the file knows, for tests and the sweep. */
  Set<String> jobs() throws IOException {
    synchronized ( this ) {
      return new java.util.TreeSet<>( iterable( jobs( read() ).fieldNames() ) );
    }
  }

  private static java.util.Collection<String> iterable( Iterator<String> it ) {
    List<String> out = new java.util.ArrayList<>();
    it.forEachRemaining( out::add );
    return out;
  }

  private static ObjectNode jobs( ObjectNode state ) {
    return state.path( "jobs" ).isObject() ? (ObjectNode) state.path( "jobs" ) : state.putObject( "jobs" );
  }

  interface Change {
    /** Changes the state; true when it should be written. */
    boolean apply( ObjectNode state );
  }

  /** Reads, changes and writes the file under a lock: this JVM's and the file's. */
  private synchronized void update( Change change ) throws IOException {
    Path f = file.get();
    Files.createDirectories( f.getParent() );
    Path lockFile = f.resolveSibling( f.getFileName() + ".lock" );
    try ( FileChannel ch = FileChannel.open( lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE ); FileLock ignored = ch.lock() ) {
      ObjectNode state = read();
      if ( change.apply( state ) ) {
        Path tmp = Files.createTempFile( f.getParent(), "state", ".tmp" );
        try {
          Files.writeString( tmp, state.toString(), StandardCharsets.UTF_8 );
          Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
        } finally {
          Files.deleteIfExists( tmp );
        }
      }
    }
  }

  private ObjectNode read() throws IOException {
    Path f = file.get();
    if ( !Files.exists( f ) ) {
      return Json.MAPPER.createObjectNode();
    }
    try {
      JsonNode n = Json.MAPPER.readTree( Files.readString( f, StandardCharsets.UTF_8 ) );
      return n != null && n.isObject() ? (ObjectNode) n : Json.MAPPER.createObjectNode();
    } catch ( IOException e ) {
      LOG.warn( "Smart alerts: the state file couldn't be read; starting again", e );
      return Json.MAPPER.createObjectNode();
    }
  }
}
