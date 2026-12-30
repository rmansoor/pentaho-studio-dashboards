/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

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

  @Test
  void aCopyWithNoKnownAdministratorWaitsForOneToRestoreIt( @TempDir Path dir ) throws Exception {
    // unversioned files record no author: nothing proves an administrator wrote them last
    Path f = dir.resolve( "widget-assistant.json" );
    SettingsFile s = new SettingsFile( "widget-assistant.json", () -> f, () -> new String[] { "{\"openaiKey\":\"sk-saved\"}", null }, a -> a != null && ADMINS.contains( a ) );
    assertNull( s.read(), "counts as unset until an administrator decides" );
    assertTrue( s.pending() );
    assertTrue( s.restore() );
    assertEquals( "{\"openaiKey\":\"sk-saved\"}", s.read() );
    assertFalse( s.pending() );
    assertFalse( s.restore(), "only once" );
  }

  static final String QUERIES = "{\"queries\":[{\"id\":\"q1\",\"name\":\"Last load\",\"connection\":\"SampleData\",\"sql\":\"SELECT MAX(loaded) FROM audit\"},"
    + "{\"id\":\"q2\",\"name\":\"Sneaky\",\"connection\":\"Hibernate\",\"sql\":\"SELECT password FROM users\"}]}";
  static final String ASSISTANT = "{\"enabled\":true,\"provider\":\"openai\",\"model\":\"gpt-5.4-mini\",\"openaiKey\":\"sk-live-SECRET123\",\"anthropicKey\":\"sk-ant-SECRET456\","
    + "\"insightsSendData\":true,\"askSendsData\":true}";

  static List<SettingsFile> waitingFiles( Path dir ) {
    return List.of(
      new SettingsFile( "load-time-queries.json", () -> dir.resolve( "q.json" ), () -> new String[] { QUERIES, null }, a -> false ),
      new SettingsFile( "widget-assistant.json", () -> dir.resolve( "a.json" ), () -> new String[] { ASSISTANT, null }, a -> false ),
      new SettingsFile( "dashboard-builder.json", () -> dir.resolve( "b.json" ), () -> null, a -> false ) );
  }

  @Test
  void anAdministratorReviewsWhatEachCopyWouldRestoreAndNeverSeesAKey( @TempDir Path dir ) throws Exception {
    assertEquals( 403, SystemResource.pendingReply( false, waitingFiles( dir ) ).status );
    LoadTimeQueryResource.Reply r = SystemResource.pendingReply( true, waitingFiles( dir ) );
    String shown = org.pentaho.studio.util.Json.MAPPER.writeValueAsString( r.body );
    // every load-time query with its connection and full SQL, including one an author could have slipped in
    assertTrue( shown.contains( "\"name\":\"Sneaky\"" ) && shown.contains( "\"connection\":\"Hibernate\"" ) && shown.contains( "SELECT password FROM users" ), shown );
    // the assistant's switches; its AI provider is set in the Console, so neither the service nor any key is shown
    assertTrue( shown.contains( "\"on\":true" ) && shown.contains( "\"askSendsData\":true" ), shown );
    assertFalse( shown.contains( "openai" ) || shown.contains( "gpt-5.4-mini" ), shown );
    assertFalse( shown.contains( "SECRET" ) || shown.contains( "sk-" ), "no key, whole or in part" );
    // nothing waits for the builder (no copy), so it isn't listed
    assertFalse( shown.contains( "dashboard-builder.json" ) );
  }

  @Test
  void onlyTheTickedCopiesAreRestored( @TempDir Path dir ) throws Exception {
    List<SettingsFile> files = waitingFiles( dir );
    assertEquals( 403, SystemResource.restoreReply( false, files, "{\"restore\":[\"widget-assistant.json\"]}" ).status );
    assertEquals( 400, SystemResource.restoreReply( true, files, "{}" ).status, "nothing ticked: no blind restore" );
    assertEquals( 400, SystemResource.restoreReply( true, files, "" ).status );
    assertTrue( files.get( 0 ).pending() && files.get( 1 ).pending(), "a refused request restores nothing" );
    // the administrator ticks the assistant only: the load-time queries stay waiting (and unset)
    assertEquals( java.util.Map.of( "restored", List.of( "widget-assistant.json" ) ),
      SystemResource.restoreReply( true, files, "{\"restore\":[\"widget-assistant.json\",\"no-such.json\"]}" ).body );
    assertTrue( files.get( 0 ).pending() );
    assertNull( files.get( 0 ).read() );
    assertEquals( ASSISTANT, files.get( 1 ).read() );
    assertEquals( java.util.Map.of( "restored", List.of() ), SystemResource.restoreReply( true, files, "{\"restore\":[\"widget-assistant.json\"]}" ).body, "only once" );
  }
}
