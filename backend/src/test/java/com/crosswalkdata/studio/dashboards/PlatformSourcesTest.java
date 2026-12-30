/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.Test;
import org.pentaho.platform.api.engine.ICacheManager;
import org.pentaho.studio.util.Json;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PlatformSourcesTest {
  /** The platform cache manager, as regions of maps. */
  final Map<String, Map<Object, Object>> regions = new HashMap<>();
  final ICacheManager cm = (ICacheManager) Proxy.newProxyInstance( getClass().getClassLoader(), new Class<?>[] { ICacheManager.class },
    ( p, m, a ) -> {
      switch ( m.getName() ) {
        case "cacheEnabled":
          return a != null && a.length == 1 ? regions.containsKey( (String) a[ 0 ] ) : true;
        case "addCacheRegion":
          regions.putIfAbsent( (String) a[ 0 ], new HashMap<>() );
          return true;
        case "getFromRegionCache":
          return regions.getOrDefault( (String) a[ 0 ], Map.of() ).get( a[ 1 ] );
        case "putInRegionCache":
          regions.get( (String) a[ 0 ] ).put( a[ 1 ], a[ 2 ] );
          return null;
        case "clearRegionCache":
          regions.getOrDefault( (String) a[ 0 ], new HashMap<>() ).clear();
          return null;
        default:
          throw new UnsupportedOperationException( m.getName() );
      }
    } );
  final PlatformSources sources = new PlatformSources( false, () -> cm );

  @Test
  void aMondrianFlushMovesTheOlapStampOn() {
    String s1 = sources.stamp( "xview", Json.parse( "{\"catalog\":\"SteelWheels\",\"mdx\":\"m\"}" ) );
    assertEquals( s1, sources.stamp( "xview", Json.parse( "{\"catalog\":\"Other\",\"mdx\":\"m\"}" ) ) );
    // IOlapService.flushAll clears its catalog region
    cm.clearRegionCache( PlatformSources.OLAP_REGION );
    String s2 = sources.stamp( "xview", Json.parse( "{\"catalog\":\"SteelWheels\",\"mdx\":\"m\"}" ) );
    assertNotEquals( s1, s2 );
    assertEquals( s2, sources.stamp( "xview", Json.parse( "{\"catalog\":\"SteelWheels\",\"mdx\":\"m\"}" ) ) );
    // another object under the marker's key (the region was rebuilt) is a flush too
    regions.get( PlatformSources.OLAP_REGION ).put( "studio-dashboards:result-cache-marker", new Object() );
    assertNotEquals( s2, sources.stamp( "xview", Json.parse( "{\"catalog\":\"SteelWheels\",\"mdx\":\"m\"}" ) ) );
  }

  @Test
  void withoutAWayToFollowASourceNothingIsCached() {
    assertNull( sources.stamp( "xview", Json.parse( "{\"mdx\":\"m\"}" ) ), "no catalog" );
    assertNull( sources.stamp( "xtable", Json.parse( "{\"model\":\"m\"}" ) ), "no domain" );
    // no metadata region (and no platform key class here): metadata queries aren't cached
    assertNull( sources.stamp( "xtable", Json.parse( "{\"domain\":\"d\"}" ) ) );
    regions.put( PlatformSources.METADATA_REGION, new HashMap<>() );
    assertNull( sources.stamp( "xtable", Json.parse( "{\"domain\":\"d\"}" ) ) );
    assertNull( sources.stamp( "xother", Json.parse( "{}" ) ) );
  }
}
