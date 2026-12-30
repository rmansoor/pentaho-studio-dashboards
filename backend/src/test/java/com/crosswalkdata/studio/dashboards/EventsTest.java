/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.Test;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventsTest {
  final AtomicLong now = new AtomicLong( 1_000 );
  final EventHub hub = new EventHub( now::get );

  @Test
  void listenersGetOnlyTheirTopicsAndAReconnectCatchesUp() throws Exception {
    EventHub.Listener a = hub.listen( Set.of( "etl:nightly" ), 0 );
    EventHub.Listener b = hub.listen( Set.of( "olap:flush" ), 0 );
    hub.publish( "etl:nightly", "{}" );
    EventHub.Event e = a.next( 10 );
    assertEquals( "etl:nightly", e.topic );
    assertNull( b.next( 10 ) );
    a.close();
    hub.publish( "etl:nightly", "{}" );
    hub.publish( "etl:other", "{}" );
    EventHub.Listener again = hub.listen( Set.of( "etl:nightly" ), e.id );
    assertEquals( e.id + 1, again.next( 10 ).id );
    assertNull( again.next( 10 ) );
    again.close();
    b.close();
    assertEquals( 0, hub.listenerCount() );
  }

  @Test
  void aListenerThatFallsBehindIsDroppedAndTheHubKeepsOnlyTheLatest() throws Exception {
    EventHub.Listener slow = hub.listen( Set.of( "live:orders" ), 0 );
    for ( int i = 0; i < EventHub.QUEUE + 1; i++ ) {
      hub.publish( "live:orders", "{\"value\":" + i + "}" );
    }
    assertEquals( 0, hub.listenerCount() );
    // it ends at once; its browser reconnects and catches up from the kept events
    assertThrows( EventHub.Dropped.class, () -> slow.next( 1 ) );
    for ( int i = 0; i < EventHub.KEPT; i++ ) {
      hub.publish( "etl:x", "{}" );
    }
    assertEquals( EventHub.KEPT, hub.kept().size() );
  }

  @Test
  void topicsAreWellFormed() {
    assertTrue( EventHub.validTopic( "olap:flush" ) );
    assertTrue( EventHub.validTopic( "etl:nightly-load.v2" ) );
    assertTrue( EventHub.validTopic( "file:/public/Steel Wheels/Sales.xview" ) );
    assertFalse( EventHub.validTopic( "file:relative" ) );
    assertFalse( EventHub.validTopic( "file:/a/../etc" ) );
    assertFalse( EventHub.validTopic( "etl:bad name" ) );
    assertFalse( EventHub.validTopic( "olap:other" ) );
    assertFalse( EventHub.validTopic( "other:x" ) );
  }

  static EventsResource.Caller caller( boolean admin, String... roles ) {
    return new EventsResource.Caller( "u", Set.of( roles ), admin );
  }

  static final EventsResource.Access ACCESS = new EventsResource.Access() {
    @Override
    public boolean domain( String d ) {
      return d.equals( "orders" );
    }

    @Override
    public boolean file( String p ) {
      if ( p.contains( "boom" ) ) {
        throw new IllegalStateException( "repository down" );
      }
      return p.startsWith( "/public/" );
    }
  };

  @Test
  void eachTopicIsCheckedAsTheCaller() {
    List<String> asked = List.of( "etl:nightly", "olap:flush", "meta:orders", "meta:hr", "file:/public/a.xview", "file:/home/bob/b.xview",
      "file:/public/boom", "live:orders", "live:temps", "live:secret", "bad topic", "etl:nightly" );
    String channels = "orders:Sales|Operations, temps:Authenticated, bad name:Sales";
    assertEquals( List.of( "etl:nightly", "olap:flush", "meta:orders", "file:/public/a.xview", "live:orders", "live:temps" ),
      List.copyOf( EventsResource.accepted( asked, caller( false, "Sales" ), ACCESS, channels ) ) );
    assertEquals( List.of( "etl:nightly", "olap:flush", "meta:orders", "file:/public/a.xview", "live:temps" ),
      List.copyOf( EventsResource.accepted( asked, caller( false, "Finance" ), ACCESS, channels ) ) );
    assertTrue( EventsResource.accepted( asked, caller( true ), ACCESS, "" ).contains( "live:secret" ) );
  }

  @Test
  void onlyAdministratorsAndPublisherRolesMayPublishAndOnlyWhatIsValid() {
    assertFalse( EventsResource.mayPublish( null, "ETL" ) );
    assertFalse( EventsResource.mayPublish( caller( false, "Sales" ), "ETL" ) );
    assertTrue( EventsResource.mayPublish( caller( false, "ETL" ), "Other, ETL" ) );
    assertTrue( EventsResource.mayPublish( caller( true ), "" ) );

    assertEquals( "etl:nightly", EventsResource.publish( hub, Json.parse( "{\"event\":\"nightly\",\"extra\":\"ignored\"}" ), 5 ).topic );
    EventHub.Event p = EventsResource.publish( hub, Json.parse( "{\"channel\":\"orders\",\"value\":12.5}" ), 5 );
    assertEquals( "live:orders", p.topic );
    assertEquals( "{\"value\":12.5,\"at\":5}", p.data );
    assertThrows( Json.BadRequest.class, () -> EventsResource.publish( hub, Json.parse( "{\"event\":\"a b\"}" ), 5 ) );
    assertThrows( Json.BadRequest.class, () -> EventsResource.publish( hub, Json.parse( "{\"channel\":\"c\",\"value\":\"x\"}" ), 5 ) );
    assertThrows( Json.BadRequest.class, () -> EventsResource.publish( hub, Json.parse( "{\"topic\":\"file:/x\"}" ), 5 ) );
  }

  @Test
  void theStreamSaysWhatIsAcceptedThenSendsEventsAndKeepAlives() throws Exception {
    EventHub.Listener l = hub.listen( Set.of( "etl:nightly" ), 0 );
    hub.publish( "etl:nightly", "{}" );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    EventsResource.stream( l, Set.of( "etl:nightly" ), out, System.currentTimeMillis() + 120, 50 );
    String s = out.toString( StandardCharsets.UTF_8 );
    assertTrue( s.startsWith( "retry: 5000\nevent: ready\ndata: {\"topics\":[\"etl:nightly\"]}\n\n" ), s );
    assertTrue( s.contains( "id: 1\nevent: etl:nightly\ndata: {\"at\":1000}\n\n" ), s );
    assertTrue( s.contains( ": keep-alive\n\n" ), s );
  }

  @Test
  void aClientThatGoesAwayEndsTheStream() {
    EventHub.Listener l = hub.listen( Set.of( "etl:nightly" ), 0 );
    OutputStream broken = new OutputStream() {
      @Override
      public void write( int b ) throws IOException {
        throw new IOException( "gone" );
      }
    };
    try ( l ) {
      assertThrows( IOException.class, () -> EventsResource.stream( l, Set.of( "etl:nightly" ), broken, Long.MAX_VALUE, 10 ) );
    }
    assertEquals( 0, hub.listenerCount() );
  }

  /** The platform cache manager, as regions of maps. */
  final Map<String, Map<Object, Object>> regions = new HashMap<>();
  final ICacheManager cm = (ICacheManager) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { ICacheManager.class },
    ( p, m, a ) -> {
      switch ( m.getName() ) {
        case "cacheEnabled":
          return regions.containsKey( (String) a[ 0 ] );
        case "addCacheRegion":
          regions.putIfAbsent( (String) a[ 0 ], new HashMap<>() );
          return true;
        case "getFromRegionCache":
          return regions.getOrDefault( (String) a[ 0 ], Map.of() ).get( a[ 1 ] );
        case "putInRegionCache":
          regions.get( (String) a[ 0 ] ).put( a[ 1 ], a[ 2 ] );
          return null;
        default:
          throw new UnsupportedOperationException( m.getName() );
      }
    } );
  final Map<String, Long> files = new HashMap<>();
  final SourceWatch watch = new SourceWatch( hub, new SourceWatch.Server() {
    @Override
    public ICacheManager caches() {
      return cm;
    }

    @Override
    public Object metadataKey( String domain ) {
      return "key:" + domain;
    }

    @Override
    public Long lastModified( String path ) {
      return files.get( path );
    }
  } );

  @Test
  void theWatcherTurnsFlushesAndChangesIntoEventsForWhatIsListenedTo() throws Exception {
    regions.put( SourceWatch.METADATA_REGION, new HashMap<>() );
    files.put( "/public/a.xview", 1L );
    EventHub.Listener l = hub.listen( Set.of( "olap:flush", "meta:orders", "file:/public/a.xview" ), 0 );
    watch.check(); // the first look only takes the state
    watch.check();
    assertNull( l.next( 1 ) );

    regions.get( SourceWatch.OLAP_REGION ).clear(); // IOlapService.flushAll
    watch.check();
    assertEquals( "olap:flush", l.next( 1 ).topic );
    regions.get( SourceWatch.METADATA_REGION ).remove( "key:orders" ); // the domain was published again
    files.put( "/public/a.xview", 2L );
    watch.check();
    assertEquals( Set.of( "meta:orders", "file:/public/a.xview" ), Set.of( l.next( 1 ).topic, l.next( 1 ).topic ) );
    assertEquals( "{\"path\":\"/public/a.xview\"}", hub.kept().get( hub.kept().size() - 1 ).data );
    files.remove( "/public/a.xview" );
    watch.check();
    assertEquals( "file:/public/a.xview", l.next( 1 ).topic );
    watch.check();
    assertNull( l.next( 1 ) );
    l.close();

    // nobody listens: nothing is looked at, and a later listener starts from the state then
    regions.get( SourceWatch.OLAP_REGION ).clear();
    watch.check();
    EventHub.Listener m = hub.listen( Set.of( "olap:flush" ), 0 );
    watch.check();
    assertNull( m.next( 1 ) );
  }
}
