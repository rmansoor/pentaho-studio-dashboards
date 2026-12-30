/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.render.StudioParams;
import org.pentaho.studio.render.TableData;
import org.pentaho.studio.util.Json;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Certified metrics on report models (CWBA-804): a formula over aggregated inputs, checked and run as the caller (or a
 * schedule's owner), with the same catalog, rules and 409s as cube metrics, and inputs that never leave the server.
 */
class ModelMetricsTest {
  @TempDir
  Path dir;

  static final String MARGIN = "([revenue] - [cost]) / [revenue]";
  /** Order lines: region, revenue, cost. */
  static final Object[][] ORDERS = { { "EMEA", 100.0, 60.0 }, { "EMEA", 100.0, 90.0 }, { "NA", 50.0, 25.0 } };

  MetricCatalog catalog() {
    return new MetricCatalog( () -> dir.resolve( "catalog.json" ), Clock.fixed( Instant.parse( "2026-12-23T10:00:00Z" ), ZoneOffset.UTC ) );
  }

  /** Who is signed in, and what the model hides from whom. */
  static final class World {
    String user = "suzy";
    boolean admin;
    String certifyRole;
    /** Users who can't read the model at all. */
    final Set<String> noModel = new HashSet<>();
    /** Users the model's column security hides COST from. */
    final Set<String> noCost = new HashSet<>();
    int checks;
    String formulaProblem;
  }

  /** The model as a user reads it: REGION, REVENUE, COST (unless hidden from them). */
  static JsonNode describe( World w ) throws PluginQueries.Failure {
    if ( w.noModel.contains( w.user ) ) {
      throw new PluginQueries.Failure( 403, "no access" );
    }
    return Json.parse( "{\"categories\":[{\"id\":\"c\",\"columns\":[{\"id\":\"REGION\",\"dataType\":\"STRING\"},{\"id\":\"REVENUE\",\"dataType\":\"NUMERIC\"}"
      + ( w.noCost.contains( w.user ) ? "" : ",{\"id\":\"COST\",\"dataType\":\"NUMERIC\"}" ) + "]}]}" );
  }

  /** A reporting plugin that groups ORDERS by REGION and sums whichever columns the body asks for, in order. */
  static final class Reports implements BuilderResource.Reports {
    final World w;
    final List<JsonNode> ran = new ArrayList<>();

    Reports( World w ) {
      this.w = w;
    }

    @Override
    public JsonNode describe( String domain, String model ) throws PluginQueries.Failure {
      return ModelMetricsTest.describe( w );
    }

    @Override
    public JsonNode run( JsonNode body ) {
      ran.add( body );
      Map<String, double[]> groups = new LinkedHashMap<>();
      for ( Object[] o : ORDERS ) {
        double[] g = groups.computeIfAbsent( (String) o[0], k -> new double[ 2 ] );
        g[0] += (Double) o[1];
        g[1] += (Double) o[2];
      }
      ObjectNode out = Json.MAPPER.createObjectNode();
      ArrayNode rows = out.putArray( "rows" );
      groups.forEach( ( region, g ) -> {
        ArrayNode r = rows.addArray();
        for ( JsonNode c : body.path( "columns" ) ) {
          String col = Json.text( c, "column", "" );
          if ( "REGION".equals( col ) ) {
            r.add( region );
          } else {
            r.add( "REVENUE".equals( col ) ? g[0] : g[1] );
          }
        }
      } );
      return out;
    }
  }

  /** Works out ([revenue] - [cost]) / [revenue], as Studio Reporting would. */
  static final InlineModelCharts.Formulas FORMULAS = ( formula, inputs, rows ) -> {
    assertEquals( MARGIN, formula );
    int rev = inputs.indexOf( "revenue" );
    int cost = inputs.indexOf( "cost" );
    List<Double> out = new ArrayList<>();
    for ( List<Object> r : rows ) {
      Double a = (Double) r.get( rev );
      Double b = (Double) r.get( cost );
      out.add( a == null || b == null || a == 0 ? null : ( a - b ) / a );
    }
    return out;
  };

  static MetricsResource resource( MetricCatalog cat, World w ) {
    LoadTimeQueries.Store store = new LoadTimeQueries.Store() {
      String json;

      @Override
      public String read() {
        return w.certifyRole == null ? null : "{\"certifyRole\":\"" + w.certifyRole + "\"}";
      }

      @Override
      public void write( String j ) {
        json = j;
      }
    };
    MetricsResource.Models models = new MetricsResource.Models() {
      @Override
      public boolean readable( String domain, String model ) {
        return !w.noModel.contains( w.user );
      }

      @Override
      public Map<String, JsonNode> columns( String domain, String model ) throws PluginQueries.Failure {
        return InlineTables.columns( describe( w ) );
      }

      @Override
      public String formulaProblem( String formula, List<String> inputs ) {
        return w.formulaProblem;
      }

      @Override
      public void check( String domain, String model, JsonNode inputs, String formula, int seconds ) {
        w.checks++;
      }
    };
    return new MetricsResource( cat, store, () -> new MetricsResource.Identity() {
      final String name = w.user;

      @Override
      public String name() {
        return name;
      }

      @Override
      public Set<String> roles() {
        return Set.of( "Authenticated" );
      }
    }, () -> w.admin, () -> true, null, models );
  }

  static String metric( String name ) {
    return "{\"kind\":\"model\",\"domain\":\"orders.xmi\",\"model\":\"Orders\",\"name\":\"" + name + "\",\"formula\":\"" + MARGIN + "\","
      + "\"inputs\":[{\"name\":\"revenue\",\"column\":\"REVENUE\",\"agg\":\"SUM\"},{\"name\":\"cost\",\"column\":\"COST\",\"agg\":\"SUM\"}],"
      + "\"format\":{\"category\":\"percent\",\"decimals\":1},\"description\":\"Gross margin\"}";
  }

  static JsonNode body( LoadTimeQueryResource.Reply r ) {
    return Json.MAPPER.valueToTree( r.body );
  }

  /** A model chart by region with the metric, and whatever else the widget carries. */
  static String chart( String id, String extra ) {
    return "{\"query\":{\"kind\":\"chart\",\"spec\":{\"version\":1,\"kind\":\"modelChart\",\"title\":\"Margin\",\"source\":{\"domain\":\"orders.xmi\",\"model\":\"Orders\"},"
      + "\"dimensions\":[{\"column\":\"REGION\"}],\"measures\":[{\"metric\":\"" + id + "\",\"column\":\"metric:" + id + "\",\"agg\":\"METRIC\"" + extra + "}],"
      + "\"filters\":[],\"view\":\"bar\"}}}";
  }

  String created( MetricCatalog cat, World w ) {
    LoadTimeQueryResource.Reply r = resource( cat, w ).createReply( metric( "Margin" ) );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    return body( r ).path( "id" ).asText();
  }

  @Test
  void aModelMetricIsCheckedAsTheCallerAndSharesTheCatalogsRules() {
    MetricCatalog cat = catalog();
    World w = new World();
    MetricsResource res = resource( cat, w );
    LoadTimeQueryResource.Reply r = res.createReply( metric( "Margin" ) );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    JsonNode m = body( r );
    assertEquals( "model", m.path( "kind" ).asText() );
    assertEquals( "draft", m.path( "state" ).asText() );
    assertEquals( "ok", m.path( "check" ).asText() );
    assertEquals( 1, w.checks, "the inputs were queried and the formula worked out as the caller" );
    assertEquals( 2, m.path( "inputs" ).size() );

    // a draft is seen, marked as a draft, by anyone who can read the model, and changed only by its owner
    World other = new World();
    other.user = "tiffany";
    JsonNode list = body( resource( cat, other ).listReply( null, null, "orders.xmi", "Orders" ) );
    assertEquals( 1, list.path( "metrics" ).size() );
    assertEquals( "draft", list.path( "metrics" ).get( 0 ).path( "state" ).asText() );
    assertFalse( list.path( "metrics" ).get( 0 ).path( "canEdit" ).asBoolean() );
    String id = m.path( "id" ).asText();
    assertEquals( 403, resource( cat, other ).updateReply( id, "{\"version\":1,\"name\":\"x\",\"formula\":\"[a]\",\"inputs\":[{\"name\":\"a\",\"column\":\"REVENUE\",\"agg\":\"SUM\"}]}" ).status );
    // a cube's list doesn't carry model metrics
    assertEquals( 0, body( resource( cat, other ).listReply( "SteelWheels", "Sales", null, null ) ).path( "metrics" ).size() );

    // someone who can't read the model doesn't see it, can't act on it, can't add to it
    World outsider = new World();
    outsider.user = "joe";
    outsider.noModel.add( "joe" );
    assertEquals( 0, body( resource( cat, outsider ).listReply( null, null ) ).path( "metrics" ).size() );
    assertEquals( 404, resource( cat, outsider ).deleteReply( id ).status );
    assertEquals( 403, resource( cat, outsider ).createReply( metric( "Other" ) ).status );

    // names are unique per model (409), and a write based on an older read is refused (409)
    assertEquals( 409, res.createReply( metric( "MARGIN" ) ).status );
    String change = "{\"version\":1,\"name\":\"Margin\",\"formula\":\"" + MARGIN + "\",\"inputs\":[{\"name\":\"revenue\",\"column\":\"REVENUE\",\"agg\":\"SUM\"},"
      + "{\"name\":\"cost\",\"column\":\"COST\",\"agg\":\"SUM\"}]}";
    assertEquals( 200, res.updateReply( id, change ).status );
    assertEquals( 409, res.updateReply( id, change ).status, "version 1 is no longer current" );

    // certification: administrators (or the certifying role) only
    assertEquals( 403, res.certifyReply( id, "{\"version\":2}" ).status );
    World admin = new World();
    admin.user = "admin";
    admin.admin = true;
    assertEquals( 200, resource( cat, admin ).certifyReply( id, "{\"version\":2}" ).status );
    assertEquals( 403, res.updateReply( id, change.replace( "\"version\":1", "\"version\":3" ) ).status, "a certified metric is changed by certifiers only" );
  }

  @Test
  void anInputMustBeAColumnTheCallerCanSee() {
    World w = new World();
    w.noCost.add( "suzy" );
    LoadTimeQueryResource.Reply r = resource( catalog(), w ).createReply( metric( "Margin" ) );
    assertEquals( 400, r.status );
    assertTrue( String.valueOf( body( r ).path( "error" ).asText() ).contains( "can't see" ), String.valueOf( r.body ) );
    assertEquals( 0, w.checks, "nothing was queried" );
  }

  @Test
  void aFormulaStudioReportingRefusesIsntSaved() {
    World w = new World();
    w.formulaProblem = "ENV() can't be used in a metric";
    LoadTimeQueryResource.Reply r = resource( catalog(), w ).createReply( metric( "Margin" ) );
    assertEquals( 400, r.status );
    assertTrue( body( r ).path( "error" ).asText().contains( "ENV()" ) );
  }

  @Test
  void whatIsSentIsChecked() {
    MetricsResource res = resource( catalog(), new World() );
    assertEquals( 400, res.createReply( metric( "M" ).replace( "\"inputs\":[", "\"inputs\":[{\"name\":\"1bad\",\"column\":\"X\",\"agg\":\"SUM\"}," ) ).status );
    assertEquals( 400, res.createReply( metric( "M" ).replace( "\"agg\":\"SUM\"}]", "\"agg\":\"MEDIAN\"}]" ) ).status );
    assertEquals( 400, res.createReply( metric( "M" ).replace( MARGIN, "x".repeat( 1001 ) ) ).status );
    assertEquals( 400, res.createReply( metric( "M" ).replace( "\"name\":\"cost\"", "\"name\":\"revenue\"" ) ).status, "an input named twice" );
  }

  BuilderResource builder( World w, Reports reports, MetricCatalog cat ) {
    BuilderResource b = new BuilderResource( new WidgetAssistantTest.MemoryStore(), () -> false, () -> w.user, reports );
    b.metrics = () -> cat;
    b.formulas = FORMULAS;
    return b;
  }

  @Test
  void aChartWorksOutTheMetricAndItsInputsNeverLeaveTheServer() {
    MetricCatalog cat = catalog();
    World w = new World();
    String id = created( cat, w );
    Reports reports = new Reports( w );
    LoadTimeQueryResource.Reply r = builder( w, reports, cat ).runModelChart( chart( id, ",\"caption\":\"Margin\"" ) );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    JsonNode cs = body( r );
    // the query read the inputs, aggregated, as the reader
    JsonNode cols = reports.ran.get( 0 ).path( "columns" );
    assertEquals( 3, cols.size() );
    assertEquals( "REVENUE", cols.get( 1 ).path( "column" ).asText() );
    assertEquals( "SUM", cols.get( 1 ).path( "aggregation" ).asText() );
    // one column, the metric; one value per region: EMEA (200 - 150) / 200, NA (50 - 25) / 50
    assertEquals( 1, cs.path( "columns" ).size() );
    assertEquals( "Margin", cs.path( "columns" ).get( 0 ).get( 0 ).path( "c" ).asText() );
    assertEquals( 0.25, cs.path( "cells" ).get( 0 ).get( 0 ).get( 0 ).asDouble(), 1e-9 );
    assertEquals( 0.5, cs.path( "cells" ).get( 1 ).get( 0 ).get( 0 ).asDouble(), 1e-9 );
    for ( JsonNode row : cs.path( "cells" ) ) {
      assertEquals( 1, row.size(), "no input values in the answer" );
    }
    String text = cs.toString();
    assertFalse( text.contains( "200" ) || text.contains( "150" ) || text.contains( "COST" ) || text.contains( "REVENUE" ), text );
  }

  @Test
  void theCatalogsFormulaRunsNeverOneTheRequestCarries() {
    MetricCatalog cat = catalog();
    World w = new World();
    String id = created( cat, w );
    Reports reports = new Reports( w );
    // a request that brings its own formula and inputs (here: the raw cost) gets the catalog's instead
    LoadTimeQueryResource.Reply r = builder( w, reports, cat ).runModelChart( chart( id,
      ",\"formula\":\"[c]\",\"inputs\":[{\"name\":\"c\",\"column\":\"COST\",\"agg\":\"SUM\"}]" ) );
    assertEquals( 200, r.status, () -> String.valueOf( r.body ) );
    assertEquals( 0.25, body( r ).path( "cells" ).get( 0 ).get( 0 ).get( 0 ).asDouble(), 1e-9 );
    // a metric that is gone, or a measure that isn't in the catalog, refuses the widget
    assertEquals( 400, builder( w, reports, cat ).runModelChart( chart( "m-gone", "" ) ).status );
  }

  @Test
  void aReaderWhoCantSeeAnInputGetsNoValueFromIt() {
    MetricCatalog cat = catalog();
    World w = new World();
    String id = created( cat, w );
    // the model's column security now hides COST from suzy: the chart refuses, nothing is queried
    w.noCost.add( "suzy" );
    Reports reports = new Reports( w );
    LoadTimeQueryResource.Reply r = builder( w, reports, cat ).runModelChart( chart( id, "" ) );
    assertEquals( 400, r.status );
    assertTrue( body( r ).path( "error" ).asText().contains( "can't see" ) );
    assertTrue( reports.ran.isEmpty() );
  }

  @Test
  void aScheduledRunIsAsItsOwnerAndRefusesAnInputTheOwnerLacks() throws Exception {
    MetricCatalog cat = catalog();
    World w = new World();
    String id = created( cat, w );
    JsonNode widget = Json.parse( chart( id, "" ) );
    // as an owner who sees everything: the PDF table has the region and the metric, not the inputs
    TableData t = InlineWidgets.modelChart( widget, StudioParams.none(), new Reports( w ), () -> cat, FORMULAS );
    assertEquals( List.of( "REGION", "Margin" ), t.headers );
    assertEquals( 0.25, ((Number) t.rows.get( 0 ).raw.get( 1 )).doubleValue(), 1e-9 );
    // an owner the model hides COST from: refused, nothing queried
    w.user = "owner2";
    w.noCost.add( "owner2" );
    Reports reports = new Reports( w );
    InlineWidgets.Refused no = assertThrows( InlineWidgets.Refused.class,
      () -> InlineWidgets.modelChart( widget, StudioParams.none(), reports, () -> cat, FORMULAS ) );
    assertTrue( no.getMessage().contains( "can't see" ) );
    assertTrue( reports.ran.isEmpty() );
  }

  @Test
  void aChartIsntSortedByAMetricAndWithoutStudioReportingItSaysSo() {
    MetricCatalog cat = catalog();
    World w = new World();
    String id = created( cat, w );
    String sorted = chart( id, "" ).replace( "\"view\":\"bar\"", "\"view\":\"bar\",\"sort\":[{\"field\":\"metric:" + id + "|METRIC\",\"descending\":true}]" );
    assertEquals( 400, builder( w, new Reports( w ), cat ).runModelChart( sorted ).status );
    BuilderResource b = builder( w, new Reports( w ), cat );
    b.formulas = ( f, i, rows ) -> {
      throw new PluginQueries.Failure( 501, "No installed plugin answers xtable.formula.query" );
    };
    LoadTimeQueryResource.Reply r = b.runModelChart( chart( id, "" ) );
    assertEquals( 503, r.status );
    assertNull( body( r ).get( "cells" ) );
  }

  @Test
  void whereAModelMetricIsUsedCountsModelCharts() {
    java.util.Set<String> metrics = new java.util.HashSet<>();
    MetricUsage.boardRefs( Json.parse( "{\"widgets\":[" + chart( "m-1", "" ) + "]}" ), metrics, new java.util.HashSet<>() );
    assertEquals( Set.of( "m-1" ), metrics );
  }
}
