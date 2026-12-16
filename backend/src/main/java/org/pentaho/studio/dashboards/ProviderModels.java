package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The models an API key can use (CWBA-207), so an administrator's model and key are checked before they are saved. It
 * only looks models up, which costs nothing; it never asks for text. A provider's error text can repeat part of the key,
 * so it is dropped: {@link Failure} says what went wrong in our own words.
 */
class ProviderModels {
  static final URI OPENAI = URI.create( "https://api.openai.com/v1/models" );
  static final URI ANTHROPIC = URI.create( "https://api.anthropic.com/v1/models" );

  /** Models on OpenAI's list that don't answer in text: not offered, though their names can still be typed. */
  private static final Pattern NOT_TEXT = Pattern.compile(
    "embedding|whisper|tts|audio|realtime|transcribe|image|dall-e|sora|moderation|babbage|davinci|-instruct" );
  /** What a key can look like; anything else would fail as a header, with the key in the error. */
  private static final Pattern KEY = Pattern.compile( "[\\x21-\\x7e]+" );
  // redirects are not followed, so the key only goes to the provider
  private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout( Duration.ofSeconds( 10 ) )
    .followRedirects( HttpClient.Redirect.NEVER ).build();

  private final URI openai;
  private final URI anthropic;

  /** Why a key or model can't be used, or couldn't be checked. Never holds the key or the provider's text. */
  static final class Failure extends Exception {
    /** The provider's HTTP status, or 0 when it gave none. */
    final int providerStatus;

    Failure( int providerStatus, String message ) {
      super( message );
      this.providerStatus = providerStatus;
    }
  }

  ProviderModels() {
    this( OPENAI, ANTHROPIC );
  }

  ProviderModels( URI openai, URI anthropic ) {
    this.openai = openai;
    this.anthropic = anthropic;
  }

  /** The text models the key can use, newest first. */
  List<String> list( String provider, String key ) throws Failure {
    boolean isOpenAi = WidgetAssistant.OPENAI.equals( provider );
    JsonNode data = get( provider, key, isOpenAi ? openai : URI.create( anthropic + "?limit=1000" ), null ).path( "data" );
    List<JsonNode> found = new ArrayList<>();
    data.forEach( m -> {
      String id = Json.text( m, "id", "" );
      if ( !id.isBlank() && !( isOpenAi && NOT_TEXT.matcher( id ).find() ) ) {
        found.add( m );
      }
    } );
    // OpenAI's list has no useful order; Anthropic's is newest first already
    if ( isOpenAi ) {
      found.sort( Comparator.comparingLong( (JsonNode m) -> m.path( "created" ).asLong() ).reversed().thenComparing( m -> Json.text( m, "id", "" ) ) );
    }
    return found.stream().map( m -> Json.text( m, "id", "" ) ).toList();
  }

  /** Checks that the key works and can use the model; without a model, only the key. */
  void check( String provider, String key, String model ) throws Failure {
    if ( model.isBlank() ) {
      list( provider, key );
      return;
    }
    URI base = WidgetAssistant.OPENAI.equals( provider ) ? openai : anthropic;
    // "." and ".." would name another address
    if ( model.matches( "\\.+" ) ) {
      throw unknownModel( 0, model );
    }
    get( provider, key, URI.create( base + "/" + URLEncoder.encode( model, StandardCharsets.UTF_8 ).replace( "+", "%20" ) ), model );
  }

  private static Failure unknownModel( int status, String model ) {
    return new Failure( status, "The model \"" + model + "\" isn't available to this key. Pick one from the list, or check its ID." );
  }

  private JsonNode get( String provider, String key, URI uri, String model ) throws Failure {
    boolean isOpenAi = WidgetAssistant.OPENAI.equals( provider );
    String name = isOpenAi ? "OpenAI" : "Anthropic";
    if ( !KEY.matcher( key ).matches() ) {
      throw new Failure( 0, "That isn't an API key: it has spaces or other characters a key can't have." );
    }
    HttpRequest.Builder req = HttpRequest.newBuilder( uri ).timeout( Duration.ofSeconds( 20 ) ).GET();
    if ( isOpenAi ) {
      req.header( "Authorization", "Bearer " + key );
    } else {
      req.header( "x-api-key", key ).header( "anthropic-version", "2023-06-01" );
    }
    HttpResponse<String> res;
    try {
      res = HTTP.send( req.build(), HttpResponse.BodyHandlers.ofString() );
    } catch ( IOException e ) {
      throw new Failure( 0, name + " couldn't be reached to check the key. Try again in a moment." );
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new Failure( 0, name + " couldn't be reached to check the key. Try again in a moment." );
    }
    int status = res.statusCode();
    if ( status == 401 ) {
      throw new Failure( status, "The key was rejected by " + name + "." );
    }
    if ( status == 403 ) {
      throw new Failure( status, name + " doesn't let this key look up models. Give the key read access to models, or use another key." );
    }
    if ( model != null && ( status == 404 || status == 400 ) ) {
      throw unknownModel( status, model );
    }
    if ( status != 200 ) {
      throw new Failure( status, name + " couldn't check the key just now (it answered " + status + "). Try again in a moment." );
    }
    try {
      return Json.parse( res.body() );
    } catch ( RuntimeException e ) {
      throw new Failure( status, name + " couldn't check the key just now (its answer couldn't be read). Try again in a moment." );
    }
  }
}
