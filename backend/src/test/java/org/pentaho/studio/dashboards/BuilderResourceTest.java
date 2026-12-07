package org.pentaho.studio.dashboards;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The dashboard builder's settings (CWBA-299). */
class BuilderResourceTest {

  @Test
  void onlyAdministratorsChangeTheSwitchAndAnUntrustedFileCountsAsOff() {
    WidgetAssistantTest.MemoryStore store = new WidgetAssistantTest.MemoryStore();
    BuilderResource r = new BuilderResource( store, () -> false, () -> "admin" );
    assertEquals( Map.of( "onlyCertified", false, "admin", false ), r.settings( false ).body, "off by default" );
    assertEquals( 403, r.save( "{\"onlyCertified\":true}", false ).status );
    assertEquals( null, store.json, "nothing written for a non-administrator" );
    assertEquals( 400, r.save( "{\"onlyCertified\":\"yes\"}", true ).status );
    assertEquals( 400, r.save( "not json", true ).status );
    assertEquals( 200, r.save( "{\"onlyCertified\":true}", true ).status );
    assertEquals( Map.of( "onlyCertified", true, "admin", false ), r.settings( false ).body );
    // a file someone else could have written isn't followed
    store.trusted = false;
    assertEquals( Map.of( "onlyCertified", false, "admin", true ), r.settings( true ).body );
  }
}
