package org.pentaho.studio.dashboards;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-207: the model and key are checked before they are saved. A local stand-in plays both providers; keys are made up. */
class ProviderModelsTest {
  private static final String KEY = "sk-made-up-key";
  private static final String OPENAI_LIST = "{\"data\":["
    + "{\"id\":\"gpt-old\",\"created\":100},{\"id\":\"gpt-5.4-mini\",\"created\":300},{\"id\":\"gpt-5.4\",\"created\":300},"
    + "{\"id\":\"text-embedding-3-small\",\"created\":400},{\"id\":\"whisper-1\",\"created\":400},{\"id\":\"gpt-image-1\",\"created\":400},{\"id\":\"tts-1\",\"created\":400}]}";
  private static final String ANTHROPIC_LIST = "{\"data\":[{\"id\":\"claude-opus-5-5\"},{\"id\":\"claude-older\"}],\"has_more\":false}";

  private HttpServer server;
  /** "METHOD address" of every call, and the key each one carried. */
  private final List<String> calls = new ArrayList<>();
  private final List<String> keys = new ArrayList<>();
  /** When set, every call is answered with this status; the body quotes the key, as a provider's can. */
  private Integer failWith;
  private String location;
  private WidgetAssistantTest.MemoryStore store;
  private WidgetAssistantResource resource;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create( new InetSocketAddress( InetAddress.getLoopbackAddress(), 0 ), 0 );
    server.createContext( "/", x -> {
      String path = x.getRequestURI().getRawPath();
      boolean openai = path.startsWith( "/openai/" );
      String key = openai ? x.getRequestHeaders().getFirst( "Authorization" ) : x.getRequestHeaders().getFirst( "x-api-key" );
      calls.add( x.getRequestMethod() + " " + x.getRequestURI() );
      keys.add( key );
      int status = 200;
      String body = openai ? OPENAI_LIST : ANTHROPIC_LIST;
      if ( failWith != null ) {
        status = failWith;
        body = "{\"error\":{\"message\":\"Incorrect API key provided: " + KEY + "\"}}";
        if ( location != null ) {
          x.getResponseHeaders().set( "Location", location );
        }
      } else if ( !( openai ? "Bearer " + KEY : KEY ).equals( key ) || !openai && !"2023-06-01".equals( x.getRequestHeaders().getFirst( "anthropic-version" ) ) ) {
        status = 401;
      } else if ( !path.endsWith( "/models" ) ) {
        String id = path.substring( path.lastIndexOf( '/' ) + 1 );
        status = body.contains( "\"id\":\"" + id + "\"" ) ? 200 : 404;
        body = "{\"id\":\"" + id + "\"}";
      }
      byte[] out = body.getBytes( StandardCharsets.UTF_8 );
      x.sendResponseHeaders( status, out.length );
      x.getResponseBody().write( out );
      x.close();
    } );
    server.start();
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    store = new WidgetAssistantTest.MemoryStore();
    resource = new WidgetAssistantResource( store, () -> true, s -> {
      throw new AssertionError( "a check must not ask for text" );
    }, () -> "admin", new ProviderModels( URI.create( base + "/openai/v1/models" ), URI.create( base + "/anthropic/v1/models" ) ) );
  }

  @AfterEach
  void stop() {
    server.stop( 0 );
  }

  private static String settings( String provider, String model, String key, String more ) {
    return "{\"enabled\":true,\"provider\":\"" + provider + "\",\"model\":\"" + model + "\",\"apiKey\":\"" + key + "\"" + more + "}";
  }

  private static String error( LoadTimeQueryResource.Reply r ) {
    return String.valueOf( ( (Map<?, ?>) r.body ).get( "error" ) );
  }

  @Test
  void aModelTheKeyCannotUseIsRefusedAndNothingIsSaved() {
    LoadTimeQueryResource.Reply r = resource.save( settings( "openai", "GPT-5.4 mini", KEY, "" ), true );
    assertEquals( 422, r.status );
    assertTrue( error( r ).contains( "\"GPT-5.4 mini\" isn't available to this key" ), error( r ) );
    assertTrue( error( r ).contains( "Nothing was saved" ) );
    assertNull( store.json );
    assertEquals( List.of( "GET /openai/v1/models/GPT-5.4%20mini" ), calls );
    // the ID from the list is accepted
    assertEquals( 200, resource.save( settings( "openai", "gpt-5.4-mini", KEY, "" ), true ).status );
    assertTrue( store.json.contains( "gpt-5.4-mini" ) );
  }

  @Test
  void anthropicIsCheckedTheSameWay() {
    assertEquals( 422, resource.save( settings( "anthropic", "Claude Opus", KEY, "" ), true ).status );
    assertNull( store.json );
    assertEquals( 200, resource.save( settings( "anthropic", "", KEY, "" ), true ).status );
    // no model named: the default one is checked
    assertEquals( "GET /anthropic/v1/models/claude-opus-5-5", calls.get( 1 ) );
  }

  @Test
  void aRejectedKeyIsNotSavedAndNeverRepeated() {
    for ( String provider : List.of( "openai", "anthropic" ) ) {
      for ( int status : new int[] { 401, 403, 429, 500 } ) {
        failWith = status;
        LoadTimeQueryResource.Reply r = resource.save( settings( provider, "gpt-5.4-mini", KEY, "" ), true );
        assertEquals( 422, r.status );
        assertFalse( error( r ).contains( KEY ), error( r ) );
        assertEquals( status == 401, error( r ).contains( "rejected" ), error( r ) );
        assertFalse( error( resource.models( "{\"provider\":\"" + provider + "\",\"apiKey\":\"" + KEY + "\"}", true ) ).contains( KEY ) );
      }
    }
    assertNull( store.json );
  }

  @Test
  void whatCannotBeAKeyIsRefusedWithoutACallOrRepeatingIt() {
    LoadTimeQueryResource.Reply r = resource.save( settings( "openai", "gpt-5.4-mini", "sk-first\\nsk-second", "" ), true );
    assertEquals( 422, r.status );
    assertFalse( error( r ).contains( "sk-" ), error( r ) );
    // nor is a request that can't be read
    r = resource.save( "{\"apiKey\":\"" + KEY + "\" oops", true );
    assertEquals( 400, r.status );
    assertFalse( error( r ).contains( KEY ), error( r ) );
    r = resource.models( "{\"provider\":\"openai\",\"apiKey\":\"" + KEY + "\" oops", true );
    assertEquals( 400, r.status );
    assertFalse( error( r ).contains( KEY ), error( r ) );
    assertEquals( List.of(), calls );
  }

  @Test
  void theModelNameCannotLeadToAnotherAddress() {
    resource.save( settings( "openai", "../files?x=1#y", KEY, "" ), true );
    assertEquals( List.of( "GET /openai/v1/models/..%2Ffiles%3Fx%3D1%23y" ), calls );
    assertEquals( 422, resource.save( settings( "openai", "..", KEY, "" ), true ).status );
    assertEquals( 1, calls.size() );
  }

  @Test
  void theKeyDoesNotFollowARedirect() {
    failWith = 302;
    location = "/elsewhere";
    assertEquals( 422, resource.save( settings( "openai", "gpt-5.4-mini", KEY, "" ), true ).status );
    assertEquals( 1, calls.size() );
  }

  @Test
  void aProviderThatIsDownDoesNotKeepAnythingOn() {
    String on = ",\"insightsSendData\":true,\"askSendsData\":true";
    assertEquals( 200, resource.save( settings( "openai", "gpt-5.4-mini", KEY, on ), true ).status );
    server.stop( 0 );
    LoadTimeQueryResource.Reply r = resource.save( settings( "openai", "gpt-5.4", "", on ), true );
    assertEquals( 422, r.status );
    assertTrue( error( r ).contains( "couldn't be reached" ), error( r ) );
    // switching off what sends data, the assistant, and removing the key all still work
    assertEquals( 200, resource.save( settings( "openai", "gpt-5.4-mini", "", ",\"insightsSendData\":false" ), true ).status );
    assertEquals( 200, resource.save( settings( "openai", "gpt-5.4-mini", "", ",\"askSendsData\":false" ), true ).status );
    assertEquals( 200, resource.save( "{\"enabled\":false}", true ).status );
    assertEquals( 422, resource.save( "{\"enabled\":true}", true ).status );
    assertEquals( 200, resource.save( "{\"clearKey\":true}", true ).status );
    assertFalse( store.json.contains( KEY ) );
  }

  @Test
  void savingAgainChecksAgain() {
    store.json = "{\"enabled\":true,\"provider\":\"openai\",\"model\":\"GPT-5.4 mini\",\"openaiKey\":\"" + KEY + "\"}";
    assertEquals( 422, resource.save( settings( "openai", "GPT-5.4 mini", "", "" ), true ).status );
  }

  @Test
  void theListHoldsTextModelsNewestFirstForTheEnteredOrSavedKey() {
    LoadTimeQueryResource.Reply r = resource.models( "{\"provider\":\"openai\",\"apiKey\":\"" + KEY + "\"}", true );
    assertEquals( Map.of( "models", List.of( "gpt-5.4", "gpt-5.4-mini", "gpt-old" ) ), r.body );
    store.json = "{\"enabled\":true,\"anthropicKey\":\"" + KEY + "\"}";
    assertEquals( Map.of( "models", List.of( "claude-opus-5-5", "claude-older" ) ), resource.models( "{\"provider\":\"anthropic\"}", true ).body );
    assertEquals( "GET /anthropic/v1/models?limit=1000", calls.get( 1 ) );
    // one service's saved key never goes to the other
    assertEquals( 422, resource.models( "{\"provider\":\"openai\"}", true ).status );
    assertEquals( 2, calls.size() );
  }

  @Test
  void onlyAdministratorsMayList() {
    store.json = "{\"enabled\":true,\"anthropicKey\":\"" + KEY + "\"}";
    assertEquals( 403, resource.models( "{\"provider\":\"anthropic\"}", false ).status );
    assertEquals( 400, resource.models( "{\"provider\":\"elsewhere\",\"apiKey\":\"" + KEY + "\"}", true ).status );
    assertEquals( List.of(), calls );
  }
}
