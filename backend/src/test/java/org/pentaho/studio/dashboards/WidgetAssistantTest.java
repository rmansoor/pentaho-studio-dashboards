package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-151: the natural-language widget builder, with a stand-in for the language model. */
class WidgetAssistantTest {

  static final JsonNode CUBE = Json.parse( "{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"levels\":[{\"u\":\"[Markets].[Territory]\",\"caption\":\"Territory\",\"hierarchy\":\"[Markets]\"},"
    + "{\"u\":\"[Time].[Quarters]\",\"caption\":\"Quarters\",\"hierarchy\":\"[Time]\",\"dateFormat\":\"[yyyy].['QTR'q]\"}],"
    + "\"measures\":[{\"u\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}]}" );
  static final JsonNode MODEL = Json.parse( "{\"kind\":\"meta\",\"domain\":\"steel-wheels\",\"model\":\"BV_ORDERS\","
    + "\"columns\":[{\"id\":\"BC_CUSTOMER_W_TER_COUNTRY\",\"category\":\"BC_CUSTOMER_W_TER_\",\"caption\":\"Country\",\"dataType\":\"STRING\"},"
    + "{\"id\":\"BC_ORDERFACT_TOTAL\",\"category\":\"BC_ORDERFACT\",\"caption\":\"Total\",\"dataType\":\"NUMERIC\"}]}" );

  /** A model that answers fixed JSON and records what it was asked. */
  static final class Stub implements WidgetAssistant.Model {
    final List<String> users = new ArrayList<>();
    final List<String> systems = new ArrayList<>();
    final List<Map<String, Object>> schemas = new ArrayList<>();
    String answer;

    Stub( String answer ) {
      this.answer = answer;
    }

    @Override
    public String complete( String system, String user, Map<String, Object> schema ) {
      systems.add( system );
      users.add( user );
      schemas.add( schema );
      return answer;
    }
  }

  static final String GOOD = "{\"title\":\"Sales by territory\",\"problem\":null,\"chart\":\"stackedColumn\",\"rows\":[\"[Time].[Quarters]\"],"
    + "\"columns\":[\"[Markets].[Territory]\"],\"measures\":[\"[Measures].[Sales]\"],\"filters\":[],"
    + "\"latest\":{\"level\":\"[Time].[Quarters]\",\"count\":4},\"top\":null}";

  @SuppressWarnings( "unchecked" )
  @Test
  void theSchemaOnlyAllowsTheSourcesOwnNames() {
    Map<String, Object> s = WidgetAssistant.schema( CUBE );
    Map<String, Object> props = (Map<String, Object>) s.get( "properties" );
    Map<String, Object> rows = (Map<String, Object>) props.get( "rows" );
    assertEquals( List.of( "[Markets].[Territory]", "[Time].[Quarters]" ), ( (Map<String, Object>) rows.get( "items" ) ).get( "enum" ) );
    assertEquals( List.of( "[Measures].[Sales]" ), ( (Map<String, Object>) ( (Map<String, Object>) props.get( "measures" ) ).get( "items" ) ).get( "enum" ) );
    // structured output wants every property required and nothing else allowed
    assertEquals( false, s.get( "additionalProperties" ) );
    assertEquals( props.keySet(), new java.util.LinkedHashSet<>( (List<String>) s.get( "required" ) ) );
    // report models: "category|id"
    Map<String, Object> m = (Map<String, Object>) WidgetAssistant.schema( MODEL ).get( "properties" );
    String json = Json.MAPPER.valueToTree( m.get( "columns" ) ).toString();
    assertTrue( json.contains( "BC_ORDERFACT|BC_ORDERFACT_TOTAL" ), json );
  }

  @Test
  void sendsMetadataNotDataAndReturnsTheCheckedAnswer() throws Exception {
    Stub model = new Stub( GOOD );
    JsonNode a = WidgetAssistant.build( model, "Sales by territory for the last 4 quarters as a stacked column", CUBE, null, null );
    assertEquals( 4, a.path( "latest" ).path( "count" ).asInt() );
    String user = model.users.get( 0 );
    assertTrue( user.contains( "Request: Sales by territory for the last 4 quarters" ) );
    assertTrue( user.contains( "[Time].[Quarters] | Quarters | [Time] | [yyyy].['QTR'q]" ), user );
    assertFalse( user.contains( "previous answer" ) );
    assertTrue( model.systems.get( 0 ).contains( "OLAP cube" ) );
  }

  @Test
  void aRetryCarriesThePreviousAnswerAndItsError() throws Exception {
    Stub model = new Stub( GOOD );
    WidgetAssistant.build( model, "sales by territory", CUBE, Json.parse( "{\"title\":\"x\"}" ), "No member named \"Europe\" on Territory" );
    assertTrue( model.users.get( 0 ).contains( "Your previous answer:\n{\"title\":\"x\"}\nIt failed: No member named \"Europe\" on Territory" ), model.users.get( 0 ) );
  }

  @Test
  void answersNamingWhatTheSourceLacksAreRefused() {
    Stub model = new Stub( GOOD.replace( "[Markets].[Territory]", "[Markets].[Planet]" ) );
    WidgetAssistant.Unusable e = assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( model, "x", CUBE, null, null ) );
    assertTrue( e.getMessage().contains( "[Markets].[Planet]" ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( new Stub( GOOD.replace( "[\"[Measures].[Sales]\"]", "[]" ) ), "x", CUBE, null, null ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( new Stub( "not json" ), "x", CUBE, null, null ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( model, "  ", CUBE, null, null ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( model, "x".repeat( 1001 ), CUBE, null, null ) );
  }

  @Test
  void reportAnswersAreCheckedToo() throws Exception {
    String ok = "{\"title\":\"Totals by country\",\"problem\":null,\"columns\":[{\"column\":\"BC_CUSTOMER_W_TER_|BC_CUSTOMER_W_TER_COUNTRY\",\"aggregation\":\"NONE\"},"
      + "{\"column\":\"BC_ORDERFACT|BC_ORDERFACT_TOTAL\",\"aggregation\":\"SUM\"}],\"groups\":[],\"filters\":[],"
      + "\"sort\":{\"column\":\"BC_ORDERFACT|BC_ORDERFACT_TOTAL\",\"descending\":true},\"limit\":10}";
    Stub model = new Stub( ok );
    assertEquals( 10, WidgetAssistant.build( model, "top 10 countries by total", MODEL, null, null ).path( "limit" ).asInt() );
    assertTrue( model.systems.get( 0 ).contains( "reporting model" ) );
    assertThrows( WidgetAssistant.Unusable.class, () -> WidgetAssistant.build( new Stub( ok.replace( "BC_ORDERFACT|BC_ORDERFACT_TOTAL\",\"descending", "X|Y\",\"descending" ) ), "x", MODEL, null, null ) );
  }

  // ------------------------------------------------------------------ settings and endpoint

  static final class MemoryStore implements LoadTimeQueries.Store {
    String json;
    boolean trusted = true;

    @Override
    public boolean trusted() {
      return trusted;
    }

    @Override
    public String read() {
      return json;
    }

    @Override
    public void write( String json ) {
      this.json = json;
    }
  }

  @SuppressWarnings( "unchecked" )
  @Test
  void onlyAdministratorsChangeTheSettingsAndTheKeyNeverLeaves() {
    MemoryStore store = new MemoryStore();
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> new Stub( GOOD ), () -> "suzy" );
    assertEquals( 403, r.save( "{\"enabled\":true,\"apiKey\":\"sk-test\"}", false ).status );
    LoadTimeQueryResource.Reply saved = r.save( "{\"enabled\":true,\"apiKey\":\"sk-test\",\"model\":\"claude-opus-5-5\"}", true );
    assertEquals( 200, saved.status );
    assertEquals( Map.of( "enabled", true, "on", true, "provider", "anthropic", "model", "claude-opus-5-5", "hasKey", true,
      "keys", Map.of( "anthropic", true, "openai", false ) ), saved.body );
    assertTrue( store.json.contains( "sk-test" ) );
    // users see only whether it's on; nobody sees the key
    assertEquals( Map.of( "enabled", true ), r.status( false ).body );
    assertFalse( String.valueOf( r.status( true ).body ).contains( "sk-test" ) );
    // a blank key keeps the saved one; clearKey removes it, which turns the assistant off for users
    r.save( "{\"enabled\":true,\"apiKey\":\"\"}", true );
    assertTrue( store.json.contains( "sk-test" ) );
    r.save( "{\"clearKey\":true}", true );
    assertEquals( Map.of( "enabled", false ), r.status( false ).body );
  }

  @Test
  void theEndpointRefusesWhenOffOrUntrustedAndReportsProblemsPlainly() {
    MemoryStore store = new MemoryStore();
    Stub model = new Stub( GOOD );
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> model, () -> "suzy" );
    String body = "{\"request\":\"sales by territory\",\"catalog\":" + CUBE + "}";
    assertEquals( 403, r.widget( body, false ).status );
    store.json = new WidgetAssistant.Settings( true, null, "sk-test" ).toJson();
    LoadTimeQueryResource.Reply ok = r.widget( body, false );
    assertEquals( 200, ok.status );
    // settings someone other than an administrator could have written count as off
    store.trusted = false;
    assertEquals( 403, r.widget( body, false ).status );
    store.trusted = true;
    model.answer = GOOD.replace( "[Markets].[Territory]", "[Markets].[Planet]" );
    LoadTimeQueryResource.Reply bad = r.widget( body, false );
    assertEquals( 422, bad.status );
    // a failing model: users get a plain message, administrators the reason
    WidgetAssistantResource broken = new WidgetAssistantResource( store, () -> false, s -> ( a, b, c ) -> {
      throw new IllegalStateException( "401 invalid x-api-key" );
    }, () -> "suzy" );
    assertFalse( String.valueOf( broken.widget( body, false ).body ).contains( "401" ) );
    assertTrue( String.valueOf( broken.widget( body, true ).body ).contains( "401" ) );
    assertEquals( 400, r.widget( "not json", false ).status );
  }

  @Test
  void anOpenAiKeyCanBeUsedInstead() throws Exception {
    MemoryStore store = new MemoryStore();
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> true, s -> new Stub( GOOD ), () -> "admin" );
    r.save( "{\"enabled\":true,\"apiKey\":\"sk-ant-test\"}", true );
    // switching service needs a model name for OpenAI: there is no default to fall back on
    assertEquals( 400, r.save( "{\"enabled\":true,\"provider\":\"openai\",\"apiKey\":\"sk-oai-test\"}", true ).status );
    LoadTimeQueryResource.Reply saved = r.save( "{\"enabled\":true,\"provider\":\"openai\",\"model\":\"some-openai-model\",\"apiKey\":\"sk-oai-test\"}", true );
    assertEquals( 200, saved.status );
    assertEquals( Map.of( "enabled", true, "on", true, "provider", "openai", "model", "some-openai-model", "hasKey", true,
      "keys", Map.of( "anthropic", true, "openai", true ) ), saved.body );
    WidgetAssistant.Settings s = WidgetAssistant.Settings.parse( store.json );
    assertEquals( "sk-oai-test", s.key() );
    assertEquals( "sk-ant-test", s.anthropicKey );
    assertTrue( WidgetAssistantResource.model( s ) instanceof OpenAiWidgetModel );
    // removing the OpenAI key keeps the Anthropic one; switching back takes Anthropic's default model
    r.save( "{\"provider\":\"openai\",\"clearKey\":true}", true );
    assertEquals( Map.of( "enabled", false ), r.status( false ).body );
    r.save( "{\"provider\":\"anthropic\"}", true );
    s = WidgetAssistant.Settings.parse( store.json );
    assertEquals( WidgetAssistant.DEFAULT_MODEL, s.model );
    assertTrue( WidgetAssistantResource.model( s ) instanceof ClaudeWidgetModel );
    assertEquals( 400, r.save( "{\"provider\":\"elsewhere\"}", true ).status );
    // settings stored before there was a choice: the key is Anthropic's
    assertEquals( "sk-x", WidgetAssistant.Settings.parse( "{\"enabled\":true,\"apiKey\":\"sk-x\"}" ).key() );
  }

  @SuppressWarnings( "unchecked" )
  @Test
  void openAiRequestsUseAStrictSchemaAndItsAnswersAreRead() {
    JsonNode b = Json.parse( OpenAiWidgetModel.body( "m", "sys", "usr", WidgetAssistant.schema( CUBE ) ) );
    assertEquals( "json_schema", b.path( "response_format" ).path( "type" ).asText() );
    assertTrue( b.path( "response_format" ).path( "json_schema" ).path( "strict" ).asBoolean() );
    assertEquals( "[Measures].[Sales]", b.path( "response_format" ).path( "json_schema" ).path( "schema" ).path( "properties" ).path( "measures" ).path( "items" ).path( "enum" ).path( 0 ).asText() );
    assertEquals( "system", b.path( "messages" ).path( 0 ).path( "role" ).asText() );
    String ok = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"title\\\":\\\"x\\\"}\",\"refusal\":null}}]}";
    assertEquals( "{\"title\":\"x\"}", OpenAiWidgetModel.answer( 200, ok ) );
    String refused = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":null,\"refusal\":\"no\"}}]}";
    assertTrue( assertThrows( IllegalStateException.class, () -> OpenAiWidgetModel.answer( 200, refused ) ).getMessage().contains( "declined" ) );
    String cut = "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"{\"}}]}";
    assertTrue( assertThrows( IllegalStateException.class, () -> OpenAiWidgetModel.answer( 200, cut ) ).getMessage().contains( "cut off" ) );
    String bad = "{\"error\":{\"message\":\"Incorrect API key provided\"}}";
    assertTrue( assertThrows( IllegalStateException.class, () -> OpenAiWidgetModel.answer( 401, bad ) ).getMessage().contains( "401: Incorrect API key" ) );
  }

  @Test
  void settingsDefaults() {
    WidgetAssistant.Settings s = WidgetAssistant.Settings.parse( null );
    assertFalse( s.enabled );
    assertEquals( WidgetAssistant.DEFAULT_MODEL, s.model );
    assertNull( s.view( false ).get( "model" ) );
  }
}
