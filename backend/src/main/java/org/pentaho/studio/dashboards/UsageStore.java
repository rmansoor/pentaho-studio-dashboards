package org.pentaho.studio.dashboards;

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
 * folder so redeploys keep it. Files older than {@code usage-days} (settings.xml, 90) are deleted; a day's file stops
 * growing at {@value #MAX_DAY_BYTES} bytes.
 *
 * <p>What is kept: time, user, dashboard path, kind, widget id, milliseconds, filter (parameter) name and how many
 * values were picked, action name, page id. Never the filter values themselves, nor any data.</p>
 */
final class UsageStore {
  private static final Log LOG = LogFactory.getLog( UsageStore.class );
  static final String DIR = "system/studio-dashboards-usage";
  static final long MAX_DAY_BYTES = 100L << 20;

  private final Supplier<Path> dir;
  private final Supplier<Long> keepDays;
  private volatile boolean warned;

  UsageStore( Supplier<Path> dir, Supplier<Long> keepDays ) {
    this.dir = dir;
    this.keepDays = keepDays;
  }

  static final UsageStore SERVER = new UsageStore( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( DIR ) ),
    () -> {
      try {
        long d = Long.parseLong( PentahoSystem.getSystemSetting( SystemResource.SETTINGS, "usage-days", "90" ).trim() );
        return d > 0 ? d : 90L;
      } catch ( RuntimeException e ) {
        return 90L;
      }
    } );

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
      if ( Files.exists( f ) && Files.size( f ) > MAX_DAY_BYTES ) {
        warnOnce( "today's usage file is full (" + MAX_DAY_BYTES + " bytes); more records are dropped" );
        return;
      }
      boolean fresh = !Files.exists( f );
      try ( Writer w = Files.newBufferedWriter( f, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND ) ) {
        for ( ObjectNode r : records ) {
          w.write( Json.MAPPER.writeValueAsString( r ) );
          w.write( '\n' );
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
