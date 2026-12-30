/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * CWBA-715: the keys that sign embed tokens. They live in the server's settings folder
 * (pentaho-solutions/system/studio-dashboards-settings/embed-keys.json), outside the repository, so no user can
 * read or plant one: {@code {"current":{"kid","key","created"},"previous":{...}}}, each key 32 random bytes in
 * base64. The file is made on first use, readable by the server's account only, and always written whole (a
 * temporary file moved into place).
 *
 * <p>The current key signs; the previous one still verifies, so a rotation doesn't cut off tokens issued just before
 * it. The current key is rotated when it's older than {@link #ROTATE_DAYS} days, or when an administrator asks. A
 * key that is neither current nor previous is retired: its tokens are refused.</p>
 *
 * <p>Fail closed: when the file exists but can't be read or makes no sense, there are no keys, so no token is issued
 * or accepted, and the log says so once per read (never what the file holds). Nothing overwrites such a file; an
 * administrator removes it, or rotates, which writes a new one.</p>
 */
final class EmbedKeys {
  private static final Log LOG = LogFactory.getLog( EmbedKeys.class );
  static final String FILE = "embed-keys.json";
  static final int ROTATE_DAYS = 30;
  private static final long DAY = 24L * 3600 * 1000;
  private static final SecureRandom RANDOM = new SecureRandom();

  /** One signing key. */
  static final class Key {
    final String kid;
    final byte[] secret;
    final long created;

    Key( String kid, byte[] secret, long created ) {
      this.kid = kid;
      this.secret = secret;
      this.created = created;
    }
  }

  /** The keys in force: current signs and verifies, previous (may be null) only verifies. */
  static final class Ring {
    final Key current;
    final Key previous;

    Ring( Key current, Key previous ) {
      this.current = current;
      this.previous = previous;
    }

    Key find( String kid ) {
      if ( kid == null ) {
        return null;
      }
      if ( current != null && kid.equals( current.kid ) ) {
        return current;
      }
      return previous != null && kid.equals( previous.kid ) ? previous : null;
    }
  }

  private final Supplier<Path> file;
  private final LongSupplier clock;
  private Ring cached;
  private long cachedModified = -1;

  EmbedKeys() {
    this( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( SettingsFile.DIR + "/" + FILE ) ),
      System::currentTimeMillis );
  }

  EmbedKeys( Supplier<Path> file, LongSupplier clock ) {
    this.file = file;
    this.clock = clock;
  }

  /**
   * The keys to sign and verify with, made on first use and rotated when due; null when the file can't be used
   * (fail closed).
   */
  synchronized Ring ring() {
    Path f = file.get();
    try {
      if ( !Files.exists( f ) ) {
        Ring fresh = new Ring( newKey(), null );
        if ( !create( f, fresh ) ) {
          return load( f ); // another thread or node made it first: use theirs
        }
        remember( f, fresh );
        return fresh;
      }
      Ring r = load( f );
      if ( r != null && clock.getAsLong() - r.current.created > ROTATE_DAYS * DAY ) {
        r = rotate();
      }
      return r;
    } catch ( IOException | RuntimeException e ) {
      LOG.error( "Studio Dashboards: the embed signing keys (" + f + ") can't be used, so no embed tokens are issued or accepted: "
        + e.getClass().getSimpleName() );
      cached = null;
      return null;
    }
  }

  /** A new current key; the old current one becomes previous. Answers the new ring, or null when it can't be written. */
  synchronized Ring rotate() {
    Path f = file.get();
    try {
      Ring old = Files.exists( f ) ? load( f ) : null;
      Ring next = new Ring( newKey(), old == null ? null : old.current );
      write( f, next );
      remember( f, next );
      LOG.info( "Studio Dashboards: a new embed signing key " + next.current.kid + " is in use" );
      return next;
    } catch ( IOException | RuntimeException e ) {
      LOG.error( "Studio Dashboards: the embed signing keys (" + f + ") couldn't be rotated: " + e.getClass().getSimpleName() );
      return null;
    }
  }

  private Ring load( Path f ) throws IOException {
    long modified = Files.getLastModifiedTime( f ).toMillis();
    if ( cached != null && modified == cachedModified ) {
      return cached;
    }
    Ring r;
    try {
      JsonNode n = Json.parse( Files.readString( f, StandardCharsets.UTF_8 ) );
      Key current = key( n.path( "current" ) );
      if ( current == null ) {
        throw new IllegalStateException( "no current key" );
      }
      r = new Ring( current, n.path( "previous" ).isObject() ? key( n.path( "previous" ) ) : null );
    } catch ( RuntimeException e ) {
      // the message never carries the file's content
      throw new IllegalStateException( "unreadable" );
    }
    cached = r;
    cachedModified = modified;
    return r;
  }

  private void remember( Path f, Ring r ) throws IOException {
    cached = r;
    cachedModified = Files.getLastModifiedTime( f ).toMillis();
  }

  private static Key key( JsonNode n ) {
    String kid = Json.text( n, "kid", "" );
    byte[] secret;
    try {
      secret = Base64.getDecoder().decode( Json.text( n, "key", "" ) );
    } catch ( IllegalArgumentException e ) {
      return null;
    }
    long created = n.path( "created" ).asLong( 0 );
    return kid.matches( "[A-Za-z0-9_-]{8,64}" ) && secret.length >= 32 && created > 0 ? new Key( kid, secret, created ) : null;
  }

  private Key newKey() {
    byte[] secret = new byte[ 32 ];
    RANDOM.nextBytes( secret );
    byte[] id = new byte[ 9 ];
    RANDOM.nextBytes( id );
    return new Key( Base64.getUrlEncoder().withoutPadding().encodeToString( id ), secret, clock.getAsLong() );
  }

  private static String text( Ring r ) {
    ObjectNode n = Json.MAPPER.createObjectNode();
    n.set( "current", node( r.current ) );
    if ( r.previous != null ) {
      n.set( "previous", node( r.previous ) );
    }
    return n.toString();
  }

  private static ObjectNode node( Key k ) {
    return Json.MAPPER.createObjectNode().put( "kid", k.kid ).put( "key", Base64.getEncoder().encodeToString( k.secret ) )
      .put( "created", k.created );
  }

  /** Makes the file only if there's none yet; false when one appeared meanwhile. */
  private static boolean create( Path f, Ring r ) throws IOException {
    Path tmp = temp( f, r );
    try {
      try {
        Files.createLink( f, tmp ); // whole, and refused when the file exists
      } catch ( UnsupportedOperationException e ) {
        Files.move( tmp, f ); // without REPLACE_EXISTING: refused when the file exists
      }
      return true;
    } catch ( FileAlreadyExistsException e ) {
      return false;
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  private static void write( Path f, Ring r ) throws IOException {
    Path tmp = temp( f, r );
    try {
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  /**
   * At start: makes an existing key file readable and writable by the server's account only (600), and its folder
   * 700. Only where the file system has POSIX permissions; never reads, changes or removes the keys, never follows a
   * link, and never fails (a problem is logged).
   */
  void tighten() {
    Path f = null;
    try {
      f = file.get();
      if ( Files.isRegularFile( f, LinkOption.NOFOLLOW_LINKS ) ) {
        setPosix( f, "rw-------" );
      }
      Path folder = f.toAbsolutePath().getParent();
      if ( folder != null && Files.isDirectory( folder, LinkOption.NOFOLLOW_LINKS ) && Files.exists( f, LinkOption.NOFOLLOW_LINKS ) ) {
        setPosix( folder, "rwx------" );
      }
    } catch ( IOException | RuntimeException e ) {
      LOG.warn( "Studio Dashboards: the embed signing keys (" + f + ") couldn't be made owner-only: " + e.getClass().getSimpleName() );
    }
  }

  /** Sets these permissions unless they are already so; nothing where the file system has no POSIX permissions. */
  private static void setPosix( Path p, String perms ) throws IOException {
    try {
      Set<PosixFilePermission> want = PosixFilePermissions.fromString( perms );
      if ( !want.equals( Files.getPosixFilePermissions( p, LinkOption.NOFOLLOW_LINKS ) ) ) {
        Files.setPosixFilePermissions( p, want );
      }
    } catch ( UnsupportedOperationException notPosix ) {
      // Windows: the folder's own permissions apply
    }
  }

  private static Path temp( Path f, Ring r ) throws IOException {
    if ( !Files.isDirectory( f.getParent() ) ) {
      Files.createDirectories( f.getParent() );
      setPosix( f.getParent(), "rwx------" );
    }
    Path tmp = Files.createTempFile( f.getParent(), FILE, ".tmp" );
    try {
      Files.setPosixFilePermissions( tmp, PosixFilePermissions.fromString( "rw-------" ) );
    } catch ( UnsupportedOperationException e ) {
      // not a POSIX file system (Windows): the folder's own permissions apply
    }
    Files.writeString( tmp, text( r ), StandardCharsets.UTF_8 );
    return tmp;
  }
}
