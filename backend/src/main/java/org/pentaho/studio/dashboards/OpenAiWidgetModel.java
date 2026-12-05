package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * The widget assistant's language model on OpenAI (CWBA-151), with the key and model an administrator saved. Chat
 * Completions with a strict JSON-schema response format holds the answer to the source's schema, which is already
 * written the way strict mode wants it (every property required, no extra properties, null through anyOf).
 */
final class OpenAiWidgetModel implements WidgetAssistant.Model {
  static final URI ENDPOINT = URI.create( "https://api.openai.com/v1/chat/completions" );
  private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 15 ) ).build();

  private final String apiKey;
  private final String model;

  OpenAiWidgetModel( String apiKey, String model ) {
    this.apiKey = apiKey;
    this.model = model;
  }

  /** The request body. */
  static String body( String model, String system, String user, Map<String, Object> schema ) {
    ObjectNode b = Json.MAPPER.createObjectNode();
    b.put( "model", model );
    ArrayNode messages = b.putArray( "messages" );
    messages.addObject().put( "role", "system" ).put( "content", system );
    messages.addObject().put( "role", "user" ).put( "content", user );
    b.put( "max_completion_tokens", 16000 );
    ObjectNode format = b.putObject( "response_format" );
    format.put( "type", "json_schema" );
    ObjectNode js = format.putObject( "json_schema" );
    js.put( "name", "widget" );
    js.put( "strict", true );
    js.set( "schema", Json.MAPPER.valueToTree( schema ) );
    return b.toString();
  }

  /** The answer text from a response body, or why there is none. */
  static String answer( int status, String body ) {
    JsonNode r;
    try {
      r = Json.parse( body );
    } catch ( RuntimeException e ) {
      throw new IllegalStateException( "OpenAI answered " + status );
    }
    if ( status / 100 != 2 ) {
      throw new IllegalStateException( "OpenAI answered " + status + ": " + Json.text( r.path( "error" ), "message", "no detail" ) );
    }
    JsonNode choice = r.path( "choices" ).path( 0 );
    JsonNode message = choice.path( "message" );
    if ( message.hasNonNull( "refusal" ) ) {
      throw new IllegalStateException( "The assistant declined this request." );
    }
    if ( "length".equals( Json.text( choice, "finish_reason", "" ) ) ) {
      throw new IllegalStateException( "The assistant's answer was cut off." );
    }
    String text = Json.text( message, "content", "" );
    if ( text.isBlank() ) {
      throw new IllegalStateException( "The assistant returned no answer." );
    }
    return text;
  }

  @Override
  public String complete( String system, String user, Map<String, Object> schema ) throws Exception {
    HttpRequest req = HttpRequest.newBuilder( ENDPOINT )
      .timeout( Duration.ofSeconds( 90 ) )
      .header( "Authorization", "Bearer " + apiKey )
      .header( "Content-Type", "application/json" )
      .POST( HttpRequest.BodyPublishers.ofString( body( model, system, user, schema ) ) )
      .build();
    HttpResponse<String> res = HTTP.send( req, HttpResponse.BodyHandlers.ofString() );
    return answer( res.statusCode(), res.body() );
  }
}
