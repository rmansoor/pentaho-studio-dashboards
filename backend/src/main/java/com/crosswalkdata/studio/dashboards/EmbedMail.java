/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * CWBA-836: the mails a person gets about an embed grant for them: when an administrator asks for one, and when one is
 * approved. Sent only when the server's mail settings work and the person has a known address; otherwise the person's
 * page is the only notice.
 *
 * <p>A mail names the administrator, the sites and the dashboards, and sends the person to their page in Studio
 * Dashboards. It never carries a key, a token or a link that approves anything: approving needs the person signed in,
 * with their password or a fresh single sign-on sign-in. Mail is sent in the background, so a slow mail server never
 * holds up a save; a failure is logged with the user name only.</p>
 */
final class EmbedMail {
  private static final Log LOG = LogFactory.getLog( EmbedMail.class );
  static final ExecutorService BACKGROUND = Executors.newSingleThreadExecutor( r -> {
    Thread t = new Thread( r, "studio-dashboards-embed-mail" );
    t.setDaemon( true );
    return t;
  } );
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern( "d MMMM yyyy", Locale.ENGLISH ).withZone( ZoneOffset.UTC );

  /** Sends one mail; any exception means it wasn't sent. */
  @FunctionalInterface
  interface Mailer {
    void send( String to, String subject, String body ) throws Exception;
  }

  private final EmbedResource.Platform p;
  private final Executor executor;

  EmbedMail( EmbedResource.Platform p ) {
    this( p, BACKGROUND );
  }

  EmbedMail( EmbedResource.Platform p, Executor executor ) {
    this.p = p;
    this.executor = executor;
  }

  /** An administrator asked {@code g}'s person for it (new, or changed so it needs approving again). */
  void requested( EmbedGrants.Grant g, String admin, boolean again ) {
    String subject = again ? "A grant to show your dashboards changed: please look at it again"
      : "Approve showing your dashboards on other sites?";
    StringBuilder b = new StringBuilder();
    b.append( "Hello " ).append( g.identity() ).append( ",\n\n" );
    b.append( admin ).append( again ? " changed a request" : " asked you" )
      .append( " to let other sites show these dashboards as you, with your data access:\n\n" );
    details( b, g );
    b.append( "\nNothing is shown until you approve it yourself. To look at it, approve it or decline it, sign in, open one of "
      + "your dashboards and choose ⋯ → Sites that show your dashboards." );
    link( b, g );
    b.append( "\nIf nobody approves it, the request lapses after " ).append( EmbedGrants.REQUEST_DAYS ).append( " days.\n" );
    b.append( "\nThis mail can't approve anything. If you didn't expect it, decline the request or ask your administrator.\n" );
    send( g.identity(), subject, b.toString() );
  }

  /** {@code g} was approved, by {@code by}. */
  void approved( EmbedGrants.Grant g, String by ) {
    StringBuilder b = new StringBuilder();
    b.append( "Hello " ).append( g.identity() ).append( ",\n\n" );
    if ( g.identity().equals( by ) ) {
      b.append( "You approved that other sites may show these dashboards as you, with your data access:\n\n" );
    } else {
      b.append( by ).append( " approved, for you, that other sites may show these dashboards as you, with your data access:\n\n" );
    }
    details( b, g );
    b.append( "\nYou can end it at any time: sign in, open one of your dashboards and choose ⋯ → Sites that show your dashboards." );
    link( b, g );
    b.append( "\nIf you didn't approve this, end it now and tell your administrator.\n" );
    send( g.identity(), "You approved showing your dashboards on other sites", b.toString() );
  }

  private void details( StringBuilder b, EmbedGrants.Grant g ) {
    b.append( "Sites:\n" );
    for ( String origin : g.origins() ) {
      String ascii = asciiOf( origin );
      b.append( "  " ).append( origin ).append( ascii == null ? "" : " (" + ascii + ")" ).append( '\n' );
    }
    b.append( "Dashboards:\n" );
    for ( EmbedGrants.Dashboard d : g.dashboards() ) {
      String path = p.pathAs( g.identity(), d.fileId() );
      b.append( "  " ).append( path == null ? "(a dashboard you can't open)" : path ).append( '\n' );
    }
    b.append( "Sessions of up to " ).append( g.maxHours() ).append( g.maxHours() == 1 ? " hour" : " hours" )
      .append( ", until " ).append( DATE.format( Instant.ofEpochMilli( g.expires() ) ) ).append( " (UTC).\n" );
  }

  /** A link to a dashboard of the grant, where the person's page is: a plain page that needs signing in. */
  private void link( StringBuilder b, EmbedGrants.Grant g ) {
    for ( EmbedGrants.Dashboard d : g.dashboards() ) {
      String path = p.pathAs( g.identity(), d.fileId() );
      String url = path == null ? null : p.dashboardLink( path );
      if ( url != null ) {
        b.append( "\n" ).append( url ).append( '\n' );
        return;
      }
    }
    b.append( '\n' );
  }

  private static String asciiOf( String origin ) {
    Object a = EmbedPersonReplies.site( origin ).get( "ascii" );
    return a == null ? null : a.toString();
  }

  private void send( String user, String subject, String body ) {
    Mailer mailer;
    String to;
    try {
      mailer = p.mailer();
      to = mailer == null ? null : p.email( user );
    } catch ( RuntimeException e ) {
      LOG.warn( "Studio Dashboards: no embed grant mail for " + user + " (" + e.getClass().getSimpleName() + ")" );
      return;
    }
    if ( mailer == null || to == null || to.isBlank() ) {
      return;
    }
    executor.execute( () -> {
      try {
        mailer.send( to, subject, body );
      } catch ( Exception e ) {
        LOG.warn( "Studio Dashboards: the embed grant mail to " + user + " wasn't sent (" + e.getClass().getSimpleName() + ")" );
      }
    } );
  }
}
