/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.mdx.InvalidSpec;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Comments on data points, with @mentions (CWBA-162). The rules:
 * <ul>
 * <li>Every call names a dashboard the caller can read, or is answered "not found".</li>
 * <li>Comments are plain text, at most {@code comments-max-chars} long, with no control or text-direction characters;
 * the browser shows them as text, never as markup. They aren't printed in PDFs.</li>
 * <li>A comment is pinned to a point ({@link CommentAnchor}), never to a value. Before a comment is shown, its point is
 * checked as the viewer: a one-row query, run as them, must find it. Comments on points a viewer can't see are left
 * out, with nothing that says they exist (not even a count). Each distinct point is checked once per request, the
 * answer is kept for {@link AnchorCache#TTL_MS} per user, and at most {@code comments-anchor-checks-per-request} points
 * are checked in one request: comments on points past that are withheld too.</li>
 * <li>Comment text is the author's own words: an author who types a number shares it with everyone who can see the
 * point. The point check is what keeps comments on points a viewer can't see away from them.</li>
 * <li>Only people who can change the dashboard's permissions, or administrators, get the user picker and can mention
 * people; a mention of someone who can't read the dashboard is dropped without saying so. A mention goes to the
 * user's inbox (the badge in the app) and, when the server's email is set up, as an email whose text is fixed: who
 * mentioned them, the dashboard's title and a link. Never the comment, its point or any value.</li>
 * <li>The address comes from the shared lookup {@code org.pentaho.studio.common.UserEmail} (the user's own setting, which
 * nobody checked, and a verified single sign-on address once the platform offers one), so the email never carries
 * anything but who, which dashboard and the link.</li>
 * <li>Caps: comments per user per day, mentions per comment, mention emails per user per day, comments per dashboard.</li>
 * <li>Authors delete their own comments; people who can change the dashboard's permissions, and administrators, delete
 * anyone's; administrators can delete everything one user wrote. A deleted comment leaves a marker without its text,
 * and every delete is written to the audit log.</li>
 * </ul>
 */
@Path( "/studio-dashboards/api/comments" )
public class CommentsResource {
  private static final Log LOG = LogFactory.getLog( CommentsResource.class );

  static final int MAX_BODY = 20_000;
  static final int PICKER = 20;
  /** Users looked at for one picker answer, so a big directory can't make it slow. */
  static final int PICKER_CHECKS = 500;

  /** A dashboard as the caller opened it. */
  record Dashboard( String fileId, String path, String title, JsonNode json ) {
  }

  /** The server around the comments; a fake in tests. */
  interface Platform {
    /** The caller, or null when not signed in. */
    String user();

    /** Whether the caller may administer security. */
    boolean admin();

    /** The dashboard as the caller reads it, or null when it isn't a dashboard they can read. */
    Dashboard open( String path );

    /** The dashboard with this file id as the caller reads it, or null. */
    Dashboard openById( String fileId );

    /** Whether the caller may change the dashboard's permissions. */
    boolean canManage( String path );

    /** Every user name. */
    List<String> users();

    /** Whether the user can read the file (its permissions, read as the system). */
    boolean canRead( String fileId, String user );

    /** The user's address for notifications ({@code UserEmail.of}), or null. */
    String email( String user );

    /** A sender for mention emails, made in the request, or null when the server's email isn't set up. */
    Mail mail();

    /** Whether the caller sees the anchored point (see {@link CommentAnchor#visible}). */
    boolean visible( JsonNode dash, JsonNode anchor );

    /** The address that opens the dashboard. */
    String link( String path );

    /** A whole-number setting from settings.xml, or its default. */
    long setting( String key, long fallback );
  }

  interface Mail {
    void send( String to, String subject, String body ) throws Exception;
  }

  /** Anchor checks kept for a minute, per user. */
  static final class AnchorCache {
    static final long TTL_MS = 60_000;
    static final int MAX = 20_000;
    private final Map<String, long[]> answers = new ConcurrentHashMap<>();

    Boolean get( String key, long now ) {
      long[] a = answers.get( key );
      return a == null || a[0] <= now ? null : a[1] == 1;
    }

    void put( String key, boolean visible, long now ) {
      if ( answers.size() >= MAX ) {
        answers.values().removeIf( a -> a[0] <= now );
        if ( answers.size() >= MAX ) {
          answers.clear();
        }
      }
      answers.put( key, new long[] { now + TTL_MS, visible ? 1 : 0 } );
    }
  }

  static final AnchorCache SERVER_CACHE = new AnchorCache();
  private static final Executor MAILER = Executors.newSingleThreadExecutor( r -> {
    Thread t = new Thread( r, "studio-dashboards-mention-mail" );
    t.setDaemon( true );
    return t;
  } );

  private final CommentsStore store;
  private final Platform platform;
  private final AnchorCache cache;
  private final Executor mailer;
  private final Supplier<Long> clock;

  public CommentsResource() {
    this( CommentsStore.SERVER, new CommentsPlatform(), SERVER_CACHE, MAILER, System::currentTimeMillis );
  }

  CommentsResource( CommentsStore store, Platform platform, AnchorCache cache, Executor mailer, Supplier<Long> clock ) {
    this.store = store;
    this.platform = platform;
    this.cache = cache;
    this.mailer = mailer;
    this.clock = clock;
  }

  // ---------- settings ----------

  long maxChars() {
    return platform.setting( "comments-max-chars", 2000 );
  }

  long perUserDay() {
    return platform.setting( "comments-per-user-day", 50 );
  }

  long mentionsPerComment() {
    return platform.setting( "comments-mentions-per-comment", 10 );
  }

  long emailsPerUserDay() {
    return platform.setting( "comments-emails-per-user-day", 20 );
  }

  long perDashboard() {
    return platform.setting( "comments-per-dashboard", 1000 );
  }

  long checksPerRequest() {
    return platform.setting( "comments-anchor-checks-per-request", 200 );
  }

  // ---------- list ----------

  @GET
  @Produces( MediaType.APPLICATION_JSON )
  public Response list( @QueryParam( "path" ) String path ) {
    return doList( path ).response();
  }

  LoadTimeQueryResource.Reply doList( String path ) {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Dashboard dash = platform.open( path );
    if ( dash == null ) {
      return notFound();
    }
    ObjectNode file;
    try {
      file = store.read( dash.fileId() );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards comments: couldn't read the comments of " + dash.fileId(), e );
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't read the comments" );
    }
    List<JsonNode> all = new ArrayList<>();
    file.path( "comments" ).forEach( all::add );
    Map<String, Boolean> seen = checkAnchors( who, dash, all );
    boolean manager = platform.admin() || platform.canManage( dash.path() );
    ArrayNode out = Json.MAPPER.createArrayNode();
    for ( JsonNode c : all ) {
      if ( Boolean.TRUE.equals( seen.get( CommentAnchor.key( c.path( "anchor" ) ) ) ) ) {
        out.add( shown( c, who, manager ) );
      }
    }
    ObjectNode body = Json.MAPPER.createObjectNode();
    body.set( "comments", out );
    body.put( "canMention", manager );
    body.put( "maxChars", maxChars() );
    return new LoadTimeQueryResource.Reply( 200, body );
  }

  /**
   * Which anchors the caller sees: each distinct one once, newest comments first, from the cache or by a check, at
   * most {@link #checksPerRequest} checks; the ones past that count as not seen.
   */
  Map<String, Boolean> checkAnchors( String who, Dashboard dash, List<JsonNode> comments ) {
    Map<String, Boolean> seen = new HashMap<>();
    long now = clock.get();
    long cap = checksPerRequest();
    int checks = 0;
    for ( int i = comments.size() - 1; i >= 0; i-- ) {
      JsonNode anchor = comments.get( i ).path( "anchor" );
      String key = CommentAnchor.key( anchor );
      if ( seen.containsKey( key ) ) {
        continue;
      }
      String cacheKey = cacheKey( who, dash.fileId(), key );
      Boolean known = cache.get( cacheKey, now );
      if ( known != null ) {
        seen.put( key, known );
      } else if ( checks < cap ) {
        checks++;
        boolean v = platform.visible( dash.json(), anchor );
        cache.put( cacheKey, v, now );
        seen.put( key, v );
      } else {
        seen.put( key, false );
      }
    }
    return seen;
  }

  private static String cacheKey( String who, String fileId, String anchorKey ) {
    return who + '\u0000' + fileId + '\u0000' + anchorKey;
  }

  /** A comment as the browser gets it: a deleted one without its text. */
  private static ObjectNode shown( JsonNode c, String who, boolean manager ) {
    ObjectNode o = Json.MAPPER.createObjectNode();
    o.put( "id", Json.text( c, "id", "" ) );
    if ( c.has( "parent" ) ) {
      o.put( "parent", Json.text( c, "parent", "" ) );
    }
    o.set( "anchor", c.path( "anchor" ) );
    o.put( "author", Json.text( c, "author", "" ) );
    o.put( "at", c.path( "at" ).asLong() );
    if ( c.path( "deleted" ).asBoolean( false ) ) {
      o.put( "deleted", true );
    } else {
      o.put( "text", Json.text( c, "text", "" ) );
      o.set( "mentions", c.path( "mentions" ).isArray() ? c.path( "mentions" ) : Json.MAPPER.createArrayNode() );
      o.put( "canDelete", manager || who.equals( Json.text( c, "author", "" ) ) );
    }
    return o;
  }

  // ---------- add ----------

  @POST
  @Consumes( MediaType.APPLICATION_JSON )
  @Produces( MediaType.APPLICATION_JSON )
  public Response add( String body ) {
    return doAdd( body ).response();
  }

  LoadTimeQueryResource.Reply doAdd( String body ) {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    if ( body == null || body.length() > MAX_BODY ) {
      return LoadTimeQueryResource.Reply.error( 413, "The comment is too long" );
    }
    JsonNode in;
    try {
      in = Json.parse( body );
    } catch ( RuntimeException e ) {
      return LoadTimeQueryResource.Reply.error( 400, "Couldn't read the request" );
    }
    Dashboard dash = platform.open( Json.text( in, "path", "" ) );
    if ( dash == null ) {
      return notFound();
    }
    String text;
    try {
      text = text( in.path( "text" ), maxChars() );
    } catch ( InvalidSpec e ) {
      return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
    }
    String parentId = Json.text( in, "parent", "" );
    JsonNode anchor = null;
    if ( parentId.isEmpty() ) {
      try {
        anchor = CommentAnchor.parse( in.path( "anchor" ) );
      } catch ( InvalidSpec e ) {
        return LoadTimeQueryResource.Reply.error( 400, e.getMessage() );
      }
    } else {
      // a reply: one level, on the point of the comment it answers
      try {
        JsonNode parent = find( store.read( dash.fileId() ), parentId );
        if ( parent == null || parent.has( "parent" ) || parent.path( "deleted" ).asBoolean( false ) ) {
          return LoadTimeQueryResource.Reply.error( 404, "That comment isn't there any more" );
        }
        anchor = parent.path( "anchor" );
      } catch ( IOException e ) {
        return LoadTimeQueryResource.Reply.error( 500, "Couldn't read the comments" );
      }
    }
    // the author must see the point too; a hidden point and a missing one get the same answer
    if ( !seesAnchor( who, dash, anchor ) ) {
      return LoadTimeQueryResource.Reply.error( 404, "That point isn't in this dashboard for you" );
    }
    JsonNode wanted = in.path( "mentions" );
    if ( wanted.isArray() && wanted.size() > mentionsPerComment() ) {
      return LoadTimeQueryResource.Reply.error( 400, "A comment mentions at most " + mentionsPerComment() + " people" );
    }
    List<String> mentions = mentions( who, dash, wanted );
    long now = clock.get();
    if ( !store.admit( "comment", who, perUserDay(), now ) ) {
      return LoadTimeQueryResource.Reply.error( 429, "You've added the most comments allowed in a day (" + perUserDay() + "). Try again tomorrow." );
    }
    ObjectNode comment = Json.MAPPER.createObjectNode();
    comment.put( "id", UUID.randomUUID().toString() );
    if ( !parentId.isEmpty() ) {
      comment.put( "parent", parentId );
    }
    comment.set( "anchor", anchor );
    comment.put( "author", who ).put( "at", now ).put( "text", text );
    ArrayNode m = comment.putArray( "mentions" );
    mentions.forEach( m::add );
    long max = perDashboard();
    Boolean added;
    try {
      added = store.update( dash.fileId(), file -> {
        ArrayNode list = file.withArray( "comments" );
        if ( list.size() >= max ) {
          return null; // not written
        }
        list.add( comment );
        return Boolean.TRUE;
      } );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards comments: couldn't save a comment on " + dash.fileId(), e );
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't save the comment" );
    }
    if ( added == null ) {
      return LoadTimeQueryResource.Reply.error( 409, "This dashboard holds the most comments it can (" + max + "). Ask its owner to delete old ones." );
    }
    notifyMentions( who, dash, comment, mentions, now );
    return new LoadTimeQueryResource.Reply( 200, shown( comment, who, true ) );
  }

  private boolean seesAnchor( String who, Dashboard dash, JsonNode anchor ) {
    long now = clock.get();
    String key = cacheKey( who, dash.fileId(), CommentAnchor.key( anchor ) );
    Boolean known = cache.get( key, now );
    if ( known != null ) {
      return known;
    }
    boolean v = platform.visible( dash.json(), anchor );
    cache.put( key, v, now );
    return v;
  }

  /** The comment's text: trimmed, with Windows line ends made plain; refused when empty, too long or holding control characters. */
  static String text( JsonNode in, long max ) throws InvalidSpec {
    if ( !in.isTextual() ) {
      throw new InvalidSpec( "Write a comment first." );
    }
    String t = in.asText().replace( "\r\n", "\n" ).strip();
    if ( t.isEmpty() ) {
      throw new InvalidSpec( "Write a comment first." );
    }
    if ( t.codePointCount( 0, t.length() ) > max ) {
      throw new InvalidSpec( "A comment is at most " + max + " characters." );
    }
    for ( int i = 0; i < t.length(); i++ ) {
      char c = t.charAt( i );
      if ( ( Character.isISOControl( c ) && c != '\n' && c != '\t' ) || CommentAnchor.isBidiControl( c ) ) {
        throw new InvalidSpec( "A comment can't hold control characters." );
      }
    }
    return t;
  }

  /**
   * The mentions kept: only from someone who can change the dashboard's permissions or an administrator, only users
   * who exist and can read the dashboard, never the author, each once. The rest are dropped without saying so.
   */
  List<String> mentions( String who, Dashboard dash, JsonNode wanted ) {
    List<String> out = new ArrayList<>();
    if ( !wanted.isArray() || wanted.isEmpty() || !( platform.admin() || platform.canManage( dash.path() ) ) ) {
      return out;
    }
    Set<String> users = new LinkedHashSet<>( platform.users() );
    for ( JsonNode n : wanted ) {
      String u = n.isTextual() ? n.asText() : "";
      if ( u.isEmpty() || u.equals( who ) || out.contains( u ) || !users.contains( u ) ) {
        continue;
      }
      if ( platform.canRead( dash.fileId(), u ) ) {
        out.add( u );
      }
    }
    return out;
  }

  /** The inbox entry for each mentioned user, and an email when the server's email is set up and the author's daily cap allows. */
  private void notifyMentions( String who, Dashboard dash, JsonNode comment, List<String> mentions, long now ) {
    if ( mentions.isEmpty() ) {
      return;
    }
    Mail mail = null;
    try {
      mail = platform.mail();
    } catch ( RuntimeException e ) {
      LOG.warn( "Studio Dashboards comments: the server's email isn't usable, so mentions go to the inbox only", e );
    }
    for ( String u : mentions ) {
      ObjectNode entry = Json.MAPPER.createObjectNode();
      entry.put( "fileId", dash.fileId() ).put( "comment", Json.text( comment, "id", "" ) ).put( "by", who ).put( "at", now );
      try {
        store.mention( u, entry );
      } catch ( IOException e ) {
        LOG.warn( "Studio Dashboards comments: couldn't add a mention to the inbox of " + u, e );
      }
      if ( mail == null ) {
        continue;
      }
      String to = platform.email( u );
      if ( to == null || !store.admit( "email", who, emailsPerUserDay(), now ) ) {
        continue;
      }
      String subject = mentionSubject( who, dash.title() );
      String text = mentionBody( who, dash.title(), platform.link( dash.path() ) );
      Mail m = mail;
      mailer.execute( () -> {
        try {
          m.send( to, subject, text );
        } catch ( Exception e ) {
          LOG.warn( "Studio Dashboards comments: couldn't email " + u + " about a mention", e );
        }
      } );
    }
  }

  static String mentionSubject( String who, String title ) {
    return oneLine( who + " mentioned you on " + title );
  }

  /** The whole email: who, which dashboard and a link. Never the comment, its point or a value. */
  static String mentionBody( String who, String title, String link ) {
    return oneLine( who ) + " mentioned you in a comment on the dashboard \"" + oneLine( title ) + "\".\n\n"
      + "Open the dashboard to read it:\n" + link + "\n\n"
      + "The comment isn't included in this email.\n";
  }

  private static String oneLine( String s ) {
    StringBuilder b = new StringBuilder();
    s.codePoints().forEach( c -> b.appendCodePoint( Character.isISOControl( c ) || ( c <= 0xFFFF && CommentAnchor.isBidiControl( (char) c ) ) ? ' ' : c ) );
    return b.length() > 200 ? b.substring( 0, 200 ) : b.toString();
  }

  // ---------- delete ----------

  @DELETE
  @Path( "/{id}" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response delete( @QueryParam( "path" ) String path, @PathParam( "id" ) String id ) {
    return doDelete( path, id ).response();
  }

  LoadTimeQueryResource.Reply doDelete( String path, String id ) {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Dashboard dash = platform.open( path );
    if ( dash == null || id == null || id.isEmpty() ) {
      return notFound();
    }
    boolean manager = platform.admin() || platform.canManage( dash.path() );
    int[] status = { 200 };
    String[] author = { null };
    try {
      store.update( dash.fileId(), file -> {
        ObjectNode c = (ObjectNode) find( file, id );
        if ( c == null ) {
          status[0] = 404;
          return null;
        }
        author[0] = Json.text( c, "author", "" );
        if ( !manager && !who.equals( author[0] ) ) {
          status[0] = 403;
          return null;
        }
        if ( c.path( "deleted" ).asBoolean( false ) ) {
          return null; // already gone
        }
        tombstone( c, who, clock.get() );
        return Boolean.TRUE;
      } );
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards comments: couldn't delete a comment on " + dash.fileId(), e );
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't delete the comment" );
    }
    if ( status[0] == 404 ) {
      return LoadTimeQueryResource.Reply.error( 404, "That comment isn't there any more" );
    }
    if ( status[0] == 403 ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only its author, people who can change this dashboard's permissions and administrators can delete a comment" );
    }
    store.audit( "delete", who, dash.fileId(), dash.path(), "deleted comment " + id + " by " + author[0] );
    return new LoadTimeQueryResource.Reply( 200, Map.of( "deleted", id ) );
  }

  /** Administrators: deletes every comment the user wrote, on every dashboard. */
  @DELETE
  @Path( "/by-user" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response deleteByUser( @QueryParam( "user" ) String user ) {
    return doDeleteByUser( user ).response();
  }

  LoadTimeQueryResource.Reply doDeleteByUser( String user ) {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    if ( !platform.admin() ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only administrators can delete a user's comments" );
    }
    if ( user == null || user.isBlank() ) {
      return LoadTimeQueryResource.Reply.error( 400, "Name the user" );
    }
    int total = 0;
    try {
      for ( String fileId : store.fileIds() ) {
        long now = clock.get();
        Integer n = store.update( fileId, file -> {
          int count = 0;
          for ( JsonNode c : file.path( "comments" ) ) {
            if ( user.equals( Json.text( c, "author", "" ) ) && !c.path( "deleted" ).asBoolean( false ) ) {
              tombstone( (ObjectNode) c, who, now );
              count++;
            }
          }
          return count == 0 ? null : count;
        } );
        if ( n != null ) {
          total += n;
          store.audit( "delete-by-user", who, fileId, null, "deleted " + n + " comment(s) by " + user );
        }
      }
    } catch ( IOException e ) {
      LOG.error( "Studio Dashboards comments: couldn't delete the comments of " + user, e );
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't delete all of the comments; " + total + " were deleted" );
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "deleted", total ) );
  }

  private static void tombstone( ObjectNode c, String by, long now ) {
    c.remove( "text" );
    c.remove( "mentions" );
    c.put( "deleted", true ).put( "deletedBy", by ).put( "deletedAt", now );
  }

  private static JsonNode find( JsonNode file, String id ) {
    for ( JsonNode c : file.path( "comments" ) ) {
      if ( id.equals( Json.text( c, "id", "" ) ) ) {
        return c;
      }
    }
    return null;
  }

  // ---------- the user picker ----------

  @GET
  @Path( "/people" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response people( @QueryParam( "path" ) String path, @QueryParam( "q" ) String q ) {
    return doPeople( path, q ).response();
  }

  /** Up to {@link #PICKER} users whose name starts with {@code q} and who can read the dashboard; only for people who can share it. */
  LoadTimeQueryResource.Reply doPeople( String path, String q ) {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    Dashboard dash = platform.open( path );
    if ( dash == null ) {
      return notFound();
    }
    if ( !platform.admin() && !platform.canManage( dash.path() ) ) {
      return LoadTimeQueryResource.Reply.error( 403, "Only people who can share this dashboard can mention others" );
    }
    String prefix = q == null ? "" : q.strip().toLowerCase( Locale.ROOT );
    if ( prefix.length() > 100 ) {
      return LoadTimeQueryResource.Reply.error( 400, "Type less of the name" );
    }
    List<String> users = new ArrayList<>( platform.users() );
    users.sort( String.CASE_INSENSITIVE_ORDER );
    ArrayNode out = Json.MAPPER.createArrayNode();
    int checks = 0;
    for ( String u : users ) {
      if ( out.size() >= PICKER || checks >= PICKER_CHECKS ) {
        break;
      }
      if ( u.equals( who ) || !u.toLowerCase( Locale.ROOT ).startsWith( prefix ) ) {
        continue;
      }
      checks++;
      if ( platform.canRead( dash.fileId(), u ) ) {
        out.addObject().put( "name", u );
      }
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "people", out ) );
  }

  // ---------- the caller's mentions (the badge) ----------

  @GET
  @Path( "/inbox" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response inbox() {
    return doInbox().response();
  }

  /** The caller's mentions, newest first, on dashboards they can still read: who, which dashboard, when. */
  LoadTimeQueryResource.Reply doInbox() {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    List<JsonNode> entries;
    try {
      entries = store.inbox( who );
    } catch ( IOException e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't read your mentions" );
    }
    Map<String, Dashboard> dashboards = new HashMap<>();
    ArrayNode out = Json.MAPPER.createArrayNode();
    for ( int i = entries.size() - 1; i >= 0; i-- ) {
      JsonNode e = entries.get( i );
      String fileId = Json.text( e, "fileId", "" );
      Dashboard d = dashboards.computeIfAbsent( fileId, platform::openById );
      if ( d == null ) {
        continue;
      }
      out.addObject().put( "path", d.path() ).put( "title", d.title() ).put( "comment", Json.text( e, "comment", "" ) )
        .put( "by", Json.text( e, "by", "" ) ).put( "at", e.path( "at" ).asLong() );
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "mentions", out ) );
  }

  @DELETE
  @Path( "/inbox" )
  @Produces( MediaType.APPLICATION_JSON )
  public Response clearInbox() {
    return doClearInbox().response();
  }

  LoadTimeQueryResource.Reply doClearInbox() {
    String who = platform.user();
    if ( who == null ) {
      return LoadTimeQueryResource.Reply.error( 401, "Sign in first" );
    }
    try {
      store.clearInbox( who );
    } catch ( IOException e ) {
      return LoadTimeQueryResource.Reply.error( 500, "Couldn't clear your mentions" );
    }
    return new LoadTimeQueryResource.Reply( 200, Map.of( "cleared", true ) );
  }

  private static LoadTimeQueryResource.Reply notFound() {
    return LoadTimeQueryResource.Reply.error( 404, "That dashboard isn't there, or you can't open it" );
  }
}
