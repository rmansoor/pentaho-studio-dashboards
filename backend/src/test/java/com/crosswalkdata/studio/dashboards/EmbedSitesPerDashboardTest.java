/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.engine.core.solution.SimpleParameterProvider;
import org.pentaho.studio.util.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.HOST;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.NONCE;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.PATH;
import static com.crosswalkdata.studio.dashboards.EmbedResourceTest.SERVER;

/** CWBA-821: which of the server's embed sites may show which dashboard. Narrows only; refusals fail closed. */
class EmbedSitesPerDashboardTest {
  static final String INTRANET = "https://intranet.example.com";

  final AtomicLong now = new AtomicLong( 1_800_000_000_000L );
  EmbedResourceTest.Fake p;
  Path dir;
  EmbedDashboards sites;
  EmbedResource r;

  @BeforeEach
  void setUp() throws Exception {
    dir = Files.createTempDirectory( "embed-sites" );
    p = new EmbedResourceTest.Fake();
    p.origins.add( INTRANET );
    sites = new EmbedDashboards( () -> dir.resolve( EmbedDashboards.FILE ) );
    r = new EmbedResource( p, new EmbedState( now::get, EmbedState.Limits.DEFAULTS, () -> dir.resolve( EmbedState.REVOCATIONS ) ),
      new EmbedKeys( () -> dir.resolve( EmbedKeys.FILE ), now::get ), now::get, sites );
  }

  // ---- helpers

  EmbedResource.Reply save( String body ) {
    boolean was = p.admin;
    p.admin = true;
    try {
      return r.saveDashboardSitesReply( body );
    } finally {
      p.admin = was;
    }
  }

  void onlyIntranetForSales() {
    EmbedResource.Reply s = save( "{\"dashboards\":[{\"path\":\"" + PATH + "\",\"origins\":[\"" + INTRANET + "\"]}]}" );
    assertEquals( 200, s.status, s.text() );
  }

  String launch( String origin ) {
    EmbedResource.Reply page = r.authorizeReply( PATH, origin, NONCE );
    assertEquals( 200, page.status, page.text() );
    String html = page.text();
    int at = html.indexOf( "\"consent\":\"" ) + 11;
    EmbedResource.Reply reply = r.consentReply( "{\"consent\":\"" + html.substring( at, html.indexOf( '"', at ) ) + "\",\"allow\":true}" );
    assertEquals( 200, reply.status, reply.text() );
    return Json.parse( reply.text() ).path( "token" ).asText();
  }

  String view( String origin ) {
    EmbedResource.Reply s = r.sessionReply( launch( origin ), origin, SERVER, "same-origin" );
    assertEquals( 200, s.status, s.text() );
    return Json.parse( s.text() ).path( "token" ).asText();
  }

  // ---- narrowing

  @Test
  void withoutSettingsEveryServerSiteMayShowEveryDashboard() {
    assertEquals( List.of( HOST, INTRANET ), r.allowedFor( p.fileId ) );
    assertEquals( 200, r.dashboardReply( view( HOST ), HOST, SERVER, "same-origin" ).status );
  }

  @Test
  void aSiteTheDashboardDoesntListGetsNoToken() {
    onlyIntranetForSales();
    EmbedResource.Reply page = r.authorizeReply( PATH, HOST, NONCE );
    assertEquals( 403, page.status );
    assertTrue( page.text().contains( "may not show this dashboard" ) );
    assertEquals( 200, r.authorizeReply( PATH, INTRANET, NONCE ).status );
  }

  @Test
  void narrowingAfterTheTokenWasIssuedStopsItAtTheNextRequest() {
    String v = view( HOST );
    assertEquals( 200, r.dashboardReply( v, HOST, SERVER, "same-origin" ).status );
    onlyIntranetForSales();
    EmbedResourceTest.refused( r.dashboardReply( v, HOST, SERVER, "same-origin" ) );
    EmbedResourceTest.refused( r.refreshReply( v, HOST, SERVER, "same-origin" ) );
    assertEquals( 1, p.renders );
  }

  @Test
  void aConsentShownBeforeTheDashboardWasNarrowedCantBeAllowed() {
    EmbedResource.Reply page = r.authorizeReply( PATH, HOST, NONCE );
    String html = page.text();
    int at = html.indexOf( "\"consent\":\"" ) + 11;
    String consent = html.substring( at, html.indexOf( '"', at ) );
    onlyIntranetForSales();
    assertEquals( 403, r.consentReply( "{\"consent\":\"" + consent + "\",\"allow\":true}" ).status );
  }

  @Test
  void aRestrictedSiteShowsOnlyTheDashboardsThatNameIt() {
    assertEquals( 200, save( "{\"restricted\":[\"" + INTRANET + "\"]}" ).status );
    assertEquals( List.of( HOST ), r.allowedFor( p.fileId ) );
    assertEquals( 403, r.authorizeReply( PATH, INTRANET, NONCE ).status );
    assertEquals( 200, save( "{\"restricted\":[\"" + INTRANET + "\"],\"dashboards\":[{\"fileId\":\"id-1\",\"origins\":[\"" + INTRANET + "\"]}]}" ).status );
    assertEquals( List.of( INTRANET ), r.allowedFor( p.fileId ) );
    assertEquals( 200, r.authorizeReply( PATH, INTRANET, NONCE ).status );
    assertEquals( List.of( HOST ), r.allowedFor( "another-dashboard" ) );
  }

  @Test
  void anEmptyListMeansNoOtherSite() {
    assertEquals( 200, save( "{\"dashboards\":[{\"path\":\"" + PATH + "\",\"origins\":[]}]}" ).status );
    assertEquals( List.of(), r.allowedFor( p.fileId ) );
    assertEquals( 403, r.authorizeReply( PATH, HOST, NONCE ).status );
    assertEquals( 403, r.authorizeReply( PATH, INTRANET, NONCE ).status );
  }

  @Test
  void neverWiderThanTheServerList() throws Exception {
    // a save naming a site the server doesn't list is refused
    EmbedResource.Reply s = save( "{\"dashboards\":[{\"path\":\"" + PATH + "\",\"origins\":[\"https://other.example.org\"]}]}" );
    assertEquals( 400, s.status );
    assertTrue( s.text().contains( "isn't one of the server's embed sites" ), s.text() );
    assertEquals( 400, save( "{\"restricted\":[\"https://other.example.org\"]}" ).status );
    // and a file naming one (written by hand, or the server list shrank) allows only what the server lists now
    Files.writeString( dir.resolve( EmbedDashboards.FILE ),
      "{\"version\":1,\"dashboards\":{\"id-1\":{\"path\":\"" + PATH + "\",\"origins\":[\"https://other.example.org\",\"" + INTRANET + "\"]}}}" );
    assertEquals( List.of( INTRANET ), r.allowedFor( p.fileId ) );
    p.origins.remove( INTRANET );
    assertEquals( List.of(), r.allowedFor( p.fileId ) );
    assertEquals( 403, r.authorizeReply( PATH, "https://other.example.org", NONCE ).status );
  }

  @Test
  void nearMissesOfAnAllowedSiteAreRefused() {
    onlyIntranetForSales();
    for ( String o : List.of( "http://intranet.example.com", "https://intranet.example.com:8443", "https://www.intranet.example.com",
      "https://intranet.example.com.", "https://intranet.example.co", "https://intranet.example.com.evil.net", "https://portal.example.com" ) ) {
      assertEquals( 403, r.authorizeReply( PATH, o, NONCE ).status, o );
    }
    // the same origin written differently is the same site
    assertEquals( 200, r.authorizeReply( PATH, "HTTPS://Intranet.Example.com/", NONCE ).status );
    assertEquals( 200, r.authorizeReply( PATH, "https://intranet.example.com:443", NONCE ).status );
  }

  @Test
  void localhostAnd127AreDifferentSites() {
    p.origins.add( "http://localhost:5173" );
    p.origins.add( "http://127.0.0.1:5173" );
    assertEquals( 200, save( "{\"dashboards\":[{\"path\":\"" + PATH + "\",\"origins\":[\"http://localhost:5173\"]}]}" ).status );
    assertEquals( List.of( "http://localhost:5173" ), r.allowedFor( p.fileId ) );
  }

  @Test
  void aBrokenFileStopsEveryDashboardAndIsLeftAsItIs() throws Exception {
    Path f = dir.resolve( EmbedDashboards.FILE );
    for ( String bad : List.of( "{not json", "[]", "{\"version\":2}", "{\"restricted\":\"" + HOST + "\"}",
      "{\"dashboards\":{\"id-1\":{\"origins\":[\"*\"]}}}", "{\"dashboards\":{\"id-1\":[]}}" ) ) {
      Files.writeString( f, bad );
      Files.setLastModifiedTime( f, java.nio.file.attribute.FileTime.fromMillis( now.addAndGet( 1000 ) ) );
      assertEquals( List.of(), r.allowedFor( p.fileId ), bad );
      assertEquals( List.of(), r.allowedFor( "any-other" ), bad );
      assertEquals( 403, r.authorizeReply( PATH, HOST, NONCE ).status, bad );
      assertEquals( bad, Files.readString( f ) );
    }
    // the administrator is told plainly, not shown empty lists
    p.admin = true;
    JsonNode j = Json.parse( r.dashboardSitesReply().text() );
    assertTrue( j.path( "broken" ).asBoolean() );
    // saving new settings replaces it
    onlyIntranetForSales();
    assertFalse( Json.parse( r.dashboardSitesReply().text() ).path( "broken" ).asBoolean() );
  }

  @Test
  void theFileIsWrittenWholeForTheServerOnly() throws Exception {
    onlyIntranetForSales();
    Path f = dir.resolve( EmbedDashboards.FILE );
    assertEquals( "rw-------", PosixFilePermissions.toString( Files.getPosixFilePermissions( f ) ) );
    JsonNode n = Json.parse( Files.readString( f, StandardCharsets.UTF_8 ) );
    assertEquals( 1, n.path( "version" ).asInt() );
    assertEquals( PATH, n.at( "/dashboards/id-1/path" ).asText() );
    assertEquals( INTRANET, n.at( "/dashboards/id-1/origins/0" ).asText() );
    try ( var files = Files.list( dir ) ) {
      assertFalse( files.anyMatch( x -> x.getFileName().toString().endsWith( ".tmp" ) ), "no temporary file left" );
    }
  }

  // ---- the administrators' endpoints

  @Test
  void onlyAdministratorsSeeOrChangeTheSitesPerDashboard() {
    assertEquals( 403, r.dashboardSitesReply().status );
    assertEquals( 403, r.saveDashboardSitesReply( "{\"dashboards\":[]}" ).status );
    p.user = null;
    assertEquals( 403, r.dashboardSitesReply().status );
    assertTrue( Files.notExists( dir.resolve( EmbedDashboards.FILE ) ) );
  }

  @Test
  void aDashboardIsKeptByIdSoARenameKeepsItsList() {
    onlyIntranetForSales();
    p.admin = true;
    JsonNode row = Json.parse( r.dashboardSitesReply().text() ).path( "dashboards" ).path( 0 );
    assertEquals( "id-1", row.path( "fileId" ).asText() );
    assertTrue( row.path( "exists" ).asBoolean() );
    // the same file id under a new path: still narrowed (the token and the list both follow the id)
    assertEquals( List.of( INTRANET ), r.allowedFor( "id-1" ) );
    // a file id that's gone is shown as such
    p.fileId = "id-2";
    row = Json.parse( r.dashboardSitesReply().text() ).path( "dashboards" ).path( 0 );
    assertFalse( row.path( "exists" ).asBoolean() );
    assertEquals( PATH, row.path( "path" ).asText() );
  }

  @Test
  void aSaveNamingAMissingDashboardOrOneTwiceIsRefused() {
    assertEquals( 400, save( "{\"dashboards\":[{\"path\":\"/public/Nope.xboard\",\"origins\":[]}]}" ).status );
    assertEquals( 400, save( "{\"dashboards\":[{\"path\":\"" + PATH + "\",\"origins\":[]},{\"fileId\":\"id-1\",\"origins\":[]}]}" ).status );
    assertEquals( 400, save( "{\"dashboards\":{}}" ).status );
    assertEquals( 400, save( "not json" ).status );
    assertTrue( Files.notExists( dir.resolve( EmbedDashboards.FILE ) ) );
  }

  @Test
  void theStatusForADashboardSaysWhichSitesMayShowIt() {
    onlyIntranetForSales();
    JsonNode j = Json.parse( r.statusReply( PATH ).text() );
    assertEquals( List.of( INTRANET ), List.of( j.path( "origins" ).path( 0 ).asText() ) );
    assertEquals( 1, j.path( "origins" ).size() );
    assertEquals( 2, Json.parse( r.statusReply( null ).text() ).path( "origins" ).size() );
    // a dashboard the user can't read: nothing, and no sign whether it exists
    assertEquals( 0, Json.parse( r.statusReply( "/public/Secret.xboard" ).text() ).path( "origins" ).size() );
  }

  // ---- the signed-in view

  @Test
  void theSignedInViewMayBeFramedOnlyByTheSitesAllowedForItsDashboard() {
    onlyIntranetForSales();
    // the platform passes the viewed file as the "file" path parameter
    SimpleParameterProvider path = new SimpleParameterProvider();
    path.setParameter( "file", new RepositoryFile.Builder( "id-1", "Sales.xboard" ).path( PATH ).build() );
    String id = DashboardViewGenerator.fileId( path );
    assertEquals( "id-1", id );
    EmbedHostsTest.Response response = new EmbedHostsTest.Response();
    EmbedHosts.sendFrameAncestors( response, sites.read().allowed( id, p.origins ) );
    assertEquals( List.of( "Content-Security-Policy: frame-ancestors 'self' " + INTRANET ), response.headers );
    // no file, or a folder: no dashboard known, so this server only
    assertEquals( null, DashboardViewGenerator.fileId( new SimpleParameterProvider() ) );
    assertEquals( null, DashboardViewGenerator.fileId( null ) );
    SimpleParameterProvider folder = new SimpleParameterProvider();
    folder.setParameter( "file", new RepositoryFile.Builder( "id-9", "public" ).folder( true ).build() );
    assertEquals( null, DashboardViewGenerator.fileId( folder ) );
    assertEquals( List.of(), DashboardViewGenerator.allowed( null ) );
  }
}
