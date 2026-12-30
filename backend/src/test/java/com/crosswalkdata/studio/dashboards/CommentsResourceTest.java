/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.studio.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Comments on data points with @mentions (CWBA-162): who sees what, mentions, email, caps, deletes and the store. */
class CommentsResourceTest {
  static final String PATH = "/public/Sales.xboard";
  static final String FILE_ID = "file-1";

  /** The server, faked: who is calling, who reads and manages the dashboard, which points each user sees, email. */
  static final class Fake implements CommentsResource.Platform {
    String user = "alice";
    Set<String> admins = new HashSet<>();
    Set<String> managers = new HashSet<>( Set.of( "alice" ) );
    Set<String> readers = new HashSet<>( Set.of( "alice", "bob", "carol", "dave" ) );
    List<String> users = new ArrayList<>( List.of( "alice", "bob", "carol", "dave", "eve" ) );
    /** Which user sees which anchor; by default everyone sees everything. */
    BiPredicate<String, JsonNode> sees = ( u, a ) -> true;
    int checks;
    Map<String, String> emails = new HashMap<>( Map.of( "bob", "bob@example.com", "carol", "carol@example.com" ) );
    boolean mailSetUp = true;
    List<String[]> sent = new ArrayList<>();
    Map<String, Long> settings = new HashMap<>();
    JsonNode dash = Json.parse( "{\"title\":\"Sales\",\"widgets\":[{\"id\":\"w1\"},{\"id\":\"w2\"}]}" );

    @Override
    public String user() {
      return user;
    }

    @Override
    public boolean admin() {
      return admins.contains( user );
    }

    @Override
    public CommentsResource.Dashboard open( String path ) {
      return PATH.equals( path ) && readers.contains( user ) ? new CommentsResource.Dashboard( FILE_ID, PATH, "Sales", dash ) : null;
    }

    @Override
    public CommentsResource.Dashboard openById( String fileId ) {
      return FILE_ID.equals( fileId ) ? open( PATH ) : null;
    }

    @Override
    public boolean canManage( String path ) {
      return managers.contains( user );
    }

    @Override
    public List<String> users() {
      return users;
    }

    @Override
    public boolean canRead( String fileId, String u ) {
      return FILE_ID.equals( fileId ) && readers.contains( u );
    }

    @Override
    public String email( String u ) {
      return emails.get( u );
    }

    @Override
    public CommentsResource.Mail mail() {
      return mailSetUp ? ( to, subject, body ) -> sent.add( new String[] { to, subject, body } ) : null;
    }

    @Override
    public boolean visible( JsonNode d, JsonNode anchor ) {
      checks++;
      return sees.test( user, anchor );
    }

    @Override
    public String link( String path ) {
      return "https://helix.example/pentaho/api/repos/:public:Sales.xboard/xboard.view";
    }

    @Override
    public long setting( String key, long fallback ) {
      return settings.getOrDefault( key, fallback );
    }
  }

  @TempDir
  Path dir;
  Fake fake;
  CommentsStore store;
  long[] now = { 1_766_448_000_000L };
  CommentsResource res;

  @BeforeEach
  void setUp() {
    fake = new Fake();
    store = new CommentsStore( () -> dir );
    res = new CommentsResource( store, fake, new CommentsResource.AnchorCache(), Runnable::run, () -> now[0] );
  }

  static String body( String text, String member, String... mentions ) {
    ObjectNode b = Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", text );
    ObjectNode a = b.putObject( "anchor" ).put( "widget", "w1" ).put( "measure", "[Measures].[Sales]" );
    a.putArray( "members" ).add( member ).add( "[Time].[2026].[Q1]" );
    ArrayNode m = b.putArray( "mentions" );
    for ( String x : mentions ) {
      m.add( x );
    }
    return b.toString();
  }

  JsonNode list() {
    LoadTimeQueryResource.Reply r = res.doList( PATH );
    assertEquals( 200, r.status );
    return Json.MAPPER.valueToTree( r.body );
  }

  String add( String body ) {
    LoadTimeQueryResource.Reply r = res.doAdd( body );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    return ( (JsonNode) r.body ).path( "id" ).asText();
  }

  // ---------- who sees what ----------

  @Test
  void onlyPeopleWhoCanReadTheDashboardReachItsComments() {
    add( body( "West is behind plan", "[Region].[West]" ) );
    fake.user = "eve"; // not a reader
    assertEquals( 404, res.doList( PATH ).status );
    assertEquals( 404, res.doAdd( body( "hi", "[Region].[West]" ) ).status );
    assertEquals( 404, res.doPeople( PATH, "" ).status );
    assertEquals( 404, res.doDelete( PATH, "x" ).status );
    fake.user = null;
    assertEquals( 401, res.doList( PATH ).status );
  }

  @Test
  void aViewerWhoCannotSeeAPointGetsNothingAboutItNotEvenACount() {
    add( body( "West is behind plan", "[Region].[West]" ) );
    add( body( "East looks fine", "[Region].[East]" ) );
    // bob's role hides West
    fake.sees = ( u, a ) -> !( "bob".equals( u ) && a.toString().contains( "[Region].[West]" ) );
    fake.user = "bob";
    JsonNode out = list();
    assertEquals( 1, out.path( "comments" ).size() );
    assertEquals( "East looks fine", out.path( "comments" ).get( 0 ).path( "text" ).asText() );
    assertFalse( out.toString().contains( "West" ), "nothing names the hidden point" );
    Set<String> keys = new HashSet<>();
    out.fieldNames().forEachRemaining( keys::add );
    assertEquals( Set.of( "comments", "canMention", "maxChars" ), keys, "no count of withheld comments" );
    // and bob can't comment on, or reply on, the point he can't see
    assertEquals( 404, res.doAdd( body( "?", "[Region].[West]" ) ).status );
  }

  @Test
  void eachDistinctPointIsCheckedOncePerRequestAndKeptForAMinute() {
    for ( int i = 0; i < 5; i++ ) {
      add( body( "note " + i, "[Region].[West]" ) ); // one point, five comments
    }
    add( body( "other", "[Region].[East]" ) );
    fake.user = "bob";
    fake.checks = 0;
    assertEquals( 6, list().path( "comments" ).size() );
    assertEquals( 2, fake.checks, "two distinct points, two checks" );
    list();
    assertEquals( 2, fake.checks, "kept for a minute" );
    now[0] += 61_000;
    list();
    assertEquals( 4, fake.checks, "checked again after a minute" );
    fake.user = "carol"; // the cache is per user
    list();
    assertEquals( 6, fake.checks );
  }

  @Test
  void pointsPastTheCheckCapAreWithheld() {
    fake.settings.put( "comments-anchor-checks-per-request", 3L );
    for ( int i = 0; i < 5; i++ ) {
      add( body( "note " + i, "[Region].[R" + i + "]" ) );
    }
    fake.user = "bob";
    fake.checks = 0;
    JsonNode out = list();
    assertEquals( 3, fake.checks );
    List<String> texts = new ArrayList<>();
    out.path( "comments" ).forEach( c -> texts.add( c.path( "text" ).asText() ) );
    assertEquals( List.of( "note 2", "note 3", "note 4" ), texts, "the newest points are checked; the rest are withheld" );
  }

  @Test
  void aPointThatCannotBeCheckedIsWithheld() {
    add( body( "West is behind plan", "[Region].[West]" ) );
    fake.user = "bob";
    fake.sees = ( u, a ) -> false; // a failing query, a removed widget, ...
    assertEquals( 0, list().path( "comments" ).size() );
  }

  // ---------- text ----------

  @Test
  void commentsArePlainTextWithinTheLimit() throws Exception {
    assertEquals( "two\nlines", CommentsResource.text( Json.MAPPER.getNodeFactory().textNode( "  two\r\nlines  " ), 2000 ) );
    assertEquals( 400, res.doAdd( body( "   ", "[Region].[West]" ) ).status );
    assertEquals( 400, res.doAdd( body( "bell\u0007", "[Region].[West]" ) ).status );
    assertEquals( 400, res.doAdd( body( "evil\u202Etxt.exe", "[Region].[West]" ) ).status );
    assertEquals( 400, res.doAdd( body( "x".repeat( 2001 ), "[Region].[West]" ) ).status );
    add( body( "x".repeat( 2000 ), "[Region].[West]" ) );
    // markup is kept as the text it is; the browser shows it as text
    String id = add( body( "<img src=x onerror=alert(1)>", "[Region].[West]" ) );
    assertTrue( list().toString().contains( "<img src=x onerror=alert(1)>" ) );
    assertFalse( id.isEmpty() );
  }

  @Test
  void anchorsAreCheckedAndNeverCarryValues() {
    String bad = Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", "x" ).set( "anchor",
      Json.parse( "{\"widget\":\"w1\",\"members\":[\"[Region].[West]} ON 0 FROM [Other] --\"]}" ) ).toString();
    assertEquals( 400, res.doAdd( bad ).status );
    String both = Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", "x" ).set( "anchor",
      Json.parse( "{\"widget\":\"w1\",\"members\":[\"[A].[B]\"],\"cells\":[{\"column\":\"c\",\"value\":\"v\"}]}" ) ).toString();
    assertEquals( 400, res.doAdd( both ).status );
    String extra = Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", "x" ).set( "anchor",
      Json.parse( "{\"widget\":\"w1\",\"members\":[\"[Region].[West]\"],\"value\":123456}" ) ).toString();
    add( extra );
    assertFalse( list().toString().contains( "123456" ), "only the anchor's own fields are kept" );
  }

  // ---------- mentions, the picker and email ----------

  @Test
  void thePickerIsOnlyForPeopleWhoCanShareAndListsOnlyReaders() {
    fake.user = "bob"; // reads, can't share
    assertEquals( 403, res.doPeople( PATH, "" ).status );
    fake.user = "alice";
    JsonNode people = Json.MAPPER.valueToTree( res.doPeople( PATH, "" ).body );
    List<String> names = new ArrayList<>();
    people.path( "people" ).forEach( p -> names.add( p.path( "name" ).asText() ) );
    assertEquals( List.of( "bob", "carol", "dave" ), names, "readers only, not eve, not alice herself" );
    JsonNode c = Json.MAPPER.valueToTree( res.doPeople( PATH, "CA" ).body );
    assertEquals( 1, c.path( "people" ).size() );
    // at most 20
    for ( int i = 0; i < 30; i++ ) {
      fake.users.add( "user" + i );
      fake.readers.add( "user" + i );
    }
    assertEquals( 20, Json.MAPPER.valueToTree( res.doPeople( PATH, "user" ).body ).path( "people" ).size() );
    // administrators may use it too
    fake.user = "dave";
    fake.admins.add( "dave" );
    assertEquals( 200, res.doPeople( PATH, "b" ).status );
  }

  @Test
  void mentionsReachOnlyReadersAndOnlyFromPeopleWhoCanShare() throws Exception {
    // eve can't read it; zed doesn't exist; alice is the author
    String id = add( body( "please check @bob", "[Region].[West]", "bob", "eve", "zed", "alice", "bob" ) );
    JsonNode c = list().path( "comments" ).get( 0 );
    assertEquals( "[\"bob\"]", c.path( "mentions" ).toString() );
    assertEquals( 1, store.inbox( "bob" ).size() );
    assertEquals( 0, store.inbox( "eve" ).size() );
    assertEquals( id, store.inbox( "bob" ).get( 0 ).path( "comment" ).asText() );
    // a reader who can't share: mentions are dropped without saying so
    fake.user = "bob";
    add( body( "@carol look", "[Region].[West]", "carol" ) );
    assertEquals( 0, store.inbox( "carol" ).size() );
    // more than ten is refused
    fake.user = "alice";
    String[] many = new String[ 11 ];
    for ( int i = 0; i < 11; i++ ) {
      many[i] = "u" + i;
    }
    assertEquals( 400, res.doAdd( body( "x", "[Region].[West]", many ) ).status );
  }

  @Test
  void mentionEmailsSayWhoAndWhereButNeverTheComment() {
    add( body( "West is 12% behind plan", "[Region].[West]", "bob", "dave" ) );
    assertEquals( 1, fake.sent.size(), "dave has no address, so he gets the badge only" );
    String[] mail = fake.sent.get( 0 );
    assertEquals( "bob@example.com", mail[0] );
    assertEquals( "alice mentioned you on Sales", mail[1] );
    assertTrue( mail[2].contains( "alice mentioned you in a comment on the dashboard \"Sales\"" ) );
    assertTrue( mail[2].contains( "https://helix.example/pentaho/api/repos/:public:Sales.xboard/xboard.view" ) );
    assertFalse( mail[2].contains( "12%" ) || mail[2].contains( "West" ) || mail[2].contains( "behind" ), "no text, point or value" );
    assertFalse( mail[1].contains( "12%" ) || mail[1].contains( "West" ) );
  }

  @Test
  void withoutTheServersEmailMentionsGoToTheInboxOnly() throws Exception {
    fake.mailSetUp = false;
    add( body( "look", "[Region].[West]", "bob" ) );
    assertTrue( fake.sent.isEmpty() );
    fake.user = "bob";
    JsonNode inbox = Json.MAPPER.valueToTree( res.doInbox().body );
    assertEquals( 1, inbox.path( "mentions" ).size() );
    JsonNode m = inbox.path( "mentions" ).get( 0 );
    assertEquals( PATH, m.path( "path" ).asText() );
    assertEquals( "alice", m.path( "by" ).asText() );
    assertFalse( m.has( "text" ) );
    // once bob can't read the dashboard, the mention isn't listed
    fake.readers.remove( "bob" );
    assertEquals( 0, Json.MAPPER.valueToTree( res.doInbox().body ).path( "mentions" ).size() );
    assertEquals( 200, res.doClearInbox().status );
    assertEquals( 0, store.inbox( "bob" ).size() );
  }

  @Test
  void mentionEmailsAreCappedPerAuthorPerDay() {
    fake.settings.put( "comments-emails-per-user-day", 2L );
    for ( int i = 0; i < 4; i++ ) {
      add( body( "n" + i, "[Region].[West]", "bob" ) );
    }
    assertEquals( 2, fake.sent.size() );
    now[0] += 24 * 3600_000L;
    add( body( "next day", "[Region].[West]", "bob" ) );
    assertEquals( 3, fake.sent.size() );
  }

  // ---------- caps ----------

  @Test
  void commentsAreCappedPerUserPerDayAndPerDashboard() {
    fake.settings.put( "comments-per-user-day", 3L );
    for ( int i = 0; i < 3; i++ ) {
      add( body( "n" + i, "[Region].[West]" ) );
    }
    assertEquals( 429, res.doAdd( body( "n3", "[Region].[West]" ) ).status );
    fake.user = "bob";
    fake.settings.put( "comments-per-dashboard", 4L );
    add( body( "b0", "[Region].[West]" ) );
    assertEquals( 409, res.doAdd( body( "b1", "[Region].[West]" ) ).status );
  }

  // ---------- replies and deletes ----------

  @Test
  void repliesAreOneLevelOnTheirParentsPoint() {
    String top = add( body( "West is behind plan", "[Region].[West]" ) );
    fake.user = "bob";
    String reply = add( Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", "agreed" ).put( "parent", top ).toString() );
    JsonNode cs = list().path( "comments" );
    assertEquals( cs.get( 0 ).path( "anchor" ), cs.get( 1 ).path( "anchor" ) );
    assertEquals( top, cs.get( 1 ).path( "parent" ).asText() );
    assertEquals( 404, res.doAdd( Json.MAPPER.createObjectNode().put( "path", PATH ).put( "text", "x" ).put( "parent", reply ).toString() ).status );
    // and a reply is withheld with its parent from someone who can't see the point
    fake.user = "carol";
    fake.sees = ( u, a ) -> !"carol".equals( u );
    assertEquals( 0, list().path( "comments" ).size() );
  }

  @Test
  void authorsDeleteTheirOwnManagersAndAdministratorsAnyoneAndEveryDeleteIsAudited() throws Exception {
    String mine = add( body( "alice's note", "[Region].[West]" ) );
    fake.user = "bob";
    String bobs = add( body( "bob's note", "[Region].[West]" ) );
    assertEquals( 403, res.doDelete( PATH, mine ).status, "bob can't delete alice's" );
    assertEquals( 200, res.doDelete( PATH, bobs ).status );
    fake.user = "alice"; // manages the dashboard
    assertEquals( 200, res.doDelete( PATH, mine ).status );
    assertEquals( 404, res.doDelete( PATH, "no-such-id" ).status );
    JsonNode cs = list().path( "comments" );
    assertEquals( 2, cs.size() );
    for ( JsonNode c : cs ) {
      assertTrue( c.path( "deleted" ).asBoolean() );
      assertFalse( c.has( "text" ) );
    }
    String stored = Files.readString( store.dashboardFile( FILE_ID ), StandardCharsets.UTF_8 );
    assertFalse( stored.contains( "note" ), "the text is gone from the file, not just hidden" );
    List<String> audit = Files.readAllLines( dir.resolve( "audit.log" ) );
    assertEquals( 2, audit.size() );
    assertTrue( audit.get( 0 ).contains( "\"actor\":\"bob\"" ) && audit.get( 0 ).contains( bobs ) );
    assertTrue( audit.get( 1 ).contains( "\"actor\":\"alice\"" ) && audit.get( 1 ).contains( "by alice" ) );
    assertFalse( String.join( "\n", audit ).contains( "note" ), "the audit never holds the text" );
  }

  @Test
  void administratorsCanDeleteEverythingOneUserWrote() throws Exception {
    fake.user = "bob";
    add( body( "b1", "[Region].[West]" ) );
    add( body( "b2", "[Region].[East]" ) );
    fake.user = "carol";
    add( body( "c1", "[Region].[West]" ) );
    assertEquals( 403, res.doDeleteByUser( "bob" ).status );
    fake.admins.add( "carol" );
    LoadTimeQueryResource.Reply r = res.doDeleteByUser( "bob" );
    assertEquals( 200, r.status );
    assertEquals( 2, ( (Map<?, ?>) r.body ).get( "deleted" ) );
    long left = 0;
    for ( JsonNode c : list().path( "comments" ) ) {
      left += c.has( "text" ) ? 1 : 0;
    }
    assertEquals( 1, left );
    assertTrue( Files.readString( dir.resolve( "audit.log" ) ).contains( "deleted 2 comment(s) by bob" ) );
  }

  // ---------- the store ----------

  @Test
  void writesAreAtomicAndConcurrentCommentsAreAllKept() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool( 8 );
    CountDownLatch go = new CountDownLatch( 1 );
    for ( int t = 0; t < 8; t++ ) {
      int n = t;
      pool.execute( () -> {
        try {
          go.await();
          for ( int i = 0; i < 20; i++ ) {
            String id = n + "-" + i;
            store.update( FILE_ID, f -> f.withArray( "comments" ).addObject().put( "id", id ) );
          }
        } catch ( Exception e ) {
          throw new RuntimeException( e );
        }
      } );
    }
    go.countDown();
    pool.shutdown();
    assertTrue( pool.awaitTermination( 30, TimeUnit.SECONDS ) );
    assertEquals( 160, store.read( FILE_ID ).path( "comments" ).size() );
    try ( var files = Files.list( dir ) ) {
      assertTrue( files.noneMatch( p -> p.getFileName().toString().startsWith( ".tmp-" ) ), "no temporary files left" );
    }
  }

  @Test
  void theSweepRemovesTheCommentsOfDeletedDashboards() throws Exception {
    store.update( "gone", f -> f.withArray( "comments" ).addObject().put( "id", "1" ) );
    store.update( FILE_ID, f -> f.withArray( "comments" ).addObject().put( "id", "2" ) );
    assertEquals( 1, store.sweep( id -> !"gone".equals( id ) ) );
    assertFalse( Files.exists( store.dashboardFile( "gone" ) ) );
    assertTrue( Files.exists( store.dashboardFile( FILE_ID ) ) );
    assertTrue( Files.readString( dir.resolve( "audit.log" ) ).contains( "\"action\":\"sweep\"" ) );
    // unsure whether it exists: kept
    assertEquals( 0, store.sweep( id -> {
      throw new IllegalStateException( "repository down" );
    } ) );
    assertTrue( Files.exists( store.dashboardFile( FILE_ID ) ) );
  }

  @Test
  void commentsFollowTheFileIdNotThePath() throws Exception {
    add( body( "kept", "[Region].[West]" ) );
    assertTrue( store.dashboardFile( FILE_ID ).getFileName().toString().matches( "c-[0-9a-f]{64}\\.json" ) );
    assertEquals( FILE_ID, store.read( FILE_ID ).path( "fileId" ).asText() );
    assertNull( new CommentsResource.AnchorCache().get( "x", 0 ) );
  }
}
