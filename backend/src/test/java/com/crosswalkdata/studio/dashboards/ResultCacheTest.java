/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;
import org.springframework.security.core.GrantedAuthority;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultCacheTest {
  static final ExecutorService POOL = Executors.newFixedThreadPool( 4 );

  @AfterAll
  static void stop() {
    POOL.shutdownNow();
  }

  /** A server in miniature: who is asking, a generation per source, and who may read what. */
  static class FakeSources implements ResultCache.Sources {
    String scope = "alice|Power User";
    final Map<String, Integer> generation = new HashMap<>();
    final Set<String> denied = new HashSet<>();

    static String source( String ext, JsonNode req ) {
      return ext + ":" + ( "xview".equals( ext ) ? req.path( "catalog" ).asText() : req.path( "domain" ).asText() );
    }

    @Override
    public String scope() {
      return scope;
    }

    @Override
    public String stamp( String ext, JsonNode req ) {
      return String.valueOf( generation.getOrDefault( source( ext, req ), 0 ) );
    }

    @Override
    public boolean canRead( String ext, JsonNode req ) {
      return !denied.contains( scope + "@" + source( ext, req ) );
    }

    void flush( String source ) {
      generation.merge( source, 1, Integer::sum );
    }
  }

  final FakeSources sources = new FakeSources();
  final AtomicLong now = new AtomicLong( 1_000_000 );
  ResultCache.Settings settings = new ResultCache.Settings( 300_000, 64L << 20, 2L << 20 );
  final ResultCache cache = new ResultCache( sources, () -> settings, now::get );
  final AtomicInteger runs = new AtomicInteger();

  static final String SIX = "{\"queries\":["
    + "{\"id\":\"w1\",\"kind\":\"olap\",\"request\":{\"catalog\":\"SteelWheels\",\"mdx\":\"SELECT 1\"}},"
    + "{\"id\":\"w2\",\"kind\":\"olap\",\"request\":{\"catalog\":\"SteelWheels\",\"mdx\":\"SELECT 2\"}},"
    + "{\"id\":\"w3\",\"kind\":\"olap\",\"request\":{\"catalog\":\"SteelWheels\",\"mdx\":\"SELECT 3\"}},"
    + "{\"id\":\"w4\",\"kind\":\"meta\",\"request\":{\"domain\":\"orders\",\"model\":\"m\",\"columns\":[\"a\"]}},"
    + "{\"id\":\"w5\",\"kind\":\"meta\",\"request\":{\"domain\":\"orders\",\"model\":\"m\",\"columns\":[\"b\"]}},"
    + "{\"id\":\"w6\",\"kind\":\"meta\",\"request\":{\"domain\":\"orders\",\"model\":\"m\",\"columns\":[\"c\"]}}]}";

  /** The lines of one batch, by query id; the runner answers who ran it and with which request. */
  Map<String, JsonNode> open( String body ) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    String who = Json.MAPPER.writeValueAsString( sources.scope );
    QueryBatch.parse( Json.parse( body ) ).run( POOL, ( ext, req ) -> {
      runs.incrementAndGet();
      return "{\"for\":" + who + ",\"req\":" + req + "}";
    }, t -> t, out, QueryBatch.DEFAULT_LIMITS, cache );
    Map<String, JsonNode> m = new HashMap<>();
    for ( String l : out.toString( StandardCharsets.UTF_8 ).split( "\n" ) ) {
      JsonNode n = Json.parse( l );
      m.put( n.path( "id" ).asText(), n );
    }
    return m;
  }

  @Test
  void aSecondOpenOfASixWidgetDashboardIsServedFromTheCache() throws Exception {
    Map<String, JsonNode> first = open( SIX );
    assertEquals( 6, runs.get() );
    first.values().forEach( n -> assertTrue( n.path( "cachedAt" ).isMissingNode() ) );
    now.addAndGet( 5_000 );
    Map<String, JsonNode> second = open( SIX );
    assertEquals( 6, runs.get(), "no query ran again" );
    for ( String id : first.keySet() ) {
      assertEquals( first.get( id ).path( "result" ), second.get( id ).path( "result" ) );
      assertEquals( 1_000_000, second.get( id ).path( "cachedAt" ).asLong() );
    }
    assertEquals( 6L, cache.stats().get( "hits" ) );
  }

  @Test
  void aFlushForcesFreshResultsForWhatItConcerns() throws Exception {
    open( SIX );
    sources.flush( "xview:SteelWheels" ); // a Mondrian cache flush
    Map<String, JsonNode> after = open( SIX );
    assertEquals( 9, runs.get(), "the three OLAP queries ran again, the model queries didn't" );
    assertTrue( after.get( "w1" ).path( "cachedAt" ).isMissingNode() );
    assertFalse( after.get( "w4" ).path( "cachedAt" ).isMissingNode() );
    sources.flush( "xtable:orders" ); // the metadata domain changed
    open( SIX );
    assertEquals( 12, runs.get() );
    open( SIX );
    assertEquals( 12, runs.get() );
  }

  @Test
  void anAdministratorsClearForcesFreshResults() throws Exception {
    open( SIX );
    cache.clear();
    open( SIX );
    assertEquals( 12, runs.get() );
  }

  @Test
  void oneUserNeverGetsAnothersRows() throws Exception {
    open( SIX );
    sources.scope = "bob|Power User";
    Map<String, JsonNode> bob = open( SIX );
    assertEquals( 12, runs.get() );
    bob.values().forEach( n -> {
      assertTrue( n.path( "cachedAt" ).isMissingNode() );
      assertEquals( "bob|Power User", n.path( "result" ).path( "for" ).asText() );
    } );
  }

  @Test
  void otherRolesAreAnotherKeyAndNobodySignedInIsNeverCached() throws Exception {
    open( SIX );
    sources.scope = "alice|Power User|Sales EMEA";
    open( SIX );
    assertEquals( 12, runs.get() );
    sources.scope = null;
    open( SIX );
    open( SIX );
    assertEquals( 24, runs.get() );
  }

  @Test
  void aCachedResultIsNotServedOnceTheUserMayNoLongerReadTheSource() throws Exception {
    open( SIX );
    sources.denied.add( "alice|Power User@xtable:orders" );
    Map<String, JsonNode> m = open( SIX );
    assertEquals( 9, runs.get() );
    assertTrue( m.get( "w4" ).path( "cachedAt" ).isMissingNode() );
  }

  @Test
  void aRefreshRunsTheQueryAndReplacesTheCachedResult() throws Exception {
    open( SIX );
    now.addAndGet( 60_000 );
    Map<String, JsonNode> m = open( SIX.replace( "\"id\":\"w2\",", "\"id\":\"w2\",\"fresh\":true," ) );
    assertEquals( 7, runs.get() );
    assertTrue( m.get( "w2" ).path( "cachedAt" ).isMissingNode() );
    assertEquals( 1_000_000, m.get( "w1" ).path( "cachedAt" ).asLong() );
    Map<String, JsonNode> again = open( SIX );
    assertEquals( 1_060_000, again.get( "w2" ).path( "cachedAt" ).asLong() );
  }

  @Test
  void resultsExpireAfterTheTimeToLiveAndZeroTurnsTheCacheOff() throws Exception {
    open( SIX );
    now.addAndGet( 300_000 );
    open( SIX );
    assertEquals( 12, runs.get() );
    settings = new ResultCache.Settings( 0, 64L << 20, 2L << 20 );
    open( SIX );
    open( SIX );
    assertEquals( 24, runs.get() );
  }

  @Test
  void errorsAndOversizedResultsAreNotKeptAndTheLeastRecentlyUsedGoFirst() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    QueryBatch.parse( Json.parse( SIX ) ).run( POOL, ( ext, req ) -> {
      throw new org.pentaho.studio.common.PluginQueries.Failure( 500, "boom" );
    }, t -> t, out, QueryBatch.DEFAULT_LIMITS, cache );
    assertEquals( 0, cache.stats().get( "entries" ) );

    String big = "x".repeat( 2000 );
    settings = new ResultCache.Settings( 300_000, 3 * ResultCache.bytesOf( "\"" + big + "\"" ), ResultCache.bytesOf( "\"" + big + "\"" ) );
    for ( int i = 0; i < 4; i++ ) {
      store( "q" + i, "\"" + big + "\"" );
    }
    assertEquals( 3, cache.stats().get( "entries" ) );
    assertNull( lookup( "q0" ).result(), "the eldest went" );
    store( "huge", "\"" + big + "x\"" );
    assertNull( lookup( "huge" ).result() );
  }

  private QueryBatch.Cache.Lookup lookup( String mdx ) {
    return cache.lookup( "xview", "{\"catalog\":\"c\",\"mdx\":\"" + mdx + "\"}", false );
  }

  private void store( String mdx, String result ) {
    lookup( mdx ).store( result );
  }

  @Test
  void queriesWithoutAKnownSourceAreNotCached() {
    ResultCache c = new ResultCache( new FakeSources() {
      @Override
      public String stamp( String ext, JsonNode req ) {
        return null;
      }
    }, () -> settings, now::get );
    assertNull( c.lookup( "xview", "{\"catalog\":\"c\",\"mdx\":\"m\"}", false ) );
  }

  @Test
  void theKeyCantBeForgedByMovingTextBetweenParts() {
    assertNotEquals( ResultCache.key( "ab", "c" ), ResultCache.key( "a", "bc" ) );
    List<GrantedAuthority> roles = new ArrayList<>();
    roles.add( () -> "Sales|EMEA" );
    String a = PlatformSources.scope( "u", roles, "en", null );
    roles.clear();
    roles.add( () -> "Sales" );
    roles.add( () -> "EMEA" );
    assertNotEquals( a, PlatformSources.scope( "u", roles, "en", null ) );
    assertEquals( PlatformSources.scope( "u", List.of( () -> "B", () -> "A" ), "en", null ),
      PlatformSources.scope( "u", List.of( () -> "A", () -> "B" ), "en", null ), "role order doesn't matter" );
    assertNotEquals( PlatformSources.scope( "u", roles, "en", "s1" ), PlatformSources.scope( "u", roles, "en", "s2" ) );
  }
}
