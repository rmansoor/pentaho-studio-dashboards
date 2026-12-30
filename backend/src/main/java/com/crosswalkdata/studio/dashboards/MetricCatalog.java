/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.mdx.MdxFormula;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The certified metrics catalog (CWBA-160): governed cube measures that dashboards share. A metric is a formula on one
 * cube, with a name, a number format and a description, and is either a draft or certified.
 *
 * <p>Widgets keep only the metric's id. The formula is put in when the widget runs, in the browser and on the server
 * ({@link #resolve}), so a change to a metric reaches every widget that uses it. Values always come from MDX run as the
 * reader (or a schedule's owner), so Mondrian roles and row security apply as for any calculated measure; the formula
 * passes the same check as one ({@link MdxFormula}).</p>
 *
 * <p>Since CWBA-804 a metric may instead be on a report model ({@code "kind": "model"}, a {@code domain} and
 * {@code model}): a formula over named, aggregated inputs ({@code ([revenue] - [cost]) / [revenue]}, each input a
 * model column and an aggregation), worked out per result row after the query aggregates. The inputs are queried as
 * the reader, so the model's row and column security apply; the formula is a pure function checked and worked out by
 * Studio Reporting ({@code xtable.formula}). Both kinds share this file, its caps and its rules.</p>
 *
 * <p>The catalog is one JSON file, {@code pentaho-solutions/system/studio-dashboards-metrics/catalog.json}: outside the
 * repository, so users can't write it except through the endpoints, written atomically, and capped.</p>
 */
final class MetricCatalog {
  static final String FILE = "system/studio-dashboards-metrics/catalog.json";

  /** Caps on what users can write. */
  static final int MAX_METRICS = 500;
  static final int MAX_PER_OWNER = 50;
  static final int WRITES_PER_DAY = 20;
  static final int MAX_NAME = 80;
  static final int MAX_DESCRIPTION = 1000;
  static final int MAX_NOTE = 500;
  static final int MAX_SOURCE = 200;
  /** A model metric's formula and inputs (CWBA-804); the formula engine has the same caps. */
  static final int MAX_MODEL_FORMULA = 1000;
  static final int MAX_INPUTS = 10;
  static final Pattern INPUT_NAME = Pattern.compile( "[A-Za-z_][A-Za-z0-9_]{0,39}" );

  static final Set<String> CATEGORIES = Set.of( "default", "number", "currency", "percent" );
  static final Set<String> SCALES = Set.of( "none", "K", "M", "B" );
  private static final Pattern CONTROL = Pattern.compile( "\\p{Cntrl}" );

  /** What went wrong, with the HTTP status to answer. */
  static final class Refused extends Exception {
    final int status;

    Refused( int status, String message ) {
      super( message );
      this.status = status;
    }
  }

  /** Who is asking. */
  static final class Caller {
    final String name;
    final boolean admin;
    final boolean certifier;
    final boolean canCreate;

    Caller( String name, boolean admin, boolean certifier, boolean canCreate ) {
      this.name = name;
      this.admin = admin;
      this.certifier = certifier || admin;
      this.canCreate = canCreate;
    }
  }

  private static volatile MetricCatalog server;

  /** The server's catalog. */
  static MetricCatalog server() {
    MetricCatalog c = server;
    if ( c == null ) {
      synchronized ( MetricCatalog.class ) {
        c = server;
        if ( c == null ) {
          c = new MetricCatalog( () -> Paths.get( PentahoSystem.getApplicationContext().getSolutionPath( FILE ) ), Clock.systemUTC() );
          server = c;
        }
      }
    }
    return c;
  }

  private final Supplier<Path> file;
  private final Clock clock;
  /** Writes per user and day (UTC); kept in memory, so a restart starts the count again. */
  private final Map<String, Integer> writes = new HashMap<>();

  MetricCatalog( Supplier<Path> file, Clock clock ) {
    this.file = file;
    this.clock = clock;
  }

  // ---- reading ----

  /** Every metric, as stored. */
  synchronized List<ObjectNode> all() throws IOException {
    Path f = file.get();
    List<ObjectNode> out = new ArrayList<>();
    if ( !Files.exists( f ) ) {
      return out;
    }
    JsonNode in = Json.MAPPER.readTree( Files.readString( f, StandardCharsets.UTF_8 ) );
    for ( JsonNode m : in.path( "metrics" ) ) {
      if ( m.isObject() ) {
        out.add( (ObjectNode) m );
      }
    }
    return out;
  }

  synchronized ObjectNode find( String id ) throws IOException {
    for ( ObjectNode m : all() ) {
      if ( Json.text( m, "id", "" ).equals( id ) ) {
        return m;
      }
    }
    return null;
  }

  /** A metric on a report model (CWBA-804); otherwise on a cube. */
  static boolean onModel( JsonNode m ) {
    return "model".equals( Json.text( m, "kind", "" ) );
  }

  /** The source a metric is on, as one key: its cube, or its model. */
  static String sourceKey( JsonNode m ) {
    return onModel( m ) ? "model\n" + Json.text( m, "domain", "" ) + "\n" + Json.text( m, "model", "" )
      : "cube\n" + Json.text( m, "catalog", "" ) + "\n" + Json.text( m, "cube", "" );
  }

  static boolean certified( JsonNode m ) {
    return "certified".equals( Json.text( m, "state", "" ) );
  }

  static boolean owns( Caller c, JsonNode m ) {
    return c.name != null && c.name.equals( Json.text( m, "owner", "" ) );
  }

  static boolean canEdit( Caller c, JsonNode m ) {
    return c.certifier || ( owns( c, m ) && !certified( m ) );
  }

  static boolean canDelete( Caller c, JsonNode m ) {
    return certified( m ) ? c.certifier || c.admin : c.certifier || c.admin || owns( c, m );
  }

  /** A metric as the list shows it to this caller. */
  static ObjectNode view( Caller c, ObjectNode m ) {
    ObjectNode v = m.deepCopy();
    v.put( "canEdit", canEdit( c, m ) );
    v.put( "canDelete", canDelete( c, m ) );
    return v;
  }

  // ---- writing ----

  /** A new draft. The caller has checked the cube can be read by the caller and the formula runs. */
  synchronized ObjectNode create( Caller c, JsonNode in ) throws Refused, IOException {
    if ( !c.canCreate && !c.certifier ) {
      throw new Refused( 403, "You need permission to create content to add a metric." );
    }
    boolean model = onModel( in );
    String first = source( in, model ? "domain" : "catalog" );
    String second = source( in, model ? "model" : "cube" );
    List<ObjectNode> all = all();
    if ( all.size() >= MAX_METRICS ) {
      throw new Refused( 409, "The catalog holds " + MAX_METRICS + " metrics, its most. Delete one first." );
    }
    if ( all.stream().filter( m -> owns( c, m ) ).count() >= MAX_PER_OWNER ) {
      throw new Refused( 409, "You own " + MAX_PER_OWNER + " metrics, the most one person can. Delete one first." );
    }
    ObjectNode m = Json.MAPPER.createObjectNode();
    m.put( "id", "m-" + UUID.randomUUID().toString().replace( "-", "" ).substring( 0, 12 ) );
    if ( model ) {
      m.put( "kind", "model" ).put( "domain", first ).put( "model", second );
    } else {
      m.put( "catalog", first ).put( "cube", second );
    }
    fields( m, in, all );
    count( c );
    m.put( "owner", c.name ).put( "state", "draft" ).putNull( "certification" );
    stamp( m, c );
    all.add( m );
    save( all );
    return m;
  }

  /** Changes a metric's name, formula, format or description. {@code version} must be the one the caller read. */
  synchronized ObjectNode update( Caller c, String id, JsonNode in ) throws Refused, IOException {
    List<ObjectNode> all = all();
    ObjectNode m = existing( all, id );
    if ( !canEdit( c, m ) ) {
      throw new Refused( 403, certified( m ) ? "Only people who certify metrics can change a certified metric." : "Only the metric's owner can change this draft." );
    }
    fresh( m, in );
    fields( m, in, all );
    count( c );
    if ( certified( m ) ) {
      // a certifier changed it: the certification now stands for the new definition, given by them
      ObjectNode cert = Json.MAPPER.createObjectNode().put( "by", c.name ).put( "at", now() );
      String note = note( in );
      if ( !note.isEmpty() ) {
        cert.put( "note", note );
      }
      m.set( "certification", cert );
    }
    stamp( m, c );
    save( all );
    return m;
  }

  synchronized ObjectNode certify( Caller c, String id, JsonNode in ) throws Refused, IOException {
    if ( !c.certifier ) {
      throw new Refused( 403, "Only administrators or the certifying role can certify metrics." );
    }
    List<ObjectNode> all = all();
    ObjectNode m = existing( all, id );
    fresh( m, in );
    ObjectNode cert = Json.MAPPER.createObjectNode().put( "by", c.name ).put( "at", now() );
    String note = note( in );
    if ( !note.isEmpty() ) {
      cert.put( "note", note );
    }
    m.put( "state", "certified" ).set( "certification", cert );
    stamp( m, c );
    save( all );
    return m;
  }

  synchronized ObjectNode uncertify( Caller c, String id, JsonNode in ) throws Refused, IOException {
    if ( !c.certifier ) {
      throw new Refused( 403, "Only administrators or the certifying role can remove a certification." );
    }
    List<ObjectNode> all = all();
    ObjectNode m = existing( all, id );
    fresh( m, in );
    m.put( "state", "draft" ).putNull( "certification" );
    stamp( m, c );
    save( all );
    return m;
  }

  synchronized ObjectNode delete( Caller c, String id ) throws Refused, IOException {
    List<ObjectNode> all = all();
    ObjectNode m = existing( all, id );
    if ( !canDelete( c, m ) ) {
      throw new Refused( 403, certified( m ) ? "Only people who certify metrics can delete a certified metric." : "Only the metric's owner can delete this draft." );
    }
    all.remove( m );
    save( all );
    return m;
  }

  // ---- run time ----

  /**
   * Puts each referenced metric's current formula into an analysis spec, in place: a measure with {@code metric} becomes
   * a calculated measure with that metric's formula (and its format, when the widget sets none). A metric that is gone,
   * or belongs to another cube, makes the widget refuse to run: it never runs an old copy.
   */
  void resolve( ObjectNode spec ) throws InvalidSpec {
    resolve( spec, ( cat, cube ) -> true );
  }

  /** As above; {@code readable} says whether the user the run is for can read a metric's cube. */
  void resolve( ObjectNode spec, java.util.function.BiPredicate<String, String> readable ) throws InvalidSpec {
    JsonNode measures = spec.path( "measures" );
    boolean any = false;
    for ( JsonNode m : measures ) {
      any |= !Json.text( m, "metric", "" ).isEmpty();
    }
    if ( !any ) {
      return;
    }
    List<ObjectNode> all;
    try {
      all = all();
    } catch ( IOException e ) {
      throw new InvalidSpec( "The metrics catalog couldn't be read." );
    }
    String catalog = Json.text( spec, "catalog", "" );
    String cube = Json.text( spec, "cube", "" );
    for ( JsonNode mn : measures ) {
      String id = Json.text( mn, "metric", "" );
      if ( id.isEmpty() || !mn.isObject() ) {
        continue;
      }
      ObjectNode metric = all.stream().filter( x -> id.equals( Json.text( x, "id", "" ) ) ).findFirst().orElse( null );
      if ( metric == null || !catalog.equals( Json.text( metric, "catalog", "" ) ) || !cube.equals( Json.text( metric, "cube", "" ) )
        || !readable.test( catalog, cube ) ) {
        throw new InvalidSpec( "A metric this widget uses isn't available." );
      }
      ObjectNode m = (ObjectNode) mn;
      m.put( "kind", "calc" ).put( "expression", Json.text( metric, "formula", "" ) );
      if ( !m.path( "format" ).isObject() && metric.path( "format" ).isObject() ) {
        m.set( "format", metric.path( "format" ).deepCopy() );
      }
    }
  }

  /**
   * As {@link #resolve} for a chart on a report model (CWBA-804): each measure with {@code metric} gets that metric's
   * current {@code formula} and {@code inputs} (and its name as caption, its format when the widget sets none). A
   * metric that is gone, on a cube or on another model makes the widget refuse to run.
   */
  void resolveModel( ObjectNode spec ) throws InvalidSpec {
    JsonNode measures = spec.path( "measures" );
    boolean any = false;
    for ( JsonNode m : measures ) {
      any |= !Json.text( m, "metric", "" ).isEmpty();
    }
    if ( !any ) {
      return;
    }
    List<ObjectNode> all;
    try {
      all = all();
    } catch ( IOException e ) {
      throw new InvalidSpec( "The metrics catalog couldn't be read." );
    }
    String domain = Json.text( spec.path( "source" ), "domain", "" );
    String model = Json.text( spec.path( "source" ), "model", "" );
    for ( JsonNode mn : measures ) {
      String id = Json.text( mn, "metric", "" );
      if ( id.isEmpty() || !mn.isObject() ) {
        continue;
      }
      ObjectNode metric = all.stream().filter( x -> id.equals( Json.text( x, "id", "" ) ) ).findFirst().orElse( null );
      if ( metric == null || !onModel( metric ) || !domain.equals( Json.text( metric, "domain", "" ) ) || !model.equals( Json.text( metric, "model", "" ) ) ) {
        throw new InvalidSpec( "A metric this widget uses isn't available." );
      }
      ObjectNode m = (ObjectNode) mn;
      m.put( "formula", Json.text( metric, "formula", "" ) );
      m.set( "inputs", metric.path( "inputs" ).deepCopy() );
      if ( Json.text( m, "caption", "" ).isEmpty() ) {
        m.put( "caption", Json.text( metric, "name", "" ) );
      }
      if ( !m.path( "format" ).isObject() && metric.path( "format" ).isObject() ) {
        m.set( "format", metric.path( "format" ).deepCopy() );
      }
    }
  }

  // ---- checks ----

  private static String source( JsonNode in, String field ) throws Refused {
    String v = Json.text( in, field, "" ).trim();
    if ( v.isEmpty() || v.length() > MAX_SOURCE || CONTROL.matcher( v ).find() ) {
      throw new Refused( 400, "A metric needs a " + field + "." );
    }
    return v;
  }

  private static String note( JsonNode in ) throws Refused {
    String note = Json.text( in, "note", "" ).trim();
    if ( note.length() > MAX_NOTE ) {
      throw new Refused( 400, "A certification note has at most " + MAX_NOTE + " characters." );
    }
    return CONTROL.matcher( note ).replaceAll( " " );
  }

  /** As below, for a metric of the kind {@code in} names (a new one) or of {@code stored}'s kind (a change). */
  static void precheck( JsonNode in ) throws Refused {
    precheck( in, onModel( in ) );
  }

  /** The checks on what a user sends that need nothing stored: run before anything is tried on the source. */
  static void precheck( JsonNode in, boolean model ) throws Refused {
    String name = Json.text( in, "name", "" ).trim();
    if ( name.isEmpty() || name.length() > MAX_NAME || CONTROL.matcher( name ).find() ) {
      throw new Refused( 400, "A metric needs a name of 1 to " + MAX_NAME + " characters." );
    }
    if ( model ) {
      String formula = Json.text( in, "formula", "" ).trim();
      if ( formula.isEmpty() || formula.length() > MAX_MODEL_FORMULA ) {
        throw new Refused( 400, "A metric on a model needs a formula of 1 to " + MAX_MODEL_FORMULA + " characters." );
      }
      inputs( in );
    } else {
      try {
        MdxFormula.check( Json.text( in, "formula", "" ).trim() );
      } catch ( InvalidSpec e ) {
        throw new Refused( 400, e.getMessage() );
      }
    }
    if ( Json.text( in, "description", "" ).trim().length() > MAX_DESCRIPTION ) {
      throw new Refused( 400, "A description has at most " + MAX_DESCRIPTION + " characters." );
    }
    if ( in.path( "format" ).isObject() ) {
      format( in.path( "format" ) );
    }
    note( in );
  }

  /**
   * A model metric's inputs (CWBA-804): one to {@link #MAX_INPUTS}, each a unique name the formula uses as
   * {@code [name]}, a model column and one of the chart aggregations. Which columns exist, for whom, is checked
   * against the model as the caller reads it, before saving and on every run.
   */
  static ArrayNode inputs( JsonNode in ) throws Refused {
    JsonNode list = in.path( "inputs" );
    if ( !list.isArray() || list.isEmpty() || list.size() > MAX_INPUTS ) {
      throw new Refused( 400, "A metric on a model has 1 to " + MAX_INPUTS + " inputs." );
    }
    ArrayNode out = Json.MAPPER.createArrayNode();
    Set<String> names = new java.util.HashSet<>();
    for ( JsonNode i : list ) {
      String name = Json.text( i, "name", "" );
      String column = Json.text( i, "column", "" );
      String agg = Json.text( i, "agg", "" );
      if ( !INPUT_NAME.matcher( name ).matches() ) {
        throw new Refused( 400, "An input's name is a letter or _ followed by up to 39 letters, digits or _." );
      }
      if ( !names.add( name ) ) {
        throw new Refused( 400, "The input " + name + " is named twice." );
      }
      if ( column.isEmpty() || column.length() > MAX_SOURCE || CONTROL.matcher( column ).find() ) {
        throw new Refused( 400, "The input " + name + " needs a column." );
      }
      if ( !InlineModelCharts.MEASURE_AGGREGATIONS.contains( agg ) ) {
        throw new Refused( 400, "The input " + name + " needs an aggregation: sum, average, count, count distinct, minimum or maximum." );
      }
      out.addObject().put( "name", name ).put( "column", column ).put( "agg", agg );
    }
    return out;
  }

  /** Checks and copies name, formula, format and description (and a model metric's inputs). */
  private static void fields( ObjectNode m, JsonNode in, List<ObjectNode> all ) throws Refused {
    boolean model = onModel( m );
    precheck( in, model );
    String name = Json.text( in, "name", "" ).trim();
    String key = name.toLowerCase( Locale.ROOT );
    String id = Json.text( m, "id", "" );
    String source = sourceKey( m );
    for ( ObjectNode o : all ) {
      if ( !id.equals( Json.text( o, "id", "" ) ) && sourceKey( o ).equals( source ) && Json.text( o, "name", "" ).toLowerCase( Locale.ROOT ).equals( key ) ) {
        throw new Refused( 409, ( model ? "This model" : "This cube" ) + " already has a metric named " + name + "." );
      }
    }
    if ( model ) {
      m.set( "inputs", inputs( in ) );
    }
    String formula = Json.text( in, "formula", "" ).trim();
    String description = Json.text( in, "description", "" ).trim();
    m.put( "name", name ).put( "formula", formula ).put( "description", description );
    JsonNode f = in.path( "format" );
    if ( f.isObject() ) {
      m.set( "format", format( f ) );
    } else {
      m.remove( "format" );
    }
  }

  private static ObjectNode format( JsonNode f ) throws Refused {
    String category = Json.text( f, "category", "default" );
    int decimals = f.path( "decimals" ).asInt( -1 );
    if ( !CATEGORIES.contains( category ) || !f.path( "decimals" ).isInt() || decimals < 0 || decimals > 10 ) {
      throw new Refused( 400, "A number format has a known category and 0 to 10 decimals." );
    }
    ObjectNode out = Json.MAPPER.createObjectNode().put( "category", category ).put( "decimals", decimals );
    String symbol = Json.text( f, "currencySymbol", "" );
    if ( !symbol.isEmpty() ) {
      if ( symbol.length() > 5 || CONTROL.matcher( symbol ).find() ) {
        throw new Refused( 400, "A currency symbol has at most 5 characters." );
      }
      out.put( "currencySymbol", symbol );
    }
    String scale = Json.text( f, "scale", "" );
    if ( !scale.isEmpty() ) {
      if ( !SCALES.contains( scale ) ) {
        throw new Refused( 400, "A number format's scale is none, K, M or B." );
      }
      out.put( "scale", scale );
    }
    return out;
  }

  private static ObjectNode existing( List<ObjectNode> all, String id ) throws Refused {
    for ( ObjectNode m : all ) {
      if ( Json.text( m, "id", "" ).equals( id ) ) {
        return m;
      }
    }
    throw new Refused( 404, "There is no such metric." );
  }

  /** Refuses a write based on an older read ({@code version}): two people can't silently overwrite each other. */
  private static void fresh( JsonNode m, JsonNode in ) throws Refused {
    if ( !in.path( "version" ).canConvertToInt() || in.path( "version" ).asInt() != m.path( "version" ).asInt( 0 ) ) {
      throw new Refused( 409, "Someone changed this metric since you opened it. Reload it and try again." );
    }
  }

  private void count( Caller c ) throws Refused {
    String key = c.name + "|" + LocalDate.now( clock.withZone( ZoneOffset.UTC ) );
    int n = writes.getOrDefault( key, 0 );
    if ( n >= WRITES_PER_DAY ) {
      throw new Refused( 429, "You have changed metrics " + WRITES_PER_DAY + " times today, the most for a day." );
    }
    String today = key.substring( key.lastIndexOf( '|' ) );
    writes.keySet().removeIf( k -> !k.endsWith( today ) );
    writes.put( key, n + 1 );
  }

  private String now() {
    return Instant.now( clock ).toString();
  }

  /** Who changed it last and when, and the version a later write must name. */
  private void stamp( ObjectNode m, Caller c ) {
    m.put( "version", m.path( "version" ).asInt( 0 ) + 1 ).put( "updatedAt", now() ).put( "updatedBy", c.name );
  }

  private void save( List<ObjectNode> all ) throws IOException {
    ArrayNode arr = Json.MAPPER.createArrayNode();
    all.forEach( arr::add );
    Path f = file.get();
    Files.createDirectories( f.getParent() );
    Path tmp = Files.createTempFile( f.getParent(), "catalog", ".tmp" );
    try {
      Files.writeString( tmp, Json.MAPPER.createObjectNode().set( "metrics", arr ).toString(), StandardCharsets.UTF_8 );
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }
}
