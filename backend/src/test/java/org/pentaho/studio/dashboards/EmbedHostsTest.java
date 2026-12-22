package org.pentaho.studio.dashboards;

import org.junit.jupiter.api.Test;
import org.pentaho.platform.api.engine.IParameterProvider;
import org.pentaho.platform.engine.core.solution.SimpleParameterProvider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CWBA-156: which web sites may frame the dashboard view. */
class EmbedHostsTest {

  @Test
  void nothingListedMeansOnlyThisServer() {
    assertEquals( List.of(), EmbedHosts.origins( "" ) );
    assertEquals( List.of(), EmbedHosts.origins( null ) );
    assertEquals( "frame-ancestors 'self'", EmbedHosts.frameAncestors( List.of() ) );
  }

  @Test
  void exactOriginsAreKeptInOrderOnce() {
    List<String> o = EmbedHosts.origins( " https://Portal.Example.com/, https://intranet.example.com:8443\nhttp://localhost:5173 https://portal.example.com" );
    assertEquals( List.of( "https://portal.example.com", "https://intranet.example.com:8443", "http://localhost:5173" ), o );
    assertEquals( "frame-ancestors 'self' https://portal.example.com https://intranet.example.com:8443 http://localhost:5173",
      EmbedHosts.frameAncestors( o ) );
  }

  @Test
  void anythingButAnExactOriginIsIgnored() {
    // wildcards, every site, paths, plain http elsewhere, other schemes, and attempts to add policy directives
    String bad = "*, https://*.example.com, https://example.com/portal, http://portal.example.com, ftp://example.com, "
      + "'self', https://a.example.com;script-src, https://a.example.com?x=1, https://a.example.com#x, data:, https://user@a.example.com";
    assertEquals( List.of(), EmbedHosts.origins( bad ) );
    assertEquals( List.of( "https://ok.example.com" ), EmbedHosts.origins( bad + ", https://ok.example.com" ) );
  }

  @Test
  void theViewSendsFrameAncestorsWithTheListedOriginsOnly() {
    Response r = new Response();
    DashboardViewGenerator g = new DashboardViewGenerator( () -> EmbedHosts.origins( "https://portal.example.com" ) );
    g.setParameterProviders( pathWith( r ) );
    g.sendFrameAncestors();
    assertEquals( List.of( "Content-Security-Policy: frame-ancestors 'self' https://portal.example.com" ), r.headers );
    // an unlisted site is not among the frame ancestors, so browsers refuse to show the view in its frame
    assertFalse( r.headers.get( 0 ).contains( "https://evil.example.net" ) );
  }

  @Test
  void theViewSendsSelfOnlyWhenNothingIsListed() {
    Response r = new Response();
    DashboardViewGenerator g = new DashboardViewGenerator( List::of );
    g.setParameterProviders( pathWith( r ) );
    g.sendFrameAncestors();
    assertEquals( List.of( "Content-Security-Policy: frame-ancestors 'self'" ), r.headers );
  }

  @Test
  void withoutAnHttpResponseNothingFails() {
    DashboardViewGenerator g = new DashboardViewGenerator( List::of );
    g.sendFrameAncestors();
    g.setParameterProviders( new HashMap<>() );
    g.sendFrameAncestors();
    assertTrue( true );
  }

  private static Map<String, IParameterProvider> pathWith( Object response ) {
    SimpleParameterProvider path = new SimpleParameterProvider();
    path.setParameter( "httpresponse", response );
    Map<String, IParameterProvider> m = new HashMap<>();
    m.put( "path", path );
    return m;
  }

  /** Stands in for HttpServletResponse: the generator calls its addHeader. */
  public static class Response {
    final List<String> headers = new ArrayList<>();

    public void addHeader( String name, String value ) {
      headers.add( name + ": " + value );
    }
  }
}
