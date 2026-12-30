/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where a metric is used (CWBA-803): the system-side index and what each caller may learn from it. */
class MetricUsageTest {
  @TempDir
  Path dir;

  /** A repository in memory: folders, files with text and modification times, and who may open which file. */
  static final class Repo implements MetricUsage.Repo {
    final Map<String, MetricUsage.Item> items = new HashMap<>();
    final Map<String, String> text = new HashMap<>();
    final List<String> reads = new ArrayList<>();
    int systemRuns;
    long tick = 1;

    void folder( String path ) {
      items.put( path, new MetricUsage.Item( "id:" + path, path, true, 0 ) );
    }

    void file( String path, String json ) {
      items.put( path, new MetricUsage.Item( "id:" + path, path, false, tick++ ) );
      text.put( "id:" + path, json );
    }

    @Override
    public <T> T asSystem( Callable<T> work ) throws Exception {
      systemRuns++;
      return work.call();
    }

    @Override
    public List<MetricUsage.Item> children( String folder ) {
      List<MetricUsage.Item> out = new ArrayList<>();
      for ( MetricUsage.Item it : items.values() ) {
        String parent = it.path.substring( 0, it.path.lastIndexOf( '/' ) );
        if ( parent.equals( folder ) ) {
          out.add( it );
        }
      }
      return out;
    }

    @Override
    public MetricUsage.Item file( String path ) {
      return items.get( path );
    }

    @Override
    public String read( String id, int max ) {
      reads.add( id );
      String t = text.get( id );
      if ( t == null ) {
        throw new IllegalStateException( "gone" );
      }
      return t;
    }
  }

  static String board( String... widgets ) {
    return "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"D\",\"widgets\":[" + String.join( ",", widgets ) + "]}";
  }

  static String inline( String... metrics ) {
    StringBuilder m = new StringBuilder();
    for ( String id : metrics ) {
      m.append( m.length() == 0 ? "" : "," ).append( "{\"kind\":\"calc\",\"metric\":\"" ).append( id ).append( "\"}" );
    }
    return "{\"id\":\"w" + metrics.length + "\",\"type\":\"analysis\",\"query\":{\"kind\":\"analysis\",\"spec\":{\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"measures\":[" + m + "]}}}";
  }

  static String shows( String path ) {
    return "{\"id\":\"f\",\"type\":\"analysis\",\"path\":\"" + path + "\"}";
  }

  static String view( String metric ) {
    return "{\"version\":1,\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"measures\":[{\"metric\":\"" + metric + "\"}]}";
  }

  static Repo sample() {
    Repo r = new Repo();
    r.folder( "/public" );
    r.folder( "/public/Sales" );
    r.folder( "/home" );
    r.folder( "/home/suzy" );
    r.file( "/public/Sales/a.xboard", board( inline( "m-1", "m-2" ) ) );
    r.file( "/public/Sales/b.xboard", board( shows( "/public/Sales/avg.xview" ) ) );
    r.file( "/public/Sales/avg.xview", view( "m-1" ) );
    r.file( "/public/Sales/lonely.xview", view( "m-3" ) );
    r.file( "/home/suzy/c.xboard", board( inline( "m-1" ) ) );
    r.file( "/home/suzy/notes.txt", "not json" );
    return r;
  }

  long[] now = { 1_000_000 };

  MetricUsage index( Repo r ) {
    return new MetricUsage( r, () -> now[0], () -> 5 * 60_000L, () -> 20_000, () -> 60_000, Runnable::run );
  }

  @Test
  void dashboardsAreFoundByInlineAnalysesAndTheAnalysesTheyShowAndSavedAnalysesByTheirOwn() {
    Repo r = sample();
    MetricUsage u = index( r );
    MetricUsage.Snapshot s = u.current();
    assertEquals( List.of( "id:/home/suzy/c.xboard", "id:/public/Sales/a.xboard", "id:/public/Sales/b.xboard" ), s.dashboards( "m-1" ) );
    assertEquals( List.of( "id:/public/Sales/a.xboard" ), s.dashboards( "m-2" ) );
    // saved analyses are listed by their own measures (CWBA-814), whether a dashboard shows them or not
    assertEquals( List.of(), s.dashboards( "m-3" ) );
    assertEquals( List.of( "id:/public/Sales/lonely.xview" ), s.analyses( "m-3" ) );
    assertEquals( List.of( "id:/public/Sales/avg.xview" ), s.analyses( "m-1" ) );
    assertEquals( List.of(), s.analyses( "m-2" ) );
    assertFalse( r.reads.contains( "id:/home/suzy/notes.txt" ) );
    // each file is read once, even when a dashboard shows it
    assertEquals( r.reads.size(), new HashSet<>( r.reads ).size() );
    assertEquals( 1, r.systemRuns );
    assertEquals( 3, u.lastCounts().dashboards );
    assertEquals( 2, u.lastCounts().analyses );
    assertEquals( 0, u.lastCounts().errors );
  }

  @Test
  void aRescanReadsOnlyChangedFilesAndForgetsDeletedOnes() {
    Repo r = sample();
    MetricUsage u = index( r );
    u.current();
    r.reads.clear();
    // still fresh: no scan
    now[0] += 60_000;
    u.current();
    assertEquals( 1, r.systemRuns );
    r.file( "/public/Sales/a.xboard", board( inline( "m-2" ) ) );
    r.items.remove( "/home/suzy/c.xboard" );
    r.file( "/public/Sales/avg.xview", view( "m-9" ) );
    now[0] += 5 * 60_000;
    MetricUsage.Snapshot s = u.current();
    assertEquals( 2, r.systemRuns );
    assertEquals( Set.of( "id:/public/Sales/a.xboard", "id:/public/Sales/avg.xview" ), new HashSet<>( r.reads ) );
    assertEquals( List.of(), s.dashboards( "m-1" ) );
    assertEquals( List.of( "id:/public/Sales/b.xboard" ), s.dashboards( "m-9" ) );
    assertEquals( List.of( "id:/public/Sales/avg.xview" ), s.analyses( "m-9" ) );
    assertEquals( List.of(), s.analyses( "m-1" ) );
  }

  @Test
  void unreadableFilesAreCountedAndTheScanGoesOn() {
    Repo r = sample();
    r.file( "/public/Sales/broken.xboard", "{not json" );
    r.items.put( "/public/Sales/gone.xboard", new MetricUsage.Item( "id:gone", "/public/Sales/gone.xboard", false, 5 ) );
    MetricUsage u = index( r );
    MetricUsage.Snapshot s = u.current();
    assertEquals( 2, u.lastCounts().errors );
    assertEquals( 3, s.dashboards( "m-1" ).size() );
  }

  @Test
  void theFileLimitMakesThePartialIndex() {
    Repo r = sample();
    MetricUsage u = new MetricUsage( r, () -> now[0], () -> 5 * 60_000L, () -> 2, () -> 60_000, Runnable::run );
    MetricUsage.Snapshot s = u.current();
    assertTrue( s.partial );
    assertTrue( u.lastCounts().dashboards < 3 );
  }

  @Test
  void noIndexYetWhileTheFirstScanRuns() {
    Repo r = sample();
    List<Runnable> queued = new ArrayList<>();
    MetricUsage u = new MetricUsage( r, () -> now[0], () -> 5 * 60_000L, () -> 20_000, () -> 60_000, queued::add );
    assertNull( u.current() );
    assertNull( u.current() );
    assertEquals( 1, queued.size() );
    queued.get( 0 ).run();
    assertEquals( 3, u.current().dashboards( "m-1" ).size() );
  }

  // ---- the endpoint ----

  MetricsTest.World world = new MetricsTest.World();
  Set<String> canOpen = new HashSet<>();
  int opens;

  MetricsResource resource( MetricCatalog cat, MetricUsage u ) {
    return MetricsTest.resource( cat, world, () -> u, id -> {
      opens++;
      return canOpen.contains( id ) ? new String[] { id.substring( 3 ), "Title of " + id.substring( 3 ) } : null;
    } );
  }

  String metricId( MetricCatalog cat ) {
    world.user = "admin";
    world.admin = true;
    MetricsResource res = MetricsTest.resource( cat, world );
    JsonNode m = MetricsTest.body( res.createReply( MetricsTest.metric( "Average price", "SteelWheelsSales" ) ) );
    world.user = "suzy";
    world.admin = false;
    return m.path( "id" ).asText();
  }

  MetricCatalog catalog() {
    return new MetricCatalog( () -> dir.resolve( "catalog.json" ), Clock.fixed( Instant.parse( "2026-12-23T10:00:00Z" ), ZoneOffset.UTC ) );
  }

  /** A repository whose dashboards use the given metric id. */
  static Repo using( String metric, int boards ) {
    Repo r = new Repo();
    r.folder( "/public" );
    r.folder( "/home" );
    for ( int i = 0; i < boards; i++ ) {
      r.file( String.format( "/public/d%04d.xboard", i ), board( inline( metric ) ) );
    }
    return r;
  }

  @Test
  void aViewerSeesOnlyDashboardsTheyCanOpenAndNoHintOfTheRest() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    MetricsResource res = resource( cat, index( using( id, 3 ) ) );
    canOpen.add( "id:/public/d0001.xboard" );
    JsonNode r = MetricsTest.body( res.usageReply( id ) );
    assertEquals( 1, r.path( "count" ).asInt() );
    assertEquals( "/public/d0001.xboard", r.path( "dashboards" ).get( 0 ).path( "path" ).asText() );
    assertEquals( "Title of /public/d0001.xboard", r.path( "dashboards" ).get( 0 ).path( "title" ).asText() );
    assertFalse( r.has( "more" ) );
    assertFalse( r.has( "unchecked" ) );
    assertFalse( r.toString().contains( "d0000" ) );
    assertFalse( r.toString().contains( "d0002" ) );
  }

  @Test
  void certifiersAndAdministratorsGetHowManyMoreButNeverWhich() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    world.settings = "{\"certifyRole\":\"Business Analyst\"}";
    world.roles.add( "Business Analyst" );
    MetricsResource res = resource( cat, index( using( id, 3 ) ) );
    canOpen.add( "id:/public/d0002.xboard" );
    JsonNode r = MetricsTest.body( res.usageReply( id ) );
    assertEquals( 1, r.path( "count" ).asInt() );
    assertEquals( 2, r.path( "more" ).asInt() );
    assertEquals( 1, r.path( "dashboards" ).size() );
    assertFalse( r.toString().contains( "d0000" ) );
  }

  @Test
  void theListIsCappedAndRepliesAreKeptAMinute() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    MetricsResource res = resource( cat, index( using( id, 250 ) ) );
    for ( int i = 0; i < 250; i++ ) {
      canOpen.add( String.format( "id:/public/d%04d.xboard", i ) );
    }
    JsonNode r = MetricsTest.body( res.usageReply( id ) );
    assertEquals( 250, r.path( "count" ).asInt() );
    assertEquals( MetricsResource.USAGE_LISTED, r.path( "dashboards" ).size() );
    assertEquals( 250, opens );
    res.usageReply( id );
    assertEquals( 250, opens );
  }

  @Test
  void checksAsTheCallerStopAtTheCapAndOnlyCertifiersLearnSomeWereLeft() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    Repo repo = using( id, 260 );
    MetricUsage u = new MetricUsage( repo, () -> now[0], () -> 5 * 60_000L, () -> 20_000, () -> 60_000, Runnable::run, () -> 10 );
    canOpen.add( "id:/public/d0003.xboard" );
    JsonNode viewer = MetricsTest.body( resource( cat, u ).usageReply( id ) );
    // the cap is never below the listed 200
    assertEquals( MetricsResource.USAGE_LISTED, opens );
    assertEquals( 1, viewer.path( "count" ).asInt() );
    assertFalse( viewer.has( "more" ) );
    assertFalse( viewer.has( "unchecked" ) );
    world.settings = "{\"certifyRole\":\"Business Analyst\"}";
    world.roles.add( "Business Analyst" );
    JsonNode certifier = MetricsTest.body( resource( cat, u ).usageReply( id ) );
    assertEquals( 199, certifier.path( "more" ).asInt() );
    assertEquals( 60, certifier.path( "unchecked" ).asInt() );
  }

  @Test
  void savedAnalysesAreAGroupOfTheirOwnUnderTheSameRules() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    Repo repo = using( id, 1 );
    repo.file( "/public/mine.xview", view( id ) );
    repo.file( "/public/secret.xview", view( id ) );
    MetricUsage u = index( repo );
    canOpen.add( "id:/public/mine.xview" );
    JsonNode viewer = MetricsTest.body( resource( cat, u ).usageReply( id ) );
    assertEquals( 0, viewer.path( "count" ).asInt() );
    assertEquals( 1, viewer.path( "analysisCount" ).asInt() );
    assertEquals( "/public/mine.xview", viewer.path( "analyses" ).get( 0 ).path( "path" ).asText() );
    assertFalse( viewer.has( "analysisMore" ) );
    assertFalse( viewer.toString().contains( "secret" ) );
    world.user = "admin";
    world.admin = true;
    JsonNode admin = MetricsTest.body( resource( cat, u ).usageReply( id ) );
    assertEquals( 1, admin.path( "more" ).asInt() );
    assertEquals( 1, admin.path( "analysisMore" ).asInt() );
    assertFalse( admin.toString().contains( "secret" ) );
  }

  @Test
  void aMetricTheCallerCantSeeIsAnsweredAsMissing() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    world.hidden.add( "SteelWheelsSales" );
    MetricsResource res = resource( cat, index( using( id, 2 ) ) );
    canOpen.add( "id:/public/d0000.xboard" );
    assertEquals( 404, res.usageReply( id ).status );
    assertEquals( 404, res.usageReply( "m-nope" ).status );
    assertEquals( 0, opens );
    world.user = null;
    assertEquals( 401, res.usageReply( id ).status );
  }

  @Test
  void whileTheFirstScanRunsTheReplySaysSo() {
    MetricCatalog cat = catalog();
    String id = metricId( cat );
    MetricUsage u = new MetricUsage( using( id, 1 ), () -> now[0], () -> 60_000L, () -> 10, () -> 60_000, r -> { } );
    JsonNode r = MetricsTest.body( resource( cat, u ).usageReply( id ) );
    assertTrue( r.path( "indexing" ).asBoolean() );
    assertFalse( r.has( "count" ) );
  }
}
