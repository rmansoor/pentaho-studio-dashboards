/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * CWBA-156: the web sites (origins) an administrator lets embed dashboards, from settings.xml
 * <code>embed-host-origins</code>. Each entry is an exact origin, scheme://host[:port], such as
 * {@code https://portal.example.com}. Nothing is listed by default, so only pages on this server may frame
 * a dashboard. The same list decides which pages the dashboard view talks to with postMessage.
 */
final class EmbedHosts {
  private static final Log LOG = LogFactory.getLog( EmbedHosts.class );

  static final String SETTING = "embed-host-origins";
  static final String HEADER = "Content-Security-Policy";

  /** https with any host, or http for this computer only (trying it out). No wildcards, paths or queries. */
  private static final Pattern HTTPS = Pattern.compile( "https://[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*(:[0-9]{1,5})?" );
  private static final Pattern LOCAL = Pattern.compile( "http://(localhost|127\\.0\\.0\\.1)(:[0-9]{1,5})?" );

  private EmbedHosts() {
  }

  /** The valid origins in the setting, in order and without repeats; anything else is left out with a warning. */
  static List<String> origins( String setting ) {
    List<String> out = new ArrayList<>();
    if ( setting == null ) {
      return out;
    }
    for ( String raw : setting.split( "[,\\s]+" ) ) {
      String o = raw.trim().toLowerCase( Locale.ROOT );
      if ( o.endsWith( "/" ) ) {
        o = o.substring( 0, o.length() - 1 );
      }
      if ( o.isEmpty() ) {
        continue;
      }
      if ( !HTTPS.matcher( o ).matches() && !LOCAL.matcher( o ).matches() ) {
        LOG.warn( "Studio Dashboards: \"" + raw.trim() + "\" in " + SETTING + " isn't an origin such as https://portal.example.com"
          + " (no wildcards, paths or plain http except localhost), so it is ignored." );
        continue;
      }
      // browsers never send a default port in Origin, so an entry with one would never match (CWBA-821)
      if ( o.startsWith( "https://" ) && o.endsWith( ":443" ) ) {
        o = o.substring( 0, o.length() - 4 );
      } else if ( o.startsWith( "http://" ) && o.endsWith( ":80" ) ) {
        o = o.substring( 0, o.length() - 3 );
      }
      if ( !out.contains( o ) ) {
        out.add( o );
      }
    }
    return out;
  }

  /** The Content-Security-Policy the dashboard view sends: this server and the listed origins may frame it. */
  static String frameAncestors( List<String> origins ) {
    StringBuilder b = new StringBuilder( "frame-ancestors 'self'" );
    for ( String o : origins ) {
      b.append( ' ' ).append( o );
    }
    return b.toString();
  }

  /**
   * Adds the frame-ancestors policy to an HttpServletResponse (found by its addHeader method, so this plugin needn't
   * compile against the servlet API). addHeader, not setHeader: a policy sent elsewhere still applies too.
   */
  static void sendFrameAncestors( Object response, List<String> origins ) {
    if ( response == null ) {
      return;
    }
    try {
      Method add = response.getClass().getMethod( "addHeader", String.class, String.class );
      add.invoke( response, HEADER, frameAncestors( origins ) );
    } catch ( ReflectiveOperationException e ) {
      LOG.warn( "Studio Dashboards: couldn't send the dashboard view's frame-ancestors policy: " + e );
    }
  }
}
