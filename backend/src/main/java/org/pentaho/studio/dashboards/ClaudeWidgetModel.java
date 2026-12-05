package org.pentaho.studio.dashboards;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.MessageCreateParams;

import java.time.Duration;
import java.util.Map;

/**
 * The widget assistant's language model (CWBA-151): Anthropic's Claude API with the key an administrator saved. The
 * answer is held to the source's JSON schema by structured output; server-side fallbacks route a request a safety
 * classifier declines to another model.
 */
final class ClaudeWidgetModel implements WidgetAssistant.Model {
  private final AnthropicClient client;
  private final String model;

  ClaudeWidgetModel( String apiKey, String model ) {
    this.client = AnthropicOkHttpClient.builder().apiKey( apiKey ).timeout( Duration.ofSeconds( 90 ) ).build();
    this.model = model;
  }

  @Override
  public String complete( String system, String user, Map<String, Object> schema ) {
    BetaJsonOutputFormat.Schema.Builder s = BetaJsonOutputFormat.Schema.builder();
    schema.forEach( ( k, v ) -> s.putAdditionalProperty( k, JsonValue.from( v ) ) );
    MessageCreateParams params = MessageCreateParams.builder()
      .model( model )
      .maxTokens( 16000L )
      .system( system )
      .addUserMessage( user )
      // Mapping a request onto known names: low effort keeps the wait short.
      .outputConfig( BetaOutputConfig.builder()
        .effort( BetaOutputConfig.Effort.LOW )
        .format( BetaJsonOutputFormat.builder().schema( s.build() ).build() )
        .build() )
      .addBeta( "server-side-fallback-2026-07-01" )
      .fallbacksDefault()
      .build();
    BetaMessage response = client.beta().messages().create( params );
    if ( response.stopReason().map( r -> r.equals( BetaStopReason.REFUSAL ) ).orElse( false ) ) {
      throw new IllegalStateException( "The assistant declined this request." );
    }
    if ( response.stopReason().map( r -> r.equals( BetaStopReason.MAX_TOKENS ) ).orElse( false ) ) {
      throw new IllegalStateException( "The assistant's answer was cut off." );
    }
    return response.content().stream().flatMap( b -> b.text().stream() ).map( t -> t.text() ).findFirst()
      .orElseThrow( () -> new IllegalStateException( "The assistant returned no answer." ) );
  }
}
