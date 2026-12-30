/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Dashboard usage records (CWBA-164): views, widget load times, widget actions and which filters were used, one JSON
 * line each, in a file per day (UTC) under pentaho-solutions/system/studio-dashboards-usage, outside the plugin's
 * folder so redeploys keep it. Files older than {@code usage-days} (settings.xml, 90) are deleted. So that no one can
 * fill the disk, a user's records stop for the day after {@code usage-events-per-user-day} (5,000), and a day's file
 * stops growing at {@code usage-day-megabytes} (50); each is logged once a day.
 *
 * <p>What is kept: time, user, dashboard path, kind, widget id, milliseconds, filter (parameter) name and how many
 * values were picked, action name, page id. Never the filter values themselves, nor any data.</p>
 */
final class UsageStore {
  private static final Log LOG = LogFactory.getLog( UsageStore.class );
  static final String DIR = "system/studio-dashboards-usage";
  static final long DAY_EVENTS = 5000;
  static final long DAY_MEGABYTES = 50;

  /** Limits: per user and day, and per day file. */
  static final class Limits {
    final long eventsPerUserDay;
    final long dayBytes;

    Limits( long eventsPerUserDay, long dayBytes ) {
      this.eventsPerUserDay = eventsPerUserDay;
      this.dayBytes = dayBytes;
    }
  }

  private final Supplier<Path> dir;
  private final Supplier<Long> keepDays;
  private final Supplier<Limits> limits;
  private volatile boolean warned;
  /** Records taken today, by user; reset when the day changes (and on a restart, which only allows more). */
  private final java.util.Map<String, Long> today = new java.util.HashMap<>();
  private LocalDate day;
  /** What was logged today: "user:" + name, "file". */
  private final java.util.Set<String> loggedToday = new java.util.HashSet<>();

  UsageStore( Supplier<Path> dir, Supplier<Long> keepDays ) {
    this( dir, keepDays, () -> new Limits( DAY_EVENTS, DAY_MEGABYTES << 20 ) );
  }

  UsageStore( Supplier<Path> dir, Supplier<Long> keepDays, Supplier<Limits> limits ) {
    this.dir = dir;
    this.keepDays = keepDays;
    this.limits = limits;
  }

  private void newDay( long now ) {
    LocalDate d = LocalDate.ofInstant( Instant.ofEpochMilli( now ), ZoneOffset.UTC );
    if ( !d.equals( day ) ) {
      day = d;
      today.clear();
      loggedToday.clear();
    }
  }

  /**
   * How many of {@code wanted} records {@code user} may still add today; counts them as taken. Past the limit the
   * rest are dropped, logged once a day per user.
   */
  synchronized int admit( String user, int wanted, long now ) {
    newDay( now );
    long max = limits.get().eventsPerUserDay;
    long used = today.getOrDefault( user, 0L );
    int ok = (int) Math.max( 0, Math.min( wanted, max - used ) );
    if ( ok > 0 ) {
      today.put( user, used + ok );
    }
    if ( ok < wanted && loggedToday.add( "user:" + user ) ) {
      LOG.warn( "Studio Dashboards usage: " + user + " sent more than " + max + " usage records today; the rest of today's are dropped" );
    }
    return ok;
  }

  static final UsageStore SERVER = new UsageStore( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( DIR ) ),
    () -> setting( "usage-days", 90 ),
    () -> new Limits( setting( "usage-events-per-user-day", DAY_EVENTS ), setting( "usage-day-megabytes", DAY_MEGABYTES ) << 20 ) );

  /** A positive whole-number setting from settings.xml, or its default. */
  static long setting( String key, long fallback ) {
    try {
      long v = Long.parseLong( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, key, String.valueOf( fallback ) ).trim() );
      return v > 0 ? v : fallback;
    } catch ( RuntimeException e ) {
      return fallback;
    }
  }

  static Path dayFile( Path dir, LocalDate day ) {
    return dir.resolve( "usage-" + day + ".ndjson" );
  }

  /** Appends the records (each already checked); drops them, with one warning, when the disk refuses. */
  synchronized void append( List<ObjectNode> records, long now ) {
    if ( records.isEmpty() ) {
      return;
    }
    try {
      Path d = dir.get();
      Files.createDirectories( d );
      Path f = dayFile( d, LocalDate.ofInstant( Instant.ofEpochMilli( now ), ZoneOffset.UTC ) );
      newDay( now );
      long maxBytes = limits.get().dayBytes;
      long size = Files.exists( f ) ? Files.size( f ) : 0;
      List<String> lines = new ArrayList<>();
      for ( ObjectNode r : records ) {
        String line = Json.MAPPER.writeValueAsString( r ) + "\n";
        size += line.getBytes( StandardCharsets.UTF_8 ).length;
        if ( size > maxBytes ) {
          if ( loggedToday.add( "file" ) ) {
            LOG.warn( "Studio Dashboards usage: today's usage file reached " + ( maxBytes >> 20 ) + " MB; no more records are kept today" );
          }
          break;
        }
        lines.add( line );
      }
      if ( lines.isEmpty() ) {
        return;
      }
      boolean fresh = !Files.exists( f );
      try ( Writer w = Files.newBufferedWriter( f, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND ) ) {
        for ( String line : lines ) {
          w.write( line );
        }
      }
      if ( fresh ) {
        prune( d, now );
      }
    } catch ( IOException | RuntimeException e ) {
      warnOnce( "couldn't write usage records: " + e );
    }
  }

  /** Deletes day files older than usage-days. */
  void prune( Path d, long now ) throws IOException {
    LocalDate oldest = LocalDate.ofInstant( Instant.ofEpochMilli( now ), ZoneOffset.UTC ).minusDays( keepDays.get() );
    try ( Stream<Path> files = Files.list( d ) ) {
      for ( Path f : (Iterable<Path>) files::iterator ) {
        LocalDate day = dayOf( f );
        if ( day != null && day.isBefore( oldest ) ) {
          Files.deleteIfExists( f );
        }
      }
    }
  }

  static LocalDate dayOf( Path f ) {
    String n = f.getFileName().toString();
    if ( !n.startsWith( "usage-" ) || !n.endsWith( ".ndjson" ) ) {
      return null;
    }
    try {
      return LocalDate.parse( n.substring( 6, n.length() - 7 ) );
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  /** Reads the records of the last {@code days} days (today included), oldest day first. */
  void read( int days, long now, Consumer<JsonNode> each ) throws IOException {
    Path d = dir.get();
    LocalDate today = LocalDate.ofInstant( Instant.ofEpochMilli( now ), ZoneOffset.UTC );
    for ( int i = days - 1; i >= 0; i-- ) {
      Path f = dayFile( d, today.minusDays( i ) );
      if ( !Files.exists( f ) ) {
        continue;
      }
      try ( BufferedReader r = Files.newBufferedReader( f, StandardCharsets.UTF_8 ) ) {
        for ( String line = r.readLine(); line != null; line = r.readLine() ) {
          try {
            each.accept( Json.parse( line ) );
          } catch ( RuntimeException e ) {
            // a torn line (the server stopped mid-write): skip it
          }
        }
      }
    }
  }

  /** The audit record of a preview as role (Preview). */
  static void recordPreview( String admin, String role, String dashboard, long now ) {
    ObjectNode r = Json.MAPPER.createObjectNode();
    r.put( "at", now );
    r.put( "user", admin );
    r.put( "type", "preview" );
    if ( dashboard != null ) {
      r.put( "path", dashboard );
    }
    r.put( "role", role );
    List<ObjectNode> one = new ArrayList<>();
    one.add( r );
    SERVER.append( one, now );
  }

  private void warnOnce( String msg ) {
    if ( !warned ) {
      warned = true;
      LOG.warn( "Studio Dashboards usage: " + msg );
    }
  }
}
