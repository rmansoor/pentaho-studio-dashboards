package org.pentaho.studio.dashboards;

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
