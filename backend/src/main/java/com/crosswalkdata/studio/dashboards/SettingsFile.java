/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.engine.core.system.PentahoSystem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * An administrator's settings file on the server's file system (the /etc magic-ACE review, as studio-reporting #62):
 * pentaho-solutions/system/studio-dashboards-settings/&lt;name&gt;, outside the plugin's folder so redeploys keep it,
 * written atomically and only through the administrators' endpoints. Users can't reach it through the repository, so
 * what's read is what an administrator saved.
 *
 * <p>A copy kept in the repository before is imported once, on the first read, only if its newest version was
 * written by an administrator. Otherwise (another author, or no author recorded, as for unversioned files) it waits:
 * the settings count as unset until an administrator restores it ({@link #restore}) or saves new settings. Once the
 * file exists the repository copy is never read again.</p>
 */
final class SettingsFile implements LoadTimeQueries.Store {
  private static final Log LOG = LogFactory.getLog( SettingsFile.class );
  static final String DIR = "system/studio-dashboards-settings";

  private final String name;
  private final Supplier<Path> file;
  private final Supplier<String[]> legacy;
  private final Predicate<String> administrator;

  SettingsFile( String name, Supplier<String[]> legacy, Predicate<String> administrator ) {
    this( name, () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( DIR + "/" + name ) ), legacy, administrator );
  }

  SettingsFile( String name, Supplier<Path> file, Supplier<String[]> legacy, Predicate<String> administrator ) {
    this.name = name;
    this.file = file;
    this.legacy = legacy;
    this.administrator = administrator;
  }

  /** Only the administrators' endpoints write the file, so what's there can be run. */
  @Override
  public boolean trusted() {
    return true;
  }

  @Override
  public String read() throws IOException {
    Path f = file.get();
    if ( Files.exists( f ) ) {
      return Files.readString( f, StandardCharsets.UTF_8 );
    }
    String[] old = legacy.get();
    if ( old == null ) {
      return null;
    }
    if ( !administrator.test( old[ 1 ] ) ) {
      LOG.warn( "The Studio Dashboards settings " + name + " in the repository weren't last changed by a known administrator (" + old[ 1 ]
        + "), so they are ignored until an administrator restores or saves them." );
      return null;
    }
    store( old[ 0 ] );
    LOG.info( "The Studio Dashboards settings " + name + " were moved from the repository to " + f );
    return old[ 0 ];
  }

  @Override
  public void write( String json ) throws IOException {
    store( json );
  }

  String name() {
    return name;
  }

  /** Whether a repository copy waits for an administrator: no file yet, and a copy that wasn't imported on its own. */
  boolean pending() {
    if ( Files.exists( file.get() ) ) {
      return false;
    }
    String[] old = legacy.get();
    return old != null && !administrator.test( old[ 1 ] );
  }

  /** The waiting repository copy's text, for an administrator to review before restoring it; null when none waits. */
  String waiting() {
    if ( Files.exists( file.get() ) ) {
      return null;
    }
    String[] old = legacy.get();
    return old != null && !administrator.test( old[ 1 ] ) ? old[ 0 ] : null;
  }

  /** An administrator keeps the repository copy as it is (the caller has checked the user is an administrator). */
  boolean restore() throws IOException {
    if ( Files.exists( file.get() ) ) {
      return false;
    }
    String[] old = legacy.get();
    if ( old == null ) {
      return false;
    }
    store( old[ 0 ] );
    LOG.info( "The Studio Dashboards settings " + name + " were restored from the repository by an administrator, to " + file.get() );
    return true;
  }

  private void store( String json ) throws IOException {
    Path f = file.get();
    Files.createDirectories( f.getParent() );
    Path tmp = Files.createTempFile( f.getParent(), name, ".tmp" );
    try {
      Files.writeString( tmp, json, StandardCharsets.UTF_8 );
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }
}
