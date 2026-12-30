/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryBatchTest {
  static final ExecutorService POOL = Executors.newFixedThreadPool( 4 );

  @AfterAll
  static void stop() {
    POOL.shutdownNow();
  }

  private static List<String> lines( QueryBatch b, QueryBatch.Runner r ) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    b.run( POOL, r, t -> t, out );
    List<String> ls = new ArrayList<>( List.of( out.toString( StandardCharsets.UTF_8 ).split( "\n" ) ) );
    return ls;
  }

  private static QueryBatch batch( String json ) {
    return QueryBatch.parse( Json.parse( json ) );
  }

  @Test
  void sendsEachQueryToThePluginThatOwnsItsKindAndStreamsOneLineEach() throws Exception {
    List<String> seen = Collections.synchronizedList( new ArrayList<>() );
    List<String> ls = lines( batch( "{\"queries\":["
      + "{\"id\":\"w1\",\"kind\":\"olap\",\"request\":{\"catalog\":\"SteelWheels\",\"mdx\":\"SELECT\"}},"
      + "{\"id\":\"w2\",\"kind\":\"meta\",\"request\":{\"domain\":\"d\"}}]}" ), ( ext, req ) -> {
        seen.add( ext + " " + req );
        return "{\"ok\":\"" + ext + "\"}";
      } );
    Collections.sort( ls );
    assertEquals( List.of( "{\"id\":\"w1\",\"status\":200,\"result\":{\"ok\":\"xview\"}}", "{\"id\":\"w2\",\"status\":200,\"result\":{\"ok\":\"xtable\"}}" ), ls );
    Collections.sort( seen );
    assertEquals( List.of( "xtable {\"domain\":\"d\"}", "xview {\"catalog\":\"SteelWheels\",\"mdx\":\"SELECT\"}" ), seen );
  }

  @Test
  void aFailedQueryGetsItsOwnErrorLineAndTheOthersStillAnswer() throws Exception {
    List<String> ls = lines( batch( "{\"queries\":[{\"id\":\"bad\",\"kind\":\"olap\",\"request\":{}},{\"id\":\"denied\",\"kind\":\"meta\",\"request\":{}},"
      + "{\"id\":\"good\",\"kind\":\"olap\",\"request\":{\"x\":1}}]}" ), ( ext, req ) -> {
        if ( req.equals( "{}" ) ) {
          throw new PluginQueries.Failure( ext.equals( "xview" ) ? 400 : 403, "no \"mdx\"" );
        }
        return "{}";
      } );
    Collections.sort( ls );
    assertEquals( List.of( "{\"id\":\"bad\",\"status\":400,\"error\":\"no \\\"mdx\\\"\"}", "{\"id\":\"denied\",\"status\":403,\"error\":\"no \\\"mdx\\\"\"}",
      "{\"id\":\"good\",\"status\":200,\"result\":{}}" ), ls );
  }

  @Test
  void writesEachAnswerAsSoonAsItIsReadyNotInRequestOrder() throws Exception {
    CountDownLatch slowMayFinish = new CountDownLatch( 1 );
    List<String> ls = lines( batch( "{\"queries\":[{\"id\":\"slow\",\"kind\":\"olap\",\"request\":{\"s\":1}},{\"id\":\"fast\",\"kind\":\"olap\",\"request\":{\"f\":1}}]}" ),
      ( ext, req ) -> {
        if ( req.contains( "\"s\"" ) ) {
          try {
            slowMayFinish.await( 5, TimeUnit.SECONDS );
            Thread.sleep( 300 ); // well after the fast answer has been written
          } catch ( InterruptedException e ) {
            Thread.currentThread().interrupt();
          }
          return "{\"n\":2}";
        }
        slowMayFinish.countDown(); // the fast one finishes first, then lets the slow one go
        return "{\"n\":1}";
      } );
    assertEquals( List.of( "{\"id\":\"fast\",\"status\":200,\"result\":{\"n\":1}}", "{\"id\":\"slow\",\"status\":200,\"result\":{\"n\":2}}" ), ls );
  }

  @Test
  void runsQueriesInParallelInsideTheCallersContext() throws Exception {
    AtomicInteger wrapped = new AtomicInteger();
    CountDownLatch bothRunning = new CountDownLatch( 2 );
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    batch( "{\"queries\":[{\"id\":\"a\",\"kind\":\"olap\",\"request\":{}},{\"id\":\"b\",\"kind\":\"olap\",\"request\":{}}]}" ).run( POOL, ( ext, req ) -> {
      bothRunning.countDown();
      try {
        return bothRunning.await( 5, TimeUnit.SECONDS ) ? "1" : "0"; // only true if the two ran at the same time
      } catch ( InterruptedException e ) {
        Thread.currentThread().interrupt();
        return "0";
      }
    }, task -> () -> {
      wrapped.incrementAndGet();
      task.run();
    }, out );
    assertEquals( 2, wrapped.get() );
    String text = out.toString( StandardCharsets.UTF_8 );
    assertEquals( 2, text.split( "\"result\":1\\}", -1 ).length - 1, text );
  }

  private static QueryBatch olapBatch( int n ) {
    StringBuilder b = new StringBuilder( "{\"queries\":[" );
    for ( int i = 0; i < n; i++ ) {
      b.append( i == 0 ? "" : "," ).append( "{\"id\":\"q" ).append( i ).append( "\",\"kind\":\"olap\",\"request\":{}}" );
    }
    return batch( b + "]}" );
  }

  @Test
  void oneBatchRunsOnlyItsShareOfQueriesAtOnce() throws Exception {
    ExecutorService big = Executors.newFixedThreadPool( 16 );
    try {
      AtomicInteger now = new AtomicInteger();
      AtomicInteger most = new AtomicInteger();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      olapBatch( 12 ).run( big, ( ext, req ) -> {
        most.accumulateAndGet( now.incrementAndGet(), Math::max );
        try {
          Thread.sleep( 30 );
        } catch ( InterruptedException e ) {
          Thread.currentThread().interrupt();
        }
        now.decrementAndGet();
        return "1";
      }, t -> t, out, new QueryBatch.Limits( 3, 10_000 ) );
      assertEquals( 12, out.toString( StandardCharsets.UTF_8 ).split( "\n" ).length );
      assertEquals( 3, most.get(), "a 16-thread pool, but the batch used only 3 at a time" );
    } finally {
      big.shutdownNow();
    }
  }

  @Test
  void aQueryPastTheTimeoutIsAnswered504AndInterruptedWhileTheOthersAnswer() throws Exception {
    AtomicInteger interrupted = new AtomicInteger();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    batch( "{\"queries\":[{\"id\":\"stuck\",\"kind\":\"olap\",\"request\":{\"slow\":true}},{\"id\":\"ok\",\"kind\":\"olap\",\"request\":{}}]}" ).run( POOL, ( ext, req ) -> {
      if ( req.contains( "slow" ) ) {
        try {
          Thread.sleep( 10_000 );
        } catch ( InterruptedException e ) {
          interrupted.incrementAndGet();
          Thread.currentThread().interrupt();
        }
      }
      return "1";
    }, t -> t, out, new QueryBatch.Limits( 4, 200 ) );
    List<String> ls = List.of( out.toString( StandardCharsets.UTF_8 ).split( "\n" ) );
    assertEquals( "{\"id\":\"ok\",\"status\":200,\"result\":1}", ls.get( 0 ) );
    assertTrue( ls.get( 1 ).startsWith( "{\"id\":\"stuck\",\"status\":504," ), ls.get( 1 ) );
    assertEquals( 2, ls.size() );
    for ( int i = 0; i < 50 && interrupted.get() == 0; i++ ) {
      Thread.sleep( 10 );
    }
    assertEquals( 1, interrupted.get(), "the stuck query's thread was interrupted" );
  }

  @Test
  void aTaskThatFailsOutsideTheQueryStillGetsALineWithItsId() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    olapBatch( 2 ).run( POOL, ( ext, req ) -> "1", task -> () -> {
      throw new IllegalStateException( "context could not be set" );
    }, out );
    String text = out.toString( StandardCharsets.UTF_8 );
    assertTrue( text.contains( "{\"id\":\"q0\",\"status\":500," ) && text.contains( "{\"id\":\"q1\",\"status\":500," ), text );
  }

  @Test
  void rejectsMalformedBatches() {
    assertTrue( assertThrows( Json.BadRequest.class, () -> batch( "{}" ) ).getMessage().contains( "at least one" ) );
    assertTrue( assertThrows( Json.BadRequest.class, () -> batch( "{\"queries\":[{\"id\":\"a\",\"kind\":\"sql\",\"request\":{}}]}" ) ).getMessage().contains( "kind" ) );
    assertTrue( assertThrows( Json.BadRequest.class, () -> batch( "{\"queries\":[{\"id\":\"a\",\"kind\":\"olap\",\"request\":{}},{\"id\":\"a\",\"kind\":\"olap\",\"request\":{}}]}" ) )
      .getMessage().contains( "Duplicate" ) );
    assertTrue( assertThrows( Json.BadRequest.class, () -> batch( "{\"queries\":[{\"id\":\"a\",\"kind\":\"olap\",\"request\":\"SELECT\"}]}" ) ).getMessage().contains( "object" ) );
    StringBuilder many = new StringBuilder( "{\"queries\":[" );
    for ( int i = 0; i <= QueryBatch.MAX_QUERIES; i++ ) {
      many.append( i == 0 ? "" : "," ).append( "{\"id\":\"q" ).append( i ).append( "\",\"kind\":\"olap\",\"request\":{}}" );
    }
    assertTrue( assertThrows( Json.BadRequest.class, () -> batch( many + "]}" ) ).getMessage().contains( "At most" ) );
  }
}
