/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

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

  /** The shared AI provider, set up (Claude with a model and a key); tests never call it. */
  static final org.pentaho.studio.common.ai.AiSettings READY_AI =
    new org.pentaho.studio.common.ai.AiSettings( "claude", "claude-opus-5-5", null, null, null, "sk-test", "admin", 1L );
  static final WidgetAssistantResource.Shared READY = () -> READY_AI;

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

  @Test
  void onlyAdministratorsTurnItOnAndTheProviderIsTheSharedOne() {
    MemoryStore store = new MemoryStore();
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> new Stub( GOOD ), () -> "suzy", READY );
    assertEquals( 403, r.save( "{\"enabled\":true}", false ).status );
    LoadTimeQueryResource.Reply saved = r.save( "{\"enabled\":true}", true );
    assertEquals( 200, saved.status );
    assertEquals( Map.of( "enabled", true, "insights", false, "ask", false, "askSendsData", false, "insightsSendData", false, "on", true,
      "ai", READY_AI.summary() ), saved.body );
    // users see only whether it's on; nobody sees the shared key
    assertEquals( Map.of( "enabled", true, "insights", false, "ask", false ), r.status( false ).body );
    assertFalse( String.valueOf( r.status( true ).body ).contains( "sk-test" ) );
    // the provider, model and key are set in the Console: a change naming them is refused and saves nothing
    String before = store.json;
    for ( String f : List.of( "provider", "model", "apiKey", "clearKey", "anthropicKey", "openaiKey" ) ) {
      LoadTimeQueryResource.Reply refused = r.save( "{\"enabled\":false,\"" + f + "\":\"x\"}", true );
      assertEquals( 422, refused.status, f );
      assertTrue( String.valueOf( refused.body ).contains( "AI providers" ), f );
    }
    assertEquals( before, store.json );
    // the switches change on their own
    @SuppressWarnings( "unchecked" )
    Map<String, Object> on = (Map<String, Object>) r.save( "{\"insightsSendData\":true}", true ).body;
    assertEquals( true, on.get( "insights" ) );
    assertEquals( false, on.get( "ask" ) );
  }

  @SuppressWarnings( "unchecked" )
  @Test
  void withoutASetUpSharedProviderItIsOffForUsersAndAdministratorsSeeWhy() {
    MemoryStore store = new MemoryStore();
    store.json = WidgetAssistant.Settings.of( true ).toJson();
    WidgetAssistantResource.Shared none = new WidgetAssistantResource.Shared() {
      @Override
      public org.pentaho.studio.common.ai.AiSettings read() {
        return org.pentaho.studio.common.ai.AiSettings.none();
      }

      @Override
      public String problem() {
        return "The shared AI provider setting couldn't be opened";
      }
    };
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> new Stub( GOOD ), () -> "suzy", none );
    assertEquals( Map.of( "enabled", false, "insights", false, "ask", false ), r.status( false ).body );
    Map<String, Object> admin = (Map<String, Object>) r.status( true ).body;
    assertEquals( true, admin.get( "on" ) );
    assertEquals( false, ( (Map<String, Object>) admin.get( "ai" ) ).get( "ready" ) );
    assertEquals( "The shared AI provider setting couldn't be opened", admin.get( "problem" ) );
    // a shared setting that can't be read at all counts as not set up
    WidgetAssistantResource broken = new WidgetAssistantResource( store, () -> false, s -> new Stub( GOOD ), () -> "suzy", () -> {
      throw new IllegalStateException( "no repository" );
    } );
    assertEquals( Map.of( "enabled", false, "insights", false, "ask", false ), broken.status( false ).body );
    String body = "{\"request\":\"sales by territory\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"}}";
    assertEquals( 403, r.widget( body, false ).status );
  }

  /** A cube's tree as GET olap/cube answers it: what the plugin describes for the user. */
  static final JsonNode CUBE_META = Json.parse( "{\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"measures\":[{\"uniqueName\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}],"
    + "\"dimensions\":[{\"uniqueName\":\"[Markets]\",\"caption\":\"Markets\",\"type\":\"OTHER\",\"hierarchies\":[{\"uniqueName\":\"[Markets]\",\"hasAll\":true,"
    + "\"levels\":[{\"uniqueName\":\"[Markets].[Territory]\",\"caption\":\"Territory\",\"depth\":1}]}]},"
    + "{\"uniqueName\":\"[Time]\",\"caption\":\"Time\",\"type\":\"TIME\",\"hierarchies\":[{\"uniqueName\":\"[Time]\",\"hasAll\":true,"
    + "\"levels\":[{\"uniqueName\":\"[Time].[Years]\",\"caption\":\"Years\",\"depth\":1,\"dateFormat\":\"[yyyy]\"},"
    + "{\"uniqueName\":\"[Time].[Quarters]\",\"caption\":\"Quarters\",\"depth\":2,\"dateFormat\":\"[yyyy].['QTR'q]\"}]}]}]}" );

  @Test
  void theServerDescribesTheSourceItselfAsMetadataOnly() {
    JsonNode c = WidgetAssistant.cubeCatalog( CUBE_META );
    assertEquals( "[Markets].[Territory]", c.path( "levels" ).path( 0 ).path( "u" ).asText() );
    // a hierarchy with several levels names its dimension, as the browser's cubeCatalog does
    assertEquals( "Time › Quarters", c.path( "levels" ).path( 2 ).path( "caption" ).asText() );
    assertEquals( "[yyyy].['QTR'q]", c.path( "levels" ).path( 2 ).path( "dateFormat" ).asText() );
    assertEquals( "Sales", c.path( "measures" ).path( 0 ).path( "caption" ).asText() );
    JsonNode m = WidgetAssistant.modelCatalog( Json.parse( "{\"domain\":\"d\",\"model\":\"m\",\"categories\":[{\"id\":\"C\",\"columns\":[{\"id\":\"X\",\"name\":\"Country\",\"dataType\":\"STRING\",\"description\":\"secret\"}]}]}" ) );
    assertEquals( "{\"kind\":\"meta\",\"domain\":\"d\",\"model\":\"m\",\"columns\":[{\"id\":\"X\",\"category\":\"C\",\"caption\":\"Country\",\"dataType\":\"STRING\"}]}", m.toString() );
  }

  @Test
  void theEndpointUsesOnlyTheServersDescriptionNeverTheBrowsers() {
    MemoryStore store = new MemoryStore();
    store.json = WidgetAssistant.Settings.of( true ).toJson();
    Stub model = new Stub( GOOD );
    List<String> described = new ArrayList<>();
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> model, () -> "suzy", ( kind, src ) -> {
      described.add( kind + " " + src );
      return CUBE_META;
    }, new WidgetAssistantResource.Quota( 30, () -> 0L ), WidgetAssistantTest.READY );
    // a catalog sent by the browser (with "data" in it) is ignored: the model sees the server's description
    String body = "{\"request\":\"sales by territory\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"},"
      + "\"catalog\":{\"kind\":\"olap\",\"levels\":[{\"u\":\"ROW DATA 123\"}]}}";
    assertEquals( 200, r.widget( body, false ).status );
    assertEquals( List.of( "olap {\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"}" ), described );
    assertFalse( model.users.get( 0 ).contains( "ROW DATA" ) );
    assertTrue( model.users.get( 0 ).contains( "Time › Quarters" ) );
    // no source named: refused before anything is asked
    assertEquals( 400, r.widget( "{\"request\":\"x\",\"catalog\":{}}", false ).status );
    // a source the user can't open
    WidgetAssistantResource denied = new WidgetAssistantResource( store, () -> false, s -> model, () -> "suzy", ( kind, src ) -> {
      throw new org.pentaho.studio.common.PluginQueries.Failure( 403, "no" );
    }, new WidgetAssistantResource.Quota( 30, () -> 0L ), WidgetAssistantTest.READY );
    assertEquals( 403, denied.widget( body, false ).status );
  }

  @Test
  void eachUserHasAnHourlyLimitAndLongRequestsAreRefused() {
    MemoryStore store = new MemoryStore();
    store.json = WidgetAssistant.Settings.of( true ).toJson();
    long[] now = { 0 };
    String[] who = { "suzy" };
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> new Stub( GOOD ), () -> who[ 0 ], ( kind, src ) -> CUBE_META,
      new WidgetAssistantResource.Quota( 2, () -> now[ 0 ] ), WidgetAssistantTest.READY );
    String body = "{\"request\":\"sales by territory\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"}}";
    assertEquals( 200, r.widget( body, false ).status );
    assertEquals( 200, r.widget( body, false ).status );
    assertEquals( 429, r.widget( body, false ).status );
    who[ 0 ] = "pat";
    assertEquals( 200, r.widget( body, false ).status );
    who[ 0 ] = "suzy";
    now[ 0 ] = 3_600_001L;
    assertEquals( 200, r.widget( body, false ).status );
    // too long: refused without using a call
    assertEquals( 422, r.widget( body.replace( "sales by territory", "x".repeat( 1001 ) ), false ).status );
  }

  @Test
  void logLinesCantBeForged() {
    assertEquals( "a\\nINFO fake line\\r\\u0007", WidgetAssistant.oneLine( "a\nINFO fake line\r\u0007" ) );
  }

  @Test
  void theEndpointRefusesWhenOffOrUntrustedAndReportsProblemsPlainly() {
    MemoryStore store = new MemoryStore();
    Stub model = new Stub( GOOD );
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> model, () -> "suzy", ( kind, src ) -> CUBE_META,
      new WidgetAssistantResource.Quota( 100, () -> 0L ), WidgetAssistantTest.READY );
    String body = "{\"request\":\"sales by territory\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"}}";
    assertEquals( 403, r.widget( body, false ).status );
    store.json = WidgetAssistant.Settings.of( true ).toJson();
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
    }, () -> "suzy", ( kind, src ) -> CUBE_META, new WidgetAssistantResource.Quota( 100, () -> 0L ), WidgetAssistantTest.READY );
    assertFalse( String.valueOf( broken.widget( body, false ).body ).contains( "401" ) );
    assertTrue( String.valueOf( broken.widget( body, true ).body ).contains( "401" ) );
    assertEquals( 400, r.widget( "not json", false ).status );
  }

  @Test
  void theServiceAndKeysSavedHereBeforeStayInTheFileForARollback() {
    MemoryStore store = new MemoryStore();
    store.json = "{\"enabled\":true,\"provider\":\"openai\",\"model\":\"gpt-x\",\"anthropicKey\":\"sk-ant-old\",\"openaiKey\":\"sk-oai-old\"}";
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> true, s -> new Stub( GOOD ), () -> "admin", READY );
    assertEquals( 200, r.save( "{\"askSendsData\":true}", true ).status );
    JsonNode saved = Json.parse( store.json );
    assertEquals( "openai", saved.path( "provider" ).asText() );
    assertEquals( "gpt-x", saved.path( "model" ).asText() );
    assertEquals( "sk-ant-old", saved.path( "anthropicKey" ).asText() );
    assertEquals( "sk-oai-old", saved.path( "openaiKey" ).asText() );
    assertTrue( saved.path( "askSendsData" ).asBoolean() );
    // they are never shown, and the assistant uses the shared provider, not them
    assertFalse( String.valueOf( r.status( true ).body ).contains( "sk-" ) );
    assertTrue( WidgetAssistantResource.model( WidgetAssistant.Settings.parse( store.json ).withAi( READY_AI ) ) instanceof SharedWidgetModel );
    // settings stored before there was a choice ("apiKey", Anthropic's) are kept as Anthropic's
    assertTrue( WidgetAssistant.Settings.parse( "{\"enabled\":true,\"apiKey\":\"sk-x\"}" ).toJson().contains( "\"anthropicKey\":\"sk-x\"" ) );
  }

  /** A shared provider that answers what it's given and records the request. */
  static final class FakeProvider implements org.pentaho.studio.common.ai.ChatProvider {
    final List<org.pentaho.studio.common.ai.Chat.Request> requests = new ArrayList<>();
    org.pentaho.studio.common.ai.Chat.Stop stop = org.pentaho.studio.common.ai.Chat.Stop.END;
    String text = "{\"title\":\"x\"}";

    @Override
    public String id() {
      return "fake";
    }

    @Override
    public org.pentaho.studio.common.ai.Chat.Reply chat( org.pentaho.studio.common.ai.Chat.Request request ) {
      requests.add( request );
      var blocks = text == null ? List.<org.pentaho.studio.common.ai.Chat.Block>of() : List.of( org.pentaho.studio.common.ai.Chat.Block.text( text ) );
      return new org.pentaho.studio.common.ai.Chat.Reply( new org.pentaho.studio.common.ai.Chat.Assistant( blocks, "fake", null ), stop, null );
    }
  }

  @Test
  void theSharedModelAsksForTheSchemaAtLowEffortAndReportsPlainly() {
    FakeProvider p = new FakeProvider();
    SharedWidgetModel m = new SharedWidgetModel( p );
    Map<String, Object> schema = WidgetAssistant.schema( CUBE );
    assertEquals( "{\"title\":\"x\"}", m.complete( "sys", "usr", schema ) );
    org.pentaho.studio.common.ai.Chat.Request req = p.requests.get( 0 );
    assertEquals( "sys", req.system() );
    assertEquals( List.of( new org.pentaho.studio.common.ai.Chat.User( "usr" ) ), req.messages() );
    assertEquals( schema, req.outputSchema() );
    assertEquals( org.pentaho.studio.common.ai.Chat.Effort.LOW, req.effort() );
    assertTrue( req.tools().isEmpty() );
    p.stop = org.pentaho.studio.common.ai.Chat.Stop.REFUSED;
    assertTrue( assertThrows( IllegalStateException.class, () -> m.complete( "s", "u", schema ) ).getMessage().contains( "declined" ) );
    p.stop = org.pentaho.studio.common.ai.Chat.Stop.CUT;
    assertTrue( assertThrows( IllegalStateException.class, () -> m.complete( "s", "u", schema ) ).getMessage().contains( "cut off" ) );
    p.stop = org.pentaho.studio.common.ai.Chat.Stop.END;
    p.text = " ";
    assertTrue( assertThrows( IllegalStateException.class, () -> m.complete( "s", "u", schema ) ).getMessage().contains( "no answer" ) );
  }

  @Test
  void theWidgetEndpointWorksThroughTheSharedModel() {
    MemoryStore store = new MemoryStore();
    store.json = WidgetAssistant.Settings.of( true ).toJson();
    FakeProvider p = new FakeProvider();
    p.text = GOOD;
    WidgetAssistantResource r = new WidgetAssistantResource( store, () -> false, s -> new SharedWidgetModel( p ), () -> "suzy", ( kind, src ) -> CUBE_META,
      new WidgetAssistantResource.Quota( 30, () -> 0L ), READY );
    String body = "{\"request\":\"sales by territory\",\"source\":{\"kind\":\"olap\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\"}}";
    assertEquals( 200, r.widget( body, false ).status );
    assertEquals( 1, p.requests.size() );
  }

  @Test
  void settingsDefaults() {
    WidgetAssistant.Settings s = WidgetAssistant.Settings.parse( null );
    assertFalse( s.enabled );
    assertFalse( s.ready() );
    assertFalse( s.ai.ready() );
    assertNull( s.view( false ).get( "ai" ) );
    // turned on here, but no shared provider yet: still off
    assertFalse( WidgetAssistant.Settings.of( true ).ready() );
    assertTrue( WidgetAssistant.Settings.of( true ).withAi( READY_AI ).ready() );
  }
}
