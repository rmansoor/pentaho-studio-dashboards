/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Smart alerts (CWBA-158): the detector, what is sent and to whom, limits, and the state kept between runs. */
class SmartAlertsTest {
  static final LocalDate TODAY = LocalDate.of( 2026, 12, 23 );
  static final AnomalyDetector.Settings S = AnomalyDetector.Settings.DEFAULTS;

  // ---- the detector ----

  static AnomalyDetector.Series series( String name, List<Double> values ) {
    List<String> periods = new ArrayList<>();
    for ( int i = 0; i < values.size(); i++ ) {
      periods.add( "W" + i );
    }
    return new AnomalyDetector.Series( name, periods, values );
  }

  /** Three years of weekly values with a yearly shape and a little noise, the same each run. */
  static List<Double> weekly( int weeks, long seed, double base ) {
    java.util.Random r = new java.util.Random( seed );
    List<Double> out = new ArrayList<>();
    for ( int w = 0; w < weeks; w++ ) {
      out.add( Math.round( ( base + base * 0.3 * Math.sin( 2 * Math.PI * w / 52 ) + ( r.nextDouble() - 0.5 ) * base * 0.06 ) * 100 ) / 100.0 );
    }
    return out;
  }

  @Test
  void theDetectorUsesTheSameWeekInEarlierYearsAndARobustSpread() {
    List<Double> v = weekly( 157, 1, 1000 );
    // a usual week: nothing
    assertNull( AnomalyDetector.latest( series( "EMEA", v ), 52, S.threshold( "medium" ), S ) );
    // twice the usual: unusual, upward, at every sensitivity
    v.set( 156, v.get( 156 ) * 2 );
    for ( String s : List.of( "low", "medium", "high" ) ) {
      AnomalyDetector.Flag f = AnomalyDetector.latest( series( "EMEA", v ), 52, S.threshold( s ), S );
      assertNotNull( f, s );
      assertTrue( f.up() );
      assertEquals( "W156", f.period );
    }
    // the expected value is the median of the same week in the three earlier years
    double same = AnomalyDetector.median( List.of( v.get( 104 ), v.get( 52 ), v.get( 0 ) ) );
    assertEquals( same, AnomalyDetector.latest( series( "EMEA", v ), 52, 3.5, S ).expected, 1e-9 );
    // a seasonal peak isn't unusual when last year had it too: the yearly shape is learned, not flagged
    List<Double> peak = weekly( 157, 2, 1000 );
    assertNull( AnomalyDetector.latest( series( "NA", peak.subList( 0, 140 ) ), 52, 2.5, S ) );
  }

  @Test
  void aShortHistoryIsNotJudgedAndAFlatOneNeedsABigChange() {
    List<Double> seven = new ArrayList<>( List.of( 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 50.0 ) );
    assertNull( AnomalyDetector.latest( series( "x", seven ), 0, 2.5, S ), "seven earlier values: no baseline yet" );
    List<Double> flat = new ArrayList<>( List.of( 10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 10.0, 14.0 ) );
    assertNull( AnomalyDetector.latest( series( "x", flat ), 0, 2.5, S ), "40% off a flat line is under the 50% the settings ask" );
    flat.set( 9, 16.0 );
    AnomalyDetector.Flag f = AnomalyDetector.latest( series( "x", flat ), 0, 2.5, S );
    assertNotNull( f );
    assertEquals( 10.0, f.expected );
    // direction: a drop isn't sent to an alert that asks for rises only
    flat.set( 9, 2.0 );
    assertTrue( AnomalyDetector.detect( List.of( series( "x", flat ) ), 0, "high", "up", S ).isEmpty() );
    assertEquals( 1, AnomalyDetector.detect( List.of( series( "x", flat ) ), 0, "high", "down", S ).size() );
    assertEquals( 52, AnomalyDetector.season( "TimeWeeks" ) );
    assertEquals( 0, AnomalyDetector.season( "TimeYears" ) );
  }

  // ---- a dashboard, a cube and its rows ----

  static final String CUBE_META = "{\"measures\":[{\"uniqueName\":\"[Measures].[Sales]\",\"caption\":\"Sales\"},{\"uniqueName\":\"[Measures].[Quantity]\"}],"
    + "\"dimensions\":[{\"caption\":\"Time\",\"hierarchies\":[{\"uniqueName\":\"[Time]\",\"levels\":[{\"uniqueName\":\"[Time].[Years]\",\"levelType\":\"TimeYears\"},"
    + "{\"uniqueName\":\"[Time].[Weeks]\",\"caption\":\"Week\",\"levelType\":\"TimeWeeks\",\"depth\":2}]}]},"
    + "{\"caption\":\"Markets\",\"hierarchies\":[{\"uniqueName\":\"[Markets]\",\"levels\":[{\"uniqueName\":\"[Markets].[Territory]\",\"caption\":\"Territory\",\"depth\":1}]}]}]}";

  static final String SPEC = "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"rows\":[{\"level\":\"[Time].[Weeks]\",\"hierarchy\":\"[Time]\"}],\"columns\":[{\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}],"
    + "\"measures\":[{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}],"
    + "\"filters\":[{\"id\":\"top\",\"kind\":\"lastN\",\"from\":\"last\",\"count\":8,\"measure\":\"[Measures].[Sales]\",\"level\":\"[Time].[Weeks]\",\"hierarchy\":\"[Time]\"}],\"view\":\"line\"}";

  static JsonNode dashboard() {
    return Json.parse( "{\"version\":2,\"kind\":\"dashboard\",\"title\":\"Weekly sales\",\"parameters\":[],"
      + "\"widgets\":[{\"id\":\"w1\",\"type\":\"analysis\",\"title\":\"Sales by territory\",\"query\":{\"kind\":\"analysis\",\"spec\":" + SPEC + "}},"
      + "{\"id\":\"t1\",\"type\":\"text\",\"text\":\"Notes\"}],"
      + "\"pages\":[{\"id\":\"p1\",\"title\":\"One\",\"layouts\":{\"lg\":[{\"i\":\"w1\",\"x\":0,\"y\":0,\"w\":12,\"h\":8}]}}]}" );
  }

  static final class Cubes implements BuilderResource.Cubes {
    boolean readable = true;

    @Override
    public JsonNode describe( String catalog, String cube ) throws PluginQueries.Failure {
      if ( !readable ) {
        throw new PluginQueries.Failure( 403, "No cube " + cube + " that you can open" );
      }
      return Json.parse( CUBE_META );
    }

    @Override
    public JsonNode run( String catalog, String mdx ) {
      throw new UnsupportedOperationException();
    }
  }

  /** The cube's rows as the current user sees them: row security hides EMEA from suzy. */
  static final class Rows implements DashboardRenderer.TableSource {
    final Supplier<String> user;
    final Map<String, List<Double>> data = new java.util.LinkedHashMap<>();
    final List<JsonNode> ran = new ArrayList<>();

    Rows( Supplier<String> user ) {
      this.user = user;
      data.put( "EMEA", weekly( 157, 11, 1000 ) );
      data.put( "NA", weekly( 157, 12, 3000 ) );
      data.put( "APAC", weekly( 157, 13, 500 ) );
    }

    @Override
    public TableData run( JsonNode file, StudioParams params ) {
      ran.add( file );
      TableData t = new TableData();
      t.headers.addAll( List.of( "Territory", "Week", "Sales" ) );
      t.labelColumns = 2;
      for ( Map.Entry<String, List<Double>> e : data.entrySet() ) {
        if ( "suzy".equals( user.get() ) && "EMEA".equals( e.getKey() ) ) {
          continue;
        }
        for ( int i = 0; i < e.getValue().size(); i++ ) {
          Double v = e.getValue().get( i );
          t.addRow( TableData.RowKind.DATA, List.of( e.getKey(), "W" + i, v == null ? "" : String.valueOf( v ) ), java.util.Arrays.asList( null, null, v ) );
        }
      }
      return t;
    }
  }

  static SmartAlert.Config anomaly( String extra ) throws SmartAlert.Refused {
    return SmartAlert.fromJson( "anomaly", Json.parse( "{\"widget\":\"w1\",\"sensitivity\":\"medium\",\"direction\":\"both\",\"skipCurrent\":false" + extra + "}" ) );
  }

  @Test
  void theAlertRunsTheWidgetsMeasureBySeriesAndTimeOverTheWholeHistory() throws Exception {
    Rows rows = new Rows( () -> "pat" );
    SmartAlert.Sources src = new SmartAlert.Sources( rows, p -> null, new Cubes() );
    SmartAlert.Outcome o = SmartAlert.evaluate( anomaly( "" ), dashboard(), StudioParams.none(), src, S, TODAY );
    assertEquals( 3, o.seriesCount );
    assertFalse( o.triggered(), "a usual week sends nothing" );
    String mdx = rows.ran.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    assertTrue( mdx.contains( "[Markets].[Territory]" ) && mdx.contains( "[Time].[Weeks]" ), mdx );
    assertTrue( mdx.contains( "Tail(" ) && mdx.contains( ", 157)" ), "the latest 156 weeks and this one, not the widget's last 8: " + mdx );
    assertFalse( mdx.contains( ", 8)" ), mdx );
    assertEquals( 52, o.plan.season );
  }

  @Test
  void aSpikeInThreeYearsOfWeeksIsSentOnceForTheRightSeries() throws Exception {
    Rows rows = new Rows( () -> "pat" );
    rows.data.get( "NA" ).set( 156, rows.data.get( "NA" ).get( 156 ) * 2.2 );
    SmartAlert.Sources src = new SmartAlert.Sources( rows, p -> null, new Cubes() );
    SmartAlert.Outcome o = SmartAlert.evaluate( anomaly( "" ), dashboard(), StudioParams.none(), src, S, TODAY );
    assertEquals( 1, o.flags.size() );
    assertEquals( "NA", o.flags.get( 0 ).series );
    assertEquals( "W156", o.flags.get( 0 ).period );
    String summary = SmartAlert.summary( o, "Weekly sales" );
    assertTrue( summary.startsWith( "One unusual value in \"Sales by territory\" on the dashboard \"Weekly sales\":" ), summary );
    assertTrue( summary.contains( "NA, W156: Sales " ) && summary.contains( "higher than the usual" ), summary );
    // the week still under way is left out when the alert asks (the default)
    SmartAlert.Outcome skipped = SmartAlert.evaluate( anomaly( ",\"skipCurrent\":true" ), dashboard(), StudioParams.none(), src, S, TODAY );
    assertFalse( skipped.triggered() );
  }

  @Test
  void theValuesAreTheSubscribersOwnRowSecurityApplies() throws Exception {
    Rows asSuzy = new Rows( () -> "suzy" );
    asSuzy.data.get( "EMEA" ).set( 156, 99999.0 );
    SmartAlert.Outcome o = SmartAlert.evaluate( anomaly( "" ), dashboard(), StudioParams.none(), new SmartAlert.Sources( asSuzy, p -> null, new Cubes() ), S, TODAY );
    assertEquals( 2, o.seriesCount, "suzy's rows only" );
    assertFalse( o.triggered(), "EMEA's spike isn't in what suzy can see, so nothing about it is sent to her" );
    // a cube the subscriber can't open: refused with the plugin's sentence, and nothing runs
    Cubes closed = new Cubes();
    closed.readable = false;
    Rows rows = new Rows( () -> "suzy" );
    assertEquals( "No cube SteelWheelsSales that you can open", assertThrows( SmartAlert.Refused.class,
      () -> SmartAlert.evaluate( anomaly( "" ), dashboard(), StudioParams.none(), new SmartAlert.Sources( rows, p -> null, closed ), S, TODAY ) ).getMessage() );
    assertTrue( rows.ran.isEmpty() );
  }

  @Test
  void settingsThatDontParseAreRefusedInPlainWords() {
    assertThrows( SmartAlert.Refused.class, () -> SmartAlert.fromJson( "anomaly", Json.parse( "{\"widget\":\"w1\",\"sensitivity\":\"extreme\"}" ) ) );
    assertThrows( SmartAlert.Refused.class, () -> SmartAlert.fromJson( "kpi", Json.parse( "{\"widget\":\"w1\",\"op\":\"GT\"}" ) ) );
    assertThrows( SmartAlert.Refused.class, () -> SmartAlert.parse( Map.of( SmartAlert.ANOMALY_PARAM, "{not json" ) ) );
    assertEquals( "The widget this alert watches is no longer on the dashboard.", assertThrows( SmartAlert.Refused.class,
      () -> SmartAlert.evaluate( SmartAlert.fromJson( "anomaly", Json.parse( "{\"widget\":\"gone\"}" ) ), dashboard(), StudioParams.none(),
        new SmartAlert.Sources( new Rows( () -> "pat" ), p -> null, new Cubes() ), S, TODAY ) ).getMessage() );
    assertEquals( "Alerts on unusual changes need a chart with a time level, such as weeks or months.", assertThrows( SmartAlert.Refused.class,
      () -> SmartAlert.evaluate( anomaly( "" ), Json.parse( dashboard().toString().replace( "[Time].[Weeks]", "[Time].[Years]" ).replace( "\"levelType\":\"TimeYears\"", "" ) ),
        StudioParams.none(), new SmartAlert.Sources( new Rows( () -> "pat" ), p -> null, new NoTimeCubes() ), S, TODAY ) ).getMessage() );
  }

  /** A cube whose levels have no time type. */
  static final class NoTimeCubes implements BuilderResource.Cubes {
    @Override
    public JsonNode describe( String catalog, String cube ) {
      return Json.parse( CUBE_META.replace( ",\"levelType\":\"TimeYears\"", "" ) );
    }

    @Override
    public JsonNode run( String catalog, String mdx ) {
      throw new UnsupportedOperationException();
    }
  }

  @Test
  void aKpiTileAlertComparesItsLatestPeriodWithTheNumberSet() throws Exception {
    JsonNode dash = Json.parse( dashboard().toString().replace( "{\"id\":\"w1\",\"type\":\"analysis\"",
      "{\"id\":\"w1\",\"type\":\"kpi\",\"kpi\":{\"measure\":\"[Measures].[Sales]\",\"compareLevel\":\"[Time].[Weeks]\"}" ) );
    List<JsonNode> ran = new ArrayList<>();
    DashboardRenderer.TableSource weeks = ( file, params ) -> {
      ran.add( file );
      TableData t = new TableData();
      t.headers.addAll( List.of( "Week", "Sales" ) );
      t.labelColumns = 1;
      t.addRow( TableData.RowKind.DATA, List.of( "W1", "900" ), java.util.Arrays.asList( null, 900.0 ) );
      t.addRow( TableData.RowKind.DATA, List.of( "W2", "1,200" ), java.util.Arrays.asList( null, 1200.0 ) );
      return t;
    };
    SmartAlert.Sources src = new SmartAlert.Sources( weeks, p -> null, new Cubes() );
    SmartAlert.Outcome below = SmartAlert.evaluate( SmartAlert.fromJson( "kpi", Json.parse( "{\"widget\":\"w1\",\"op\":\"LT\",\"value\":1000}" ) ), dash, StudioParams.none(), src, S, TODAY );
    assertFalse( below.triggered() );
    assertEquals( 1200.0, below.kpiValue );
    assertEquals( "W2", below.kpiPeriod );
    SmartAlert.Outcome above = SmartAlert.evaluate( SmartAlert.fromJson( "kpi", Json.parse( "{\"widget\":\"w1\",\"op\":\"GT\",\"value\":1000}" ) ), dash, StudioParams.none(), src, S, TODAY );
    assertTrue( above.triggered() );
    assertTrue( SmartAlert.summary( above, "Weekly sales" ).contains( "W2: Sales 1,200 is above 1,000" ), SmartAlert.summary( above, "Weekly sales" ) );
    String mdx = ran.get( 0 ).path( "exec" ).path( "mdx" ).asText();
    assertFalse( mdx.contains( "[Markets].[Territory]" ), "a KPI tile is one series, over its comparison level: " + mdx );
    // a threshold alert is for KPI tiles only
    assertThrows( SmartAlert.Refused.class, () -> SmartAlert.evaluate( SmartAlert.fromJson( "kpi", Json.parse( "{\"widget\":\"w1\",\"op\":\"GT\",\"value\":1}" ) ),
      dashboard(), StudioParams.none(), src, S, TODAY ) );
  }

  // ---- the run: who gets it, limits, state ----

  static final class MovableClock extends Clock {
    Instant now = Instant.parse( "2026-12-23T09:00:00Z" );

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone( ZoneId zone ) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void add( Duration d ) {
      now = now.plus( d );
    }
  }

  static final class FakePlatform implements AlertRunner.Platform {
    String user = "pat";
    List<String> jobs = new ArrayList<>( List.of( "L1" ) );
    Optional<String> email = Optional.of( "pat@example.com" );
    AlertState.Limits limits = AlertState.Limits.DEFAULTS;

    @Override
    public String user() {
      return user;
    }

    @Override
    public List<String> alertJobs( String u ) {
      return jobs;
    }

    @Override
    public Optional<String> email() {
      return email;
    }

    @Override
    public String link( Map<String, Object> jobParams, StudioParams params ) {
      return "http://localhost/pentaho/api/repos/:home:pat:Weekly.xboard/xboard.view";
    }

    @Override
    public AnomalyDetector.Settings detector() {
      return S;
    }

    @Override
    public AlertState.Limits limits() {
      return limits;
    }
  }

  static Map<String, Object> jobParams() {
    Map<String, Object> p = new HashMap<>();
    p.put( AlertRunner.LINEAGE, "L1" );
    p.put( SmartAlert.ANOMALY_PARAM, "{\"widget\":\"w1\",\"skipCurrent\":false}" );
    p.put( "_SCH_EMAIL_TO", "team@example.com,boss@example.com" );
    p.put( "_SCH_EMAIL_CC", "cc@example.com" );
    p.put( "_SCH_EMAIL_BCC", "bcc@example.com" );
    return p;
  }

  static AlertRunner.Result run( Map<String, Object> job, AlertRunner.Platform p, AlertState state, Rows rows ) throws Exception {
    SmartAlert.Sources src = new SmartAlert.Sources( rows, path -> null, new Cubes() );
    Supplier<DashboardRenderer> renderer = () -> new DashboardRenderer( rows, path -> null, s -> null, new BuilderResourceTest.FakeReports(), new Cubes() );
    return AlertRunner.run( SmartAlert.parse( job ), dashboard(), job, p, state, src, renderer, TODAY );
  }

  @Test
  void anUnusualValueGoesToTheSubscribersOwnAddressOnlyAndOnlyOnce( @TempDir Path dir ) throws Exception {
    MovableClock clock = new MovableClock();
    AlertState state = new AlertState( () -> dir.resolve( "state.json" ), clock );
    FakePlatform p = new FakePlatform();
    Rows rows = new Rows( () -> "pat" );
    rows.data.get( "APAC" ).set( 156, 5.0 );

    Map<String, Object> job = jobParams();
    AlertRunner.Result r = run( job, p, state, rows );
    assertNull( r.failure );
    assertNotNull( r.pdf );
    assertEquals( "%PDF", new String( r.pdf, 0, 4, StandardCharsets.US_ASCII ) );
    assertEquals( "pat@example.com", job.get( "_SCH_EMAIL_TO" ), "the schedule's other recipients are dropped" );
    assertFalse( job.containsKey( "_SCH_EMAIL_CC" ) );
    assertFalse( job.containsKey( "_SCH_EMAIL_BCC" ) );
    String message = String.valueOf( job.get( "_SCH_EMAIL_MESSAGE" ) );
    assertTrue( message.contains( "APAC, W156: Sales 5, lower than the usual" ), message );
    assertTrue( message.contains( "Open the dashboard: http://localhost/pentaho/" ), message );

    // the next run finds the same week: nothing is sent again
    clock.add( Duration.ofMinutes( 16 ) );
    job = jobParams();
    r = run( job, p, state, rows );
    assertNull( r.pdf );
    assertNull( r.failure );
    assertFalse( job.containsKey( "_SCH_EMAIL_TO" ), "no email" );

    // the week is back to usual, then unusual again: sent again
    double was = rows.data.get( "APAC" ).get( 155 );
    rows.data.get( "APAC" ).set( 156, was );
    clock.add( Duration.ofMinutes( 16 ) );
    assertNull( run( jobParams(), p, state, rows ).pdf );
    rows.data.get( "APAC" ).set( 156, 5.0 );
    clock.add( Duration.ofMinutes( 16 ) );
    assertNotNull( run( jobParams(), p, state, rows ).pdf );
  }

  @Test
  void withNoAddressTheResultIsKeptButNoOneIsEmailed( @TempDir Path dir ) throws Exception {
    FakePlatform p = new FakePlatform();
    p.email = Optional.empty();
    Rows rows = new Rows( () -> "pat" );
    rows.data.get( "NA" ).set( 156, 1.0 );
    Map<String, Object> job = jobParams();
    AlertRunner.Result r = run( job, p, new AlertState( () -> dir.resolve( "s.json" ), new MovableClock() ), rows );
    assertNotNull( r.pdf );
    assertFalse( job.containsKey( "_SCH_EMAIL_TO" ) );
    assertFalse( job.containsKey( "_SCH_EMAIL_CC" ) );
  }

  @Test
  void limitsOnAlertsRunsAndTests( @TempDir Path dir ) throws Exception {
    MovableClock clock = new MovableClock();
    AlertState state = new AlertState( () -> dir.resolve( "state.json" ), clock );
    FakePlatform p = new FakePlatform();
    Rows rows = new Rows( () -> "pat" );
    // the 21st alert (by the scheduler's own list) doesn't run
    p.jobs = new ArrayList<>();
    for ( int i = 0; i < 20; i++ ) {
      p.jobs.add( "older" + i );
    }
    p.jobs.add( "L1" );
    Map<String, Object> job = jobParams();
    AlertRunner.Result r = run( job, p, state, rows );
    assertTrue( r.failure.contains( "more than 20 alerts" ), r.failure );
    assertFalse( job.containsKey( "_SCH_EMAIL_TO" ) );
    assertTrue( rows.ran.isEmpty() );

    // once per 15 minutes per schedule
    p.jobs = List.of( "L1" );
    run( jobParams(), p, state, rows );
    int ran = rows.ran.size();
    clock.add( Duration.ofMinutes( 5 ) );
    job = jobParams();
    r = run( job, p, state, rows );
    assertNull( r.failure );
    assertEquals( ran, rows.ran.size(), "too soon: not evaluated" );
    assertFalse( job.containsKey( "_SCH_EMAIL_TO" ) );

    // evaluations per user per hour, Test runs counted too; Test runs have their own smaller limit
    p.limits = new AlertState.Limits( 20, 3, 1 );
    clock.add( Duration.ofHours( 2 ) );
    assertTrue( state.preview( "pat", p.limits ) );
    assertFalse( state.preview( "pat", p.limits ), "one Test run an hour" );
    assertTrue( state.evaluation( "pat", p.limits ) );
    assertTrue( state.evaluation( "pat", p.limits ) );
    clock.add( Duration.ofMinutes( 16 ) );
    r = run( jobParams(), p, state, rows );
    assertTrue( r.failure.contains( "3 times in the last hour" ), r.failure );
    assertTrue( state.evaluation( "kim", p.limits ), "per user" );
    clock.add( Duration.ofMinutes( 61 ) );
    assertTrue( state.evaluation( "pat", p.limits ) );
  }

  @Test
  void theStateForgetsDeletedSchedulesAndIsReplacedWhole( @TempDir Path dir ) throws Exception {
    MovableClock clock = new MovableClock();
    AlertState state = new AlertState( () -> dir.resolve( "state.json" ), clock );
    AnomalyDetector.Flag f = new AnomalyDetector.Flag( "NA", "W1", 1, 2, -5 );
    state.fresh( "A", "pat", List.of( f ) );
    state.fresh( "B", "pat", List.of( f ) );
    state.fresh( "C", "kim", List.of( f ) );
    assertEquals( Set.of( "A", "B", "C" ), state.jobs() );
    // pat's run: pat's schedules the scheduler still has; kim's entries aren't pat's to judge
    state.sweep( "pat", List.of( "A" )::contains );
    assertEquals( Set.of( "A", "C" ), state.jobs() );
    // at start, as the system: every schedule
    state.sweep( null, List.of( "A" )::contains );
    assertEquals( Set.of( "A" ), state.jobs() );
    // entries untouched for 90 days go
    clock.add( Duration.ofDays( 91 ) );
    state.sweep( null, j -> true );
    assertTrue( state.jobs().isEmpty() );
    // no temporary files are left behind
    try ( var files = java.nio.file.Files.list( dir ) ) {
      assertEquals( Set.of( "state.json", "state.json.lock" ), files.map( x -> x.getFileName().toString() ).collect( java.util.stream.Collectors.toSet() ) );
    }
  }

  @Test
  void theLinkOpensTheDashboardWithTheSchedulesFilters() {
    StudioParams params = StudioParams.none().with( Map.of( "region", List.of( new StudioParams.Value( "[Markets].[EMEA]", "EMEA" ),
      new StudioParams.Value( "[Markets].[Japan & Korea]", "Japan & Korea" ) ) ) );
    String link = AlertRunner.link( "http://localhost:8080/pentaho/", "/home/pat/Weekly sales.xboard", params );
    assertTrue( link.startsWith( "http://localhost:8080/pentaho/api/repos/:home:pat:Weekly%20sales.xboard/xboard.view#f.region=" ), link );
    assertTrue( link.contains( "&f.region=%5BMarkets%5D.%5BJapan%20%26%20Korea%5D%7C%7CJapan%20%26%20Korea" ), link );
    assertEquals( "/home/pat/x.xboard", AlertRunner.inputPath( Map.of( "inputFile", "/home/pat/x.xboard" ) ) );
    assertNull( AlertRunner.inputPath( Map.of( "inputFile", "/home/pat/x.xanalyzer" ) ) );
  }

  // ---- the endpoints ----

  static final class FakeEndpoints implements AlertsResource.Platform {
    String user = "pat";
    String own = "";
    boolean canRead = true;

    @Override
    public String user() {
      return user;
    }

    @Override
    public Optional<String> own() {
      return own.isEmpty() ? Optional.empty() : Optional.of( own );
    }

    @Override
    public Optional<String> address() {
      return own();
    }

    @Override
    public void setOwn( String email ) {
      own = email;
    }

    @Override
    public List<String> alertJobs( String u ) {
      return List.of( "L1", "L2" );
    }

    @Override
    public Set<String> alertWidgets( String u, String path ) {
      return Set.of( "w1" );
    }

    @Override
    public JsonNode dashboard( String path ) throws Exception {
      if ( !canRead ) {
        throw new SecurityException( "no" );
      }
      return SmartAlertsTest.dashboard();
    }
  }

  @Test
  void theEndpointsTestAsTheCallerAndKeepTheirOwnLimit( @TempDir Path dir ) throws Exception {
    FakeEndpoints p = new FakeEndpoints();
    Rows rows = new Rows( () -> "pat" );
    rows.data.get( "EMEA" ).set( 156, 4000.0 );
    AlertState state = new AlertState( () -> dir.resolve( "s.json" ), new MovableClock() );
    AlertsResource res = new AlertsResource( p, state, new SmartAlert.Sources( rows, x -> null, new Cubes() ), () -> S, () -> new AlertState.Limits( 20, 60, 2 ) );

    String body = "{\"path\":\"/home/pat/Weekly.xboard\",\"alert\":{\"kind\":\"anomaly\",\"widget\":\"w1\",\"skipCurrent\":false}}";
    LoadTimeQueryResource.Reply r = res.previewReply( body );
    assertEquals( 200, r.status );
    JsonNode out = Json.MAPPER.valueToTree( r.body );
    assertTrue( out.path( "triggered" ).asBoolean() );
    assertEquals( "EMEA", out.path( "flags" ).path( 0 ).path( "series" ).asText() );
    assertEquals( 200, res.previewReply( body ).status );
    assertEquals( 429, res.previewReply( body ).status, "two Test runs an hour here" );

    p.canRead = false;
    assertEquals( 404, new AlertsResource( p, new AlertState( () -> dir.resolve( "t.json" ), new MovableClock() ), new SmartAlert.Sources( rows, x -> null, new Cubes() ), () -> S,
      () -> AlertState.Limits.DEFAULTS ).previewReply( body ).status );
    assertEquals( 400, res.previewReply( "{\"path\":\"/home/pat/Weekly.xboard\",\"alert\":{\"kind\":\"html\"}}" ).status );

    // the caller's own address: one plain address, or none
    assertEquals( 400, res.setMeReply( "{\"email\":\"a@example.com, b@example.com\"}" ).status );
    assertEquals( 400, res.setMeReply( "{\"email\":\"<script>@x\"}" ).status );
    assertEquals( 200, res.setMeReply( "{\"email\":\"pat@example.com\"}" ).status );
    JsonNode me = Json.MAPPER.valueToTree( res.meReply().body );
    assertEquals( "pat@example.com", me.path( "email" ).asText() );
    assertEquals( 2, me.path( "alerts" ).asInt() );
    assertEquals( 20, me.path( "maxAlerts" ).asInt() );
    assertTrue( me.path( "widgets" ).isMissingNode() );
    assertEquals( "[\"w1\"]", Json.MAPPER.valueToTree( res.meReply( "/home/pat/Weekly.xboard" ).body ).path( "widgets" ).toString() );
    p.user = null;
    assertEquals( 401, res.meReply().status );
  }
}
