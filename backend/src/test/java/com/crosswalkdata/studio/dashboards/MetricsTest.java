/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.studio.mdx.AnalysisCheck;
import org.pentaho.studio.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The certified metrics catalog (CWBA-160): who may do what, caps, visibility and run-time formulas. */
class MetricsTest {
  @TempDir
  Path dir;

  static final String AVG = "[Measures].[Sales] / [Measures].[Quantity]";

  /** A signed-in user with roles; admin and Create Content are switches. */
  static final class World {
    String user = "suzy";
    Set<String> roles = new HashSet<>( Set.of( "Authenticated", "Power User" ) );
    boolean admin;
    boolean create = true;
    String settings;
    final Set<String> hidden = new HashSet<>();
    String failCheck;
    boolean slowCheck;
    int checks;
  }

  MetricCatalog catalog() {
    return new MetricCatalog( () -> dir.resolve( "catalog.json" ), Clock.fixed( Instant.parse( "2026-12-23T10:00:00Z" ), ZoneOffset.UTC ) );
  }

  static MetricsResource resource( MetricCatalog cat, World w ) {
    return resource( cat, w, () -> {
      throw new AssertionError( "no usage index here" );
    }, id -> null );
  }

  static MetricsResource resource( MetricCatalog cat, World w, java.util.function.Supplier<MetricUsage> usage, MetricsResource.Dashboards dashboards ) {
    LoadTimeQueries.Store store = new LoadTimeQueries.Store() {
      @Override
      public String read() {
        return w.settings;
      }

      @Override
      public void write( String json ) {
        w.settings = json;
      }
    };
    MetricsResource.Cubes cubes = new MetricsResource.Cubes() {
      @Override
      public boolean readable( String catalog, String cube ) {
        return !w.hidden.contains( cube );
      }

      @Override
      public void check( String catalog, String cube, String formula, int seconds ) throws MetricsResource.CheckFailed, TimeoutException {
        w.checks++;
        if ( w.slowCheck ) {
          throw new TimeoutException();
        }
        if ( w.failCheck != null ) {
          throw new MetricsResource.CheckFailed( w.failCheck );
        }
      }
    };
    return new MetricsResource( cat, store, () -> w.user == null ? null : new MetricsResource.Identity() {
      final String name = w.user;
      final Set<String> roles = Set.copyOf( w.roles );

      @Override
      public String name() {
        return name;
      }

      @Override
      public Set<String> roles() {
        return roles;
      }
    }, () -> w.admin, () -> w.create, cubes, usage, dashboards );
  }

  static String metric( String name, String cube ) {
    return "{\"catalog\":\"SteelWheels\",\"cube\":\"" + cube + "\",\"name\":\"" + name + "\",\"formula\":\"" + AVG + "\","
      + "\"format\":{\"category\":\"currency\",\"decimals\":2,\"currencySymbol\":\"$\"},\"description\":\"Sales per unit\"}";
  }

  static JsonNode body( LoadTimeQueryResource.Reply r ) {
    return Json.MAPPER.valueToTree( r.body );
  }

  static String error( LoadTimeQueryResource.Reply r ) {
    return String.valueOf( ( (Map<?, ?>) r.body ).get( "error" ) );
  }

  @Test
  void aDraftIsCreatedCheckedAndListedOnlyToPeopleWhoCanReadItsCube() {
    World w = new World();
    MetricsResource res = resource( catalog(), w );
    LoadTimeQueryResource.Reply r = res.createReply( metric( "Average price", "SteelWheelsSales" ) );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    JsonNode m = body( r );
    assertTrue( m.path( "id" ).asText().startsWith( "m-" ) );
    assertEquals( "draft", m.path( "state" ).asText() );
    assertEquals( "suzy", m.path( "owner" ).asText() );
    assertEquals( 1, m.path( "version" ).asInt() );
    assertEquals( "ok", m.path( "check" ).asText() );
    assertEquals( 1, w.checks, "the formula was tried on the cube as the caller" );

    JsonNode list = body( res.listReply( null, null ) );
    assertEquals( 1, list.path( "metrics" ).size() );
    assertTrue( list.path( "metrics" ).get( 0 ).path( "canEdit" ).asBoolean() );
    assertFalse( list.path( "canCertify" ).asBoolean() );

    // someone who can't read the cube doesn't learn the metric or the cube exist, and can't act on it by id
    World other = new World();
    other.user = "tiffany";
    other.hidden.add( "SteelWheelsSales" );
    MetricsResource asOther = resource( catalog(), other );
    assertEquals( 0, body( asOther.listReply( null, null ) ).path( "metrics" ).size() );
    String id = m.path( "id" ).asText();
    assertEquals( 404, asOther.deleteReply( id ).status );
    assertEquals( 404, asOther.updateReply( id, "{\"version\":1,\"name\":\"x\",\"formula\":\"1\"}" ).status );
    // and can't add one to it
    assertEquals( 403, asOther.createReply( metric( "Other", "SteelWheelsSales" ) ).status );
  }

  @Test
  void aDraftCanBeReadAndUsedByAnyoneWhoCanReadTheCubeButChangedOnlyByItsOwner() {
    MetricCatalog cat = catalog();
    World suzy = new World();
    String id = body( resource( cat, suzy ).createReply( metric( "Average price", "SteelWheelsSales" ) ) ).path( "id" ).asText();
    World tiffany = new World();
    tiffany.user = "tiffany";
    MetricsResource asTiffany = resource( cat, tiffany );
    JsonNode seen = body( asTiffany.listReply( "SteelWheels", "SteelWheelsSales" ) ).path( "metrics" ).get( 0 );
    assertEquals( "draft", seen.path( "state" ).asText() );
    assertFalse( seen.path( "canEdit" ).asBoolean() );
    assertFalse( seen.path( "canDelete" ).asBoolean() );
    assertEquals( 403, asTiffany.updateReply( id, "{\"version\":1,\"name\":\"Mine\",\"formula\":\"1\"}" ).status );
    assertEquals( 403, asTiffany.deleteReply( id ).status );
    assertEquals( 403, asTiffany.certifyReply( id, "{\"version\":1}" ).status );
  }

  @Test
  void onlyAdministratorsOrTheConfiguredRoleCertifyAndOnlyTheyChangeOrDeleteACertifiedMetric() {
    MetricCatalog cat = catalog();
    World suzy = new World();
    MetricsResource asSuzy = resource( cat, suzy );
    String id = body( asSuzy.createReply( metric( "Average price", "SteelWheelsSales" ) ) ).path( "id" ).asText();
    assertEquals( 403, asSuzy.certifyReply( id, "{\"version\":1}" ).status );

    World admin = new World();
    admin.user = "admin";
    admin.admin = true;
    MetricsResource asAdmin = resource( cat, admin );
    // a role becomes certifying only through the administrators' settings
    assertEquals( 403, asSuzy.saveSettingsReply( "{\"certifyRole\":\"Power User\"}" ).status );
    assertEquals( 200, asAdmin.saveSettingsReply( "{\"certifyRole\":\"Business Analyst\",\"checkSeconds\":20}" ).status );
    assertEquals( 20, asAdmin.checkSeconds() );

    World analyst = new World();
    analyst.user = "pat";
    analyst.roles.add( "Business Analyst" );
    analyst.settings = admin.settings;
    MetricsResource asAnalyst = resource( cat, analyst );
    assertTrue( body( asAnalyst.listReply( null, null ) ).path( "canCertify" ).asBoolean() );
    LoadTimeQueryResource.Reply c = asAnalyst.certifyReply( id, "{\"version\":1,\"note\":\"Matches finance\"}" );
    assertEquals( 200, c.status, () -> String.valueOf( c.body ) );
    JsonNode cert = body( c );
    assertEquals( "certified", cert.path( "state" ).asText() );
    assertEquals( "pat", cert.path( "certification" ).path( "by" ).asText() );
    assertEquals( "Matches finance", cert.path( "certification" ).path( "note" ).asText() );

    // the owner can no longer change or delete it
    assertEquals( 403, asSuzy.updateReply( id, "{\"version\":2,\"name\":\"Average price\",\"formula\":\"1\"}" ).status );
    assertEquals( 403, asSuzy.deleteReply( id ).status );
    // a certifier can, and the certification then stands for the new definition
    LoadTimeQueryResource.Reply u = asAnalyst.updateReply( id, "{\"version\":2,\"name\":\"Average price\",\"formula\":\"[Measures].[Sales] / ([Measures].[Quantity] + 0)\"}" );
    assertEquals( 200, u.status, () -> String.valueOf( u.body ) );
    assertEquals( "certified", body( u ).path( "state" ).asText() );
    assertEquals( 3, body( u ).path( "version" ).asInt() );
    // removing the certification
    assertEquals( "draft", body( asAnalyst.uncertifyReply( id, 3 ) ).path( "state" ).asText() );
    assertEquals( 200, asAnalyst.certifyReply( id, "{\"version\":4}" ).status );
    assertEquals( 200, asAdmin.deleteReply( id ).status );
    assertEquals( 404, asAdmin.deleteReply( id ).status );
  }

  @Test
  void aWriteBasedOnAnOlderReadIsRefused() {
    MetricCatalog cat = catalog();
    World admin = new World();
    admin.admin = true;
    MetricsResource res = resource( cat, admin );
    String id = body( res.createReply( metric( "Average price", "SteelWheelsSales" ) ) ).path( "id" ).asText();
    assertEquals( 200, res.updateReply( id, "{\"version\":1,\"name\":\"Average price\",\"formula\":\"" + AVG + "\"}" ).status );
    // a second certifier still holding version 1
    LoadTimeQueryResource.Reply stale = res.updateReply( id, "{\"version\":1,\"name\":\"Price\",\"formula\":\"1\"}" );
    assertEquals( 409, stale.status );
    assertEquals( 409, res.certifyReply( id, "{\"version\":1}" ).status, "certifying a definition you haven't seen is refused too" );
    assertEquals( 409, res.uncertifyReply( id, null ).status );
    assertEquals( 409, res.updateReply( id, "{\"name\":\"Price\",\"formula\":\"1\"}" ).status, "no version, no write" );
  }

  @Test
  void namesAreUniquePerCubeWhateverTheCaseAndTheIdNeverChanges() {
    World w = new World();
    MetricsResource res = resource( catalog(), w );
    JsonNode first = body( res.createReply( metric( "Average price", "SteelWheelsSales" ) ) );
    assertEquals( 409, res.createReply( metric( "AVERAGE PRICE", "SteelWheelsSales" ) ).status );
    assertEquals( 200, res.createReply( metric( "Average price", "Quadrant Analysis" ) ).status, "another cube may use the name" );
    String id = first.path( "id" ).asText();
    JsonNode changed = body( res.updateReply( id, "{\"version\":1,\"id\":\"m-other\",\"catalog\":\"X\",\"cube\":\"Y\",\"name\":\"Unit price\",\"formula\":\"" + AVG + "\"}" ) );
    assertEquals( id, changed.path( "id" ).asText() );
    assertEquals( "SteelWheelsSales", changed.path( "cube" ).asText(), "the cube is fixed too" );
    assertEquals( "Unit price", changed.path( "name" ).asText() );
  }

  @Test
  void whatUsersWriteIsCheckedAndCapped() throws Exception {
    World w = new World();
    MetricsResource res = resource( catalog(), w );
    assertEquals( 400, res.createReply( metric( "", "SteelWheelsSales" ) ).status );
    assertEquals( 400, res.createReply( metric( "x".repeat( 81 ), "SteelWheelsSales" ) ).status );
    // a formula that isn't one expression is refused before anything runs
    String bad = metric( "Bad", "SteelWheelsSales" ).replace( AVG, "1 SELECT x FROM [Other]" );
    assertEquals( 400, res.createReply( bad ).status );
    assertEquals( 0, w.checks );
    String comment = metric( "Bad", "SteelWheelsSales" ).replace( AVG, "1 /* x */" );
    assertEquals( 400, res.createReply( comment ).status );
    assertEquals( 400, res.createReply( metric( "Bad", "SteelWheelsSales" ).replace( "Sales per unit", "d".repeat( 1001 ) ) ).status );
    assertEquals( 400, res.createReply( metric( "Bad", "SteelWheelsSales" ).replace( "\"decimals\":2", "\"decimals\":11" ) ).status );
    assertEquals( 413, res.createReply( "{\"name\":\"" + "x".repeat( MetricsResource.MAX_BODY ) + "\"}" ).status );
    // a formula the cube refuses is refused, with the cube's reason
    w.failCheck = "MDX object '[Measures].[Nope]' not found";
    LoadTimeQueryResource.Reply refused = res.createReply( metric( "Nope", "SteelWheelsSales" ) );
    assertEquals( 400, refused.status );
    assertTrue( error( refused ).contains( "not found" ) );
    w.failCheck = null;
    // a check that runs out of time is saved, marked unverified
    w.slowCheck = true;
    JsonNode slow = body( res.createReply( metric( "Slow", "SteelWheelsSales" ) ) );
    assertEquals( "unverified", slow.path( "check" ).asText() );
    w.slowCheck = false;
    // without Create Content, nothing is added
    w.create = false;
    assertEquals( 403, res.createReply( metric( "No", "SteelWheelsSales" ) ).status );
    w.create = true;
    // writes per day: 1 above, so 19 more, then refused
    for ( int i = 0; i < MetricCatalog.WRITES_PER_DAY - 1; i++ ) {
      assertEquals( 200, res.createReply( metric( "M" + i, "SteelWheelsSales" ) ).status );
    }
    assertEquals( 429, res.createReply( metric( "One more", "SteelWheelsSales" ) ).status );
    assertTrue( Files.readString( dir.resolve( "catalog.json" ) ).contains( "\"metrics\"" ) );
  }

  @Test
  void noOneOwnsMoreThanTheCap() throws Exception {
    MetricCatalog cat = catalog();
    MetricCatalog.Caller suzy = new MetricCatalog.Caller( "suzy", false, false, true );
    // spread over days so the daily cap doesn't stop it first
    for ( int i = 0; i < MetricCatalog.MAX_PER_OWNER; i++ ) {
      MetricCatalog day = new MetricCatalog( () -> dir.resolve( "catalog.json" ), Clock.fixed( Instant.parse( "2026-01-01T10:00:00Z" ).plusSeconds( 86_400L * i ), ZoneOffset.UTC ) );
      day.create( suzy, Json.parse( metric( "M" + i, "SteelWheelsSales" ) ) );
    }
    MetricCatalog.Refused e = assertThrows( MetricCatalog.Refused.class, () -> cat.create( suzy, Json.parse( metric( "One more", "SteelWheelsSales" ) ) ) );
    assertEquals( 409, e.status );
  }

  @Test
  void aWidgetRunsTheMetricsCurrentFormulaAndAGoneMetricRefusesIt() throws Exception {
    MetricCatalog cat = catalog();
    MetricCatalog.Caller admin = new MetricCatalog.Caller( "admin", true, true, true );
    ObjectNode m = cat.create( admin, Json.parse( metric( "Average price", "SteelWheelsSales" ) ) );
    String id = m.path( "id" ).asText();
    String spec = "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\",\"rows\":[],\"columns\":[],"
      + "\"measures\":[{\"id\":\"a\",\"kind\":\"calc\",\"metric\":\"" + id + "\",\"caption\":\"Average price\"}],\"filters\":[]}";
    ObjectNode s = (ObjectNode) Json.parse( spec );
    cat.resolve( s );
    assertEquals( AVG, s.path( "measures" ).get( 0 ).path( "expression" ).asText() );
    assertEquals( "currency", s.path( "measures" ).get( 0 ).path( "format" ).path( "category" ).asText() );

    // a saved copy of a formula is never what runs
    ObjectNode stale = (ObjectNode) Json.parse( spec.replace( "\"caption\"", "\"expression\":\"999\",\"caption\"" ) );
    cat.resolve( stale );
    assertEquals( AVG, stale.path( "measures" ).get( 0 ).path( "expression" ).asText() );

    // two dashboards' widgets pick up a changed definition
    cat.update( admin, id, Json.parse( "{\"version\":1,\"name\":\"Average price\",\"formula\":\"[Measures].[Sales] / 2\"}" ) );
    for ( int i = 0; i < 2; i++ ) {
      ObjectNode again = (ObjectNode) Json.parse( spec );
      cat.resolve( again );
      assertEquals( "[Measures].[Sales] / 2", again.path( "measures" ).get( 0 ).path( "expression" ).asText() );
    }

    // a metric of another cube is not available here
    ObjectNode elsewhere = (ObjectNode) Json.parse( spec.replace( "\"cube\":\"SteelWheelsSales\"", "\"cube\":\"Quadrant Analysis\"" ) );
    assertThrows( org.pentaho.studio.mdx.InvalidSpec.class, () -> cat.resolve( elsewhere ) );
    cat.delete( admin, id );
    assertEquals( "A metric this widget uses isn't available.",
      assertThrows( org.pentaho.studio.mdx.InvalidSpec.class, () -> cat.resolve( (ObjectNode) Json.parse( spec ) ) ).getMessage() );
  }

  @Test
  void aScheduledRunTakesTheMetricAsItsOwnerCanSeeIt() throws Exception {
    MetricCatalog cat = catalog();
    MetricCatalog.Caller admin = new MetricCatalog.Caller( "admin", true, true, true );
    String id = cat.create( admin, Json.parse( metric( "Average price", "SteelWheelsSales" ) ) ).path( "id" ).asText();
    String spec = BuilderChartTest.SPEC.replace( "{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\"}",
      "{\"id\":\"m1\",\"kind\":\"calc\",\"metric\":\"" + id + "\",\"caption\":\"Average price\"}" );
    JsonNode widget = InlineWidgetsTest.widget( "{\"kind\":\"analysis\",\"spec\":" + spec + "}", "" );
    BuilderChartTest.FakeCubes cubes = new BuilderChartTest.FakeCubes();
    JsonNode file = InlineWidgets.cubeChartFile( widget, Json.parse( InlineWidgetsTest.EMPTY_DASH ), cubes, InlineWidgetsTest.TODAY, AnalysisCheck.Limits.CHART, () -> cat );
    assertTrue( file.path( "exec" ).path( "mdx" ).asText().contains( AVG ), file.path( "exec" ).path( "mdx" ).asText() );
    assertFalse( widget.toString().contains( AVG ), "the dashboard's own definition isn't changed" );

    // the schedule's owner can't see the metric (it is on a cube they can't read): "metric not available", nothing run
    cubes.readable = false;
    assertEquals( "A metric this widget uses isn't available.", assertThrows( InlineWidgets.Refused.class,
      () -> InlineWidgets.cubeChartFile( widget, Json.parse( InlineWidgetsTest.EMPTY_DASH ), cubes, InlineWidgetsTest.TODAY, AnalysisCheck.Limits.CHART, () -> cat ) ).getMessage() );
    // the metric is gone: "metric not available"
    cubes.readable = true;
    cat.delete( admin, id );
    assertEquals( "A metric this widget uses isn't available.", assertThrows( InlineWidgets.Refused.class,
      () -> InlineWidgets.cubeChartFile( widget, Json.parse( InlineWidgetsTest.EMPTY_DASH ), cubes, InlineWidgetsTest.TODAY, AnalysisCheck.Limits.CHART, () -> cat ) ).getMessage() );
    assertTrue( cubes.ran.isEmpty() );
  }
}
