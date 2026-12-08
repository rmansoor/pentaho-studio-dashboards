package org.pentaho.studio.dashboards;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Administrators' settings on the server's file system, not in /etc (the magic-ACE review, as studio-reporting #62). */
class SettingsFileTest {
  static final Set<String> ADMINS = Set.of( "admin", "system" );

  @Test
  void settingsAreKeptOnTheFileSystemAndWrittenAtomically( @TempDir Path dir ) throws Exception {
    Path f = dir.resolve( "settings" ).resolve( "load-time-queries.json" );
    SettingsFile s = new SettingsFile( "load-time-queries.json", () -> f, () -> null, ADMINS::contains );
    assertNull( s.read(), "nothing saved yet" );
    s.write( "{\"queries\":[]}" );
    assertEquals( "{\"queries\":[]}", Files.readString( f ) );
    s.write( "{\"queries\":[1]}" );
    assertEquals( "{\"queries\":[1]}", s.read() );
    try ( var listing = Files.list( f.getParent() ) ) {
      assertEquals( List.of( "load-time-queries.json" ), listing.map( p -> p.getFileName().toString() ).toList(), "no temporary files left" );
    }
    assertTrue( s.trusted(), "only the administrators' endpoints write it" );
  }

  @Test
  void anAdministratorsRepositoryCopyIsImportedOnceAndNeverReadAgain( @TempDir Path dir ) throws Exception {
    Path f = dir.resolve( "widget-assistant.json" );
    List<String[]> repo = new ArrayList<>();
    repo.add( new String[] { "{\"enabled\":true,\"openaiKey\":\"sk-admin\"}", "system" } );
    SettingsFile s = new SettingsFile( "widget-assistant.json", () -> f, () -> repo.get( 0 ), ADMINS::contains );
    assertEquals( "{\"enabled\":true,\"openaiKey\":\"sk-admin\"}", s.read() );
    assertTrue( Files.exists( f ), "moved to the file system" );
    // an author then rewrites the repository copy through /etc's magic ACEs: it's no longer read
    repo.set( 0, new String[] { "{\"enabled\":true,\"openaiKey\":\"sk-attacker\"}", "suzy" } );
    assertEquals( "{\"enabled\":true,\"openaiKey\":\"sk-admin\"}", s.read() );
  }

  @Test
  void aRepositoryCopyAnyoneElseWroteIsIgnored( @TempDir Path dir ) throws Exception {
    Path f = dir.resolve( "load-time-queries.json" );
    SettingsFile bySuzy = new SettingsFile( "load-time-queries.json", () -> f, () -> new String[] { "{\"queries\":[{\"sql\":\"select * from salaries\"}]}", "suzy" }, ADMINS::contains );
    assertNull( bySuzy.read(), "a copy an author wrote last is never run" );
    assertFalse( Files.exists( f ) );
    SettingsFile unknown = new SettingsFile( "load-time-queries.json", () -> f, () -> new String[] { "{\"queries\":[]}", null }, a -> a != null && ADMINS.contains( a ) );
    assertNull( unknown.read(), "no known author: ignored" );
  }
}
