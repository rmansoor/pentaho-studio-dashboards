/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** The embed signing keys and their folder are owner-only: when made, and at start for keys made before. */
class EmbedKeysPermissionsTest {
  @TempDir
  Path root;
  Path dir;
  Path file;

  @BeforeEach
  void setUp() {
    Assumptions.assumeTrue( root.getFileSystem().supportedFileAttributeViews().contains( "posix" ) );
    dir = root.resolve( "system/studio-dashboards-settings" );
    file = dir.resolve( EmbedKeys.FILE );
  }

  private EmbedKeys keys() {
    return new EmbedKeys( () -> file, System::currentTimeMillis );
  }

  private static String perms( Path p ) throws Exception {
    return PosixFilePermissions.toString( Files.getPosixFilePermissions( p ) );
  }

  @Test
  void madeOwnerOnlyInAnOwnerOnlyFolder() throws Exception {
    assertNotNull( keys().ring() );
    assertEquals( "rw-------", perms( file ) );
    assertEquals( "rwx------", perms( dir ) );
  }

  @Test
  void startTightensKeysMadeBeforeWithoutChangingThem() throws Exception {
    assertNotNull( keys().ring() );
    byte[] before = Files.readAllBytes( file );
    Files.setPosixFilePermissions( file, PosixFilePermissions.fromString( "rw-r--r--" ) );
    Files.setPosixFilePermissions( dir, PosixFilePermissions.fromString( "rwxr-xr-x" ) );

    keys().tighten();

    assertEquals( "rw-------", perms( file ) );
    assertEquals( "rwx------", perms( dir ) );
    assertArrayEquals( before, Files.readAllBytes( file ) );
  }

  @Test
  void startWithoutKeysChangesNothing() throws Exception {
    Files.createDirectories( dir );
    Files.setPosixFilePermissions( dir, PosixFilePermissions.fromString( "rwxr-x---" ) );
    keys().tighten();
    assertFalse( Files.exists( file ) );
    assertEquals( "rwxr-x---", perms( dir ) );
  }

  @Test
  void aRotationKeepsTheFileOwnerOnly() throws Exception {
    assertNotNull( keys().ring() );
    assertNotNull( keys().rotate() );
    assertEquals( "rw-------", perms( file ) );
  }
}
