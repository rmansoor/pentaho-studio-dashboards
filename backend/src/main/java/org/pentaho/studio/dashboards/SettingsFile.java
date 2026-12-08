package org.pentaho.studio.dashboards;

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
 * written by an administrator; any other copy is ignored with a warning, and an administrator saves the settings
 * again. Once the file exists the repository copy is never read again.</p>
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
      LOG.warn( "The Studio Dashboards settings " + name + " in the repository were last changed by someone who isn't an administrator (" + old[ 1 ]
        + "), so they are ignored. An administrator saves them again." );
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
