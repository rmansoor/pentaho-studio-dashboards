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
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Comments on dashboards (CWBA-162), kept outside the repository in {@code pentaho-solutions/system/studio-dashboards-comments}:
 * one file per dashboard, named by a hash of the dashboard's repository file id (so renaming or moving the dashboard
 * keeps its comments, and any id is a safe file name), plus one small inbox file per mentioned user. Each file is
 * changed under its own lock and written to a temporary file that then replaces it, so a reader never sees half a file
 * and two writers never lose each other's comment. Deletes and sweeps are written to {@code audit.log}.
 */
class CommentsStore {
  private static final Log LOG = LogFactory.getLog( CommentsStore.class );
  /** Outside org.pentaho, whose INFO lines the server's log settings hide. */
  private static final Log AUDIT = LogFactory.getLog( "helix.audit.studio-dashboards.comments" );

  static final String DIR = "system/studio-dashboards-comments";
  /** The mentions kept in a user's inbox; older ones drop off. */
  static final int INBOX = 200;

  private final Supplier<Path> dir;
  private final Map<String, Object> locks = new ConcurrentHashMap<>();
  /** Per-day counters for the caps: day, then "kind:user", then the count. In memory, so a restart resets today's. */
  private final Map<String, Integer> counts = new HashMap<>();
  private LocalDate countsDay;

  CommentsStore( Supplier<Path> dir ) {
    this.dir = dir;
  }

  static final CommentsStore SERVER = new CommentsStore( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( DIR ) ) );

  // ---------- dashboards' comment files ----------

  /** The dashboard's comments file ({@code {fileId, comments: [...]}}), or an empty one. */
  ObjectNode read( String fileId ) throws IOException {
    synchronized ( lock( "d:" + fileId ) ) {
      return load( dashboardFile( fileId ), fileId );
    }
  }

  /**
   * Changes the dashboard's comments under its lock: {@code change} gets the current file and returns the answer; the
   * file is written back (atomically) unless the answer is null.
   */
  <T> T update( String fileId, Function<ObjectNode, T> change ) throws IOException {
    synchronized ( lock( "d:" + fileId ) ) {
      Path f = dashboardFile( fileId );
      ObjectNode file = load( f, fileId );
      T answer = change.apply( file );
      if ( answer != null ) {
        write( f, file );
      }
      return answer;
    }
  }

  /** Removes the dashboard's comments (its file was deleted). */
  boolean drop( String fileId ) throws IOException {
    synchronized ( lock( "d:" + fileId ) ) {
      return Files.deleteIfExists( dashboardFile( fileId ) );
    }
  }

  /** The file ids of every dashboard that has comments. */
  List<String> fileIds() throws IOException {
    List<String> out = new ArrayList<>();
    Path d = dir.get();
    if ( !Files.isDirectory( d ) ) {
      return out;
    }
    try ( Stream<Path> files = Files.list( d ) ) {
      for ( Path p : (Iterable<Path>) files::iterator ) {
        String name = p.getFileName().toString();
        if ( name.startsWith( "c-" ) && name.endsWith( ".json" ) ) {
          try {
            String id = Json.text( Json.parse( Files.readString( p, StandardCharsets.UTF_8 ) ), "fileId", "" );
            if ( !id.isEmpty() ) {
              out.add( id );
            }
          } catch ( IOException | RuntimeException e ) {
            LOG.warn( "Studio Dashboards comments: couldn't read " + name + ", so it's left alone" );
          }
        }
      }
    }
    return out;
  }

  /**
   * Deletes the comments of dashboards that no longer exist ({@code exists} says whether a file id still names a file
   * in the repository, read as the system). Returns how many were removed.
   */
  int sweep( Predicate<String> exists ) throws IOException {
    int removed = 0;
    for ( String id : fileIds() ) {
      boolean there;
      try {
        there = exists.test( id );
      } catch ( RuntimeException e ) {
        continue; // unsure: keep them
      }
      if ( !there && drop( id ) ) {
        removed++;
        audit( "sweep", "system", id, null, "the dashboard no longer exists; its comments were removed" );
      }
    }
    return removed;
  }

  // ---------- users' mention inboxes ----------

  /** Adds a mention to the user's inbox: {@code {fileId, comment, by, at}}; the newest {@link #INBOX} are kept. */
  void mention( String user, ObjectNode entry ) throws IOException {
    synchronized ( lock( "u:" + user ) ) {
      Path f = inboxFile( user );
      ObjectNode file = load( f, null );
      ArrayNode list = file.withArray( "mentions" );
      list.add( entry );
      while ( list.size() > INBOX ) {
        list.remove( 0 );
      }
      file.put( "user", user );
      write( f, file );
    }
  }

  /** The user's mentions, oldest first. */
  List<JsonNode> inbox( String user ) throws IOException {
    synchronized ( lock( "u:" + user ) ) {
      List<JsonNode> out = new ArrayList<>();
      load( inboxFile( user ), null ).path( "mentions" ).forEach( out::add );
      return out;
    }
  }

  /** Empties the user's inbox. */
  void clearInbox( String user ) throws IOException {
    synchronized ( lock( "u:" + user ) ) {
      Files.deleteIfExists( inboxFile( user ) );
    }
  }

  // ---------- caps ----------

  /** Counts one more of {@code kind} for the user today (UTC); false, without counting, when that would pass {@code max}. */
  synchronized boolean admit( String kind, String user, long max, long now ) {
    LocalDate day = Instant.ofEpochMilli( now ).atZone( ZoneOffset.UTC ).toLocalDate();
    if ( !day.equals( countsDay ) ) {
      counts.clear();
      countsDay = day;
    }
    String key = kind + ":" + user;
    int n = counts.getOrDefault( key, 0 );
    if ( n >= max ) {
      return false;
    }
    counts.put( key, n + 1 );
    return true;
  }

  // ---------- audit ----------

  /**
   * One line in {@code audit.log} and the audit log: when, what, who did it, which dashboard (file id and, when known,
   * path) and what was done. Never a comment's text.
   */
  void audit( String action, String actor, String fileId, String path, String what ) {
    ObjectNode line = Json.MAPPER.createObjectNode();
    line.put( "at", Instant.now().toString() ).put( "action", action ).put( "actor", actor ).put( "fileId", fileId );
    if ( path != null ) {
      line.put( "path", path );
    }
    line.put( "what", what );
    String text = line.toString();
    AUDIT.warn( "Studio Dashboards comments audit: " + text );
    synchronized ( this ) {
      try {
        Path d = dir.get();
        Files.createDirectories( d );
        Files.writeString( d.resolve( "audit.log" ), text + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND );
      } catch ( IOException | RuntimeException e ) {
        LOG.error( "Studio Dashboards comments: couldn't write the audit line " + text, e );
      }
    }
  }

  // ---------- files ----------

  private Object lock( String key ) {
    return locks.computeIfAbsent( key, k -> new Object() );
  }

  Path dashboardFile( String fileId ) {
    return dir.get().resolve( "c-" + hash( fileId ) + ".json" );
  }

  private Path inboxFile( String user ) {
    return dir.get().resolve( "inbox" ).resolve( "u-" + hash( user ) + ".json" );
  }

  private static ObjectNode load( Path f, String fileId ) throws IOException {
    if ( Files.isRegularFile( f ) ) {
      JsonNode n = Json.parse( Files.readString( f, StandardCharsets.UTF_8 ) );
      if ( n instanceof ObjectNode ) {
        return (ObjectNode) n;
      }
      throw new IOException( "Not a comments file: " + f.getFileName() );
    }
    ObjectNode empty = Json.MAPPER.createObjectNode();
    if ( fileId != null ) {
      empty.put( "fileId", fileId );
      empty.putArray( "comments" );
    }
    return empty;
  }

  /** Writes next to the file, then moves it over the old one, so the file is always whole. */
  private static void write( Path f, ObjectNode content ) throws IOException {
    Files.createDirectories( f.getParent() );
    Path tmp = Files.createTempFile( f.getParent(), ".tmp-", ".json" );
    try {
      Files.writeString( tmp, content.toString(), StandardCharsets.UTF_8 );
      try {
        Files.move( tmp, f, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING );
      } catch ( AtomicMoveNotSupportedException e ) {
        Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING );
      }
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  static String hash( String s ) {
    try {
      return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( s.getBytes( StandardCharsets.UTF_8 ) ) );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }
}
