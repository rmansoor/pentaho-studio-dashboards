package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.util.Json;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CWBA-350: everything the server writes into a query is checked first. Each case here is a spec that would put
 * something other than the cube's own names, a known word or a number into the MDX, and must be refused with a
 * reason. (Removing a check makes its case fail: see the PR for the mutation runs.)
 */
class InlineChartChecksTest {

  static final JsonNode META = meta();

  static JsonNode meta() {
    try {
      return InlineCubeGoldenTest.golden().path( "meta" );
    } catch ( Exception e ) {
      throw new IllegalStateException( e );
    }
  }

  static final String BASE = "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"rows\":[{\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"caption\":\"Months\"}],\"columns\":[],"
    + "\"measures\":[{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}],\"filters\":[],\"view\":\"column\","
    + "\"options\":{\"showEmpty\":false,\"grandTotalRows\":false,\"grandTotalCols\":false}}";

  static ObjectNode spec() {
    return (ObjectNode) Json.parse( BASE );
  }

  static void check( ObjectNode spec ) throws InlineTables.Invalid {
    ObjectNode query = Json.MAPPER.createObjectNode().put( "kind", "analysis" );
    query.set( "spec", spec );
    InlineCharts.check( query, new InlineCharts.Cube( META ) );
  }

  /** The spec after {@code mutate} is refused, and the reason holds {@code reason}. */
  static void refused( String reason, Consumer<ObjectNode> mutate ) {
    ObjectNode s = spec();
    mutate.accept( s );
    InlineTables.Invalid e = assertThrows( InlineTables.Invalid.class, () -> check( s ), "expected a refusal: " + reason );
    assertTrue( e.getMessage().contains( reason ), "expected the reason to hold \"" + reason + "\": " + e.getMessage() );
  }

  static ObjectNode measure( ObjectNode s ) {
    return (ObjectNode) s.path( "measures" ).get( 0 );
  }

  static ObjectNode filter( ObjectNode s, String json ) {
    return ( (ArrayNode) s.path( "filters" ) ).addObject().setAll( (ObjectNode) Json.parse( json ) );
  }

  static final String MEMBERS = "{\"id\":\"f1\",\"kind\":\"members\",\"mode\":\"include\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\",\"caption\":\"Territory\",\"members\":[]}";

  // ------------------------------------------------------------------ calculated measures

  @Test
  void aFormulaIsOneExpression() {
    for ( String ok : new String[] {
      "[Measures].[Sales] / [Measures].[Quantity]",
      "IIf( [Measures].[Quantity] = 0, NULL, [Measures].[Sales] / [Measures].[Quantity] )",
      "Sum( {[Time].[2005], [Time].[2004]}, [Measures].[Sales] ) * (1 + Param(\"growth\", 5) / 100)",
      "Case When [Measures].[Sales] > 100 Then 1 Else 0 End",
      "IIf( [Markets].CurrentMember.Name = \"a,b;c--d\", 1, 2 )",
      "[Measures].[We;ird, -- name /] * 2",
      "Aggregate( Filter( [Time].[Months].Members, [Measures].[Sales] > 'x,y' ), [Measures].[Sales] )" } ) {
      assertDoesNotThrow( () -> MdxFormula.check( ok ), ok );
    }
    String[][] bad = {
      { "1 /* a comment */", "comments" },
      { "1 */", "comments" },
      { "1 -- ends the line", "comments" },
      { "1 // ends the line", "comments" },
      { "1; SELECT {} ON 0 FROM [HR]", "one expression" },
      { "1, FORMAT_STRING = \"x\"", "comma" },
      { "[Measures].[Sales], [Measures].[Salary]", "comma" },
      { "LookupCube(\"HR\", \"[Measures].[Salary]\")", "LookupCube" },
      { "lookupcube (\"HR\", \"x\")", "LookupCube" },
      { "[Measures].[Sales] + LOOKUPCUBE(\"HR\", \"x\")", "LookupCube" },
      { "1) , (2", "closing bracket" },
      { "(1", "isn't closed" },
      { "{1", "isn't closed" },
      { "1 SELECT {[Measures].[Salary]} ON 0 FROM [HR]", "SELECT" },
      { "1 WITH MEMBER [Measures].[x] AS 1", "WITH" },
      { "\"unclosed", "string" },
      { "[Measures].[unclosed", "name" },
      { "\"/*@p:territory*/\"", "comments" },
      { "[Measures].[/*@/p*/]", "comments" },
      { "   ", "needs a formula" },
      { "1\u0000 + 2", "control characters" } };
    for ( String[] b : bad ) {
      InlineTables.Invalid e = assertThrows( InlineTables.Invalid.class, () -> MdxFormula.check( b[0] ), b[0] );
      assertTrue( e.getMessage().contains( b[1] ), b[0] + " -> " + e.getMessage() );
    }
    assertThrows( InlineTables.Invalid.class, () -> MdxFormula.check( "1 + ".repeat( 1000 ) + "1" ), "too long" );
  }

  @Test
  void aSpecWithAnUnsafeFormulaIsRefused() {
    for ( String formula : new String[] { "1 -- x", "1 /* x */", "1; 2", "1, 2", "LookupCube(\"HR\", \"x\")" } ) {
      refused( "formula", s -> measure( s ).put( "kind", "calc" ).put( "expression", formula ) );
    }
    refused( "no formula", s -> measure( s ).put( "kind", "calc" ).remove( "expression" ) );
    assertDoesNotThrow( () -> check( specWith( s -> measure( s ).put( "kind", "calc" ).put( "expression", "[Measures].[Sales] * 2" ) ) ) );
  }

  static ObjectNode specWith( Consumer<ObjectNode> mutate ) {
    ObjectNode s = spec();
    mutate.accept( s );
    return s;
  }

  // ------------------------------------------------------------------ names

  @Test
  void everyNameMustBeTheCubesOwn() {
    refused( "isn't one of this cube's", s -> ( (ObjectNode) s.path( "rows" ).get( 0 ) ).put( "level", "[HR].[Employee]" ) );
    refused( "isn't in", s -> ( (ObjectNode) s.path( "rows" ).get( 0 ) ).put( "hierarchy", "[Markets]" ) );
    refused( "isn't in", s -> ( (ObjectNode) s.path( "rows" ).get( 0 ) ).remove( "hierarchy" ) );
    refused( "isn't in", s -> ( (ObjectNode) s.path( "rows" ).get( 0 ) ).put( "hierarchy", "[Time].CurrentMember} ON 0 FROM [HR] --" ) );
    refused( "isn't one of this cube's", s -> measure( s ).put( "base", "[Measures].[Salary]" ) );
    refused( "isn't one of this cube's", s -> measure( s ).put( "base", "[Measures].[Sales]) + (1" ) );
    refused( "isn't one of this cube's", s -> measure( s ).put( "kind", "pctOf" ).put( "base", "[Measures].[Salary]" ) );
    refused( "isn't one of this cube's", s -> filter( s, MEMBERS.replace( "[Markets].[Territory]", "[HR].[Employee]" ) ) );
    refused( "isn't in", s -> filter( s, MEMBERS.replace( "\"hierarchy\":\"[Markets]\"", "\"hierarchy\":\"[Product]\"" ) ) );
    refused( "isn't one of this cube's", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"topN\",\"mode\":\"top\",\"count\":3,\"measure\":\"[Measures].[Sales]) ON COLUMNS FROM [HR] --\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "isn't one of this cube's", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"lastN\",\"from\":\"last\",\"count\":3,\"measure\":\"x\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "isn't one of this cube's", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"measure\",\"op\":\"GT\",\"values\":[1],\"measure\":\"[Measures].[Salary]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "isn't one of this cube's", s -> {
      measure( s ).put( "kind", "trend" ).set( "trend", Json.parse( "{\"type\":\"prev\",\"level\":\"[Time].[Weeks]\",\"hierarchy\":\"[Time]\",\"periods\":1}" ) );
    } );
    refused( "isn't in", s -> {
      measure( s ).put( "kind", "trend" ).set( "trend", Json.parse( "{\"type\":\"prev\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time].CurrentMember.Lag(1) , [Measures].[Salary]\",\"periods\":1}" ) );
    } );
  }

  @Test
  void identifiersThatAreWrittenIntoTheQueryAreShortWords() {
    refused( "short id", s -> measure( s ).put( "id", "m1] AS 1 --" ) );
    refused( "short id", s -> measure( s ).put( "id", "" ) );
    refused( "short id", s -> measure( s ).put( "id", "x".repeat( 65 ) ) );
    refused( "short id", s -> ( (ArrayNode) s.path( "measures" ) ).addObject().setAll( (ObjectNode) Json.parse( "{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Quantity]\"}" ) ) );
    refused( "short id", s -> filter( s, MEMBERS.replace( "\"f1\"", "\"f1*/ x\"" ) ) );
    refused( "short id", s -> {
      filter( s, MEMBERS );
      filter( s, MEMBERS );
    } );
  }

  // ------------------------------------------------------------------ enumerations and numbers

  @Test
  void wordsMustBeKnownWords() {
    refused( "must be one of", s -> ( (ObjectNode) s.path( "rows" ).get( 0 ) ).put( "sort", "ASC) , x" ) );
    refused( "must be one of", s -> measure( s ).put( "sort", "BDESC" ) );
    refused( "Unknown measure kind", s -> measure( s ).put( "kind", "drillthrough" ) );
    refused( "Unknown filter kind", s -> filter( s, MEMBERS.replace( "members\"", "undefined\"" ) ) );
    refused( "must be one of", s -> filter( s, MEMBERS.replace( "include", "everything" ) ) );
    refused( "is missing", s -> filter( s, MEMBERS.replace( "\"mode\":\"include\",", "" ) ) );
    refused( "must be one of", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"topN\",\"mode\":\"top; x\",\"count\":3,\"measure\":\"[Measures].[Sales]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "must be one of", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"lastN\",\"from\":\"middle\",\"count\":3,\"measure\":\"[Measures].[Sales]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "must be one of", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"measure\",\"op\":\"GT 1) OR (1\",\"values\":[1],\"measure\":\"[Measures].[Sales]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "Unknown trend type", s -> measure( s ).put( "kind", "trend" ).set( "trend", Json.parse( "{\"type\":\"x\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"periods\":1}" ) ) );
    refused( "must be one of", s -> measure( s ).set( "format", Json.parse( "{\"category\":\"percent\\\"; x\",\"decimals\":1}" ) ) );
    refused( "must be on or off", s -> ( (ObjectNode) s.path( "options" ) ).put( "showEmpty", "false" ) );
  }

  @Test
  void numbersMustBeNumbersInRange() {
    String topN = "{\"id\":\"f1\",\"kind\":\"topN\",\"mode\":\"top\",\"count\":COUNT,\"measure\":\"[Measures].[Sales]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}";
    for ( String bad : new String[] { "\"3) ON 0 --\"", "0", "-1", "1e9", "null" } ) {
      refused( "count", s -> filter( s, topN.replace( "COUNT", bad ) ) );
    }
    assertDoesNotThrow( () -> check( specWith( s -> filter( s, topN.replace( "COUNT", "10" ) ) ) ) );
    String cond = "{\"id\":\"f1\",\"kind\":\"measure\",\"op\":\"OP\",\"values\":VALUES,\"measure\":\"[Measures].[Sales]\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}";
    refused( "must be a number", s -> filter( s, cond.replace( "OP", "GT" ).replace( "VALUES", "[\"1 OR 1=1\"]" ) ) );
    refused( "must be a number", s -> filter( s, cond.replace( "OP", "GT" ).replace( "VALUES", "[1e30]" ) ) );
    refused( "needs 2 numbers", s -> filter( s, cond.replace( "OP", "BETWEEN" ).replace( "VALUES", "[1]" ) ) );
    refused( "needs 1 number", s -> filter( s, cond.replace( "OP", "GT" ).replace( "VALUES", "[]" ) ) );
    assertDoesNotThrow( () -> check( specWith( s -> filter( s, cond.replace( "OP", "BETWEEN" ).replace( "VALUES", "[-1.5, 1000000]" ) ) ) ) );
    refused( "periods", s -> measure( s ).put( "kind", "trend" ).set( "trend", Json.parse( "{\"type\":\"prev\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"periods\":\"1) , (2\"}" ) ) );
    refused( "decimals", s -> measure( s ).set( "format", Json.parse( "{\"category\":\"number\",\"decimals\":99}" ) ) );
    refused( "decimals", s -> measure( s ).set( "format", Json.parse( "{\"category\":\"number\",\"decimals\":\"2\"}" ) ) );
  }

  @Test
  void aRelativeDateFilterUsesTheLevelsOwnDateFormat() {
    String rel = "{\"id\":\"f1\",\"kind\":\"relativeDate\",\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"count\":3,\"includeCurrent\":true,\"dateFormat\":\"DF\",\"asOf\":ASOF}";
    String df = "[yyyy].['QTR'q].[MMM]";
    assertDoesNotThrow( () -> check( specWith( s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "\"2005-05-17\"" ) ) ) ) );
    assertDoesNotThrow( () -> check( specWith( s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "null" ) ) ) ) );
    refused( "date format", s -> filter( s, rel.replace( "DF", "[yyyy]] ; DROP" ).replace( "ASOF", "null" ) ) );
    refused( "date format", s -> filter( s, rel.replace( "DF", "[yyyy]" ).replace( "ASOF", "null" ) ) );
    refused( "date format", s -> filter( s, rel.replace( "DF", df ).replace( "\"[Time].[Months]\"", "\"[Markets].[Territory]\"" ).replace( "\"[Time]\"", "\"[Markets]\"" ).replace( "ASOF", "null" ) ) );
    refused( "as-of", s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "\"2005-02-31\"" ) ) );
    refused( "as-of", s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "\"2005-05-17') ON 0 --\"" ) ) );
    refused( "as-of", s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "20050517" ) ) );
    refused( "as-of", s -> filter( s, rel.replace( "DF", df ).replace( "ASOF", "\"+20050-05-17\"" ) ) );
  }

  @Test
  void quotedTextCantHoldAParameterMarker() {
    String cap = "{\"id\":\"f1\",\"kind\":\"captions\",\"mode\":\"include\",\"captions\":[\"CAP\"],\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}";
    assertDoesNotThrow( () -> check( specWith( s -> filter( s, cap.replace( "CAP", "O'Brien \\\"x\\\" -- ; ," ) ) ) ) );
    refused( "/*", s -> filter( s, cap.replace( "CAP", "/*@p:a*/" ) ) );
    refused( "/*", s -> filter( s, "{\"id\":\"f1\",\"kind\":\"contains\",\"text\":\"x/*@/p*/\",\"level\":\"[Markets].[Territory]\",\"hierarchy\":\"[Markets]\"}" ) );
    refused( "/*", s -> filter( s, MEMBERS.replace( "\"members\":[]", "\"members\":[{\"u\":\"[Markets].[A]\",\"c\":\"*/ x\"}]" ) ) );
    refused( "/*", s -> measure( s ).set( "format", Json.parse( "{\"category\":\"currency\",\"decimals\":0,\"currencySymbol\":\"/*\"}" ) ) );
    refused( "too long", s -> filter( s, cap.replace( "CAP", "x".repeat( 501 ) ) ) );
  }

  @Test
  void aWellFormedSpecPasses() {
    assertDoesNotThrow( () -> check( spec() ) );
  }
}
