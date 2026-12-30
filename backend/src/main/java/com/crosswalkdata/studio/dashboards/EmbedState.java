/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * CWBA-715: what the embed tokens need remembered on the server. All of it in memory except the users' "sign out
 * every embedding" times, which are kept in the settings folder so a restart doesn't bring revoked tokens back.
 *
 * <ul>
 * <li>Consents shown and not yet answered (single use, {@link #CONSENT_MS}).</li>
 * <li>Launch tokens already exchanged (single use).</li>
 * <li>Tokens issued per user in the last hour ({@link Limits#mintsPerHour}) and embeddings alive per user
 * ({@link Limits#livePerUser}).</li>
 * <li>Renders: per embedding at most {@link Limits#rendersPerMinute} a minute, per user at most
 * {@link Limits#rendersAtOnce} at once, and each embedding's last render kept {@link Limits#renderCacheMs}.</li>
 * </ul>
 */
final class EmbedState {
  private static final Log LOG = LogFactory.getLog( EmbedState.class );
  static final long CONSENT_MS = 120_000;
  static final int MAX_CONSENTS = 1000;
  static final String REVOCATIONS = "embed-revocations.json";

  static final class Limits {
    final int mintsPerHour;
    final int livePerUser;
    final int rendersPerMinute;
    final int rendersAtOnce;
    final long renderCacheMs;
    final long renderCacheBytes;

    Limits( int mintsPerHour, int livePerUser, int rendersPerMinute, int rendersAtOnce, long renderCacheMs, long renderCacheBytes ) {
      this.mintsPerHour = mintsPerHour;
      this.livePerUser = livePerUser;
      this.rendersPerMinute = rendersPerMinute;
      this.rendersAtOnce = rendersAtOnce;
      this.renderCacheMs = renderCacheMs;
      this.renderCacheBytes = renderCacheBytes;
    }

    static final Limits DEFAULTS = new Limits( 30, 20, 6, 2, 60_000, 64L << 20 );
  }

  /** A consent screen shown to a user, waiting for their click. */
  static final class Consent {
    final String user;
    final String path;
    final String fileId;
    final String origin;
    final String nonce;
    final long expires;

    Consent( String user, String path, String fileId, String origin, String nonce, long expires ) {
      this.user = user;
      this.path = path;
      this.fileId = fileId;
      this.origin = origin;
      this.nonce = nonce;
      this.expires = expires;
    }
  }

  private final LongSupplier clock;
  private final Limits limits;
  private final Supplier<Path> revocationsFile;
  private final Map<String, Consent> consents = new LinkedHashMap<>();
  private final Map<String, Long> usedLaunches = new HashMap<>();
  private final Map<String, Deque<Long>> mints = new HashMap<>();
  /** user → (sid → when it can last be used) */
  private final Map<String, Map<String, Long>> live = new HashMap<>();
  private final Map<String, Deque<Long>> renders = new HashMap<>();
  private final Map<String, Integer> rendering = new HashMap<>();
  private final LinkedHashMap<String, Object[]> renderCache = new LinkedHashMap<>();
  private final Map<String, Deque<Long>> calls = new HashMap<>();
  private final Map<String, Integer> working = new HashMap<>();
  private final Map<String, LinkedHashMap<String, Long>> combinations = new HashMap<>();
  private final LinkedHashMap<String, Object[]> answers = new LinkedHashMap<>( 16, 0.75f, true );
  private long answersSize;
  private long renderCacheSize;
  private Map<String, Long> notBefore;

  EmbedState( LongSupplier clock, Limits limits, Supplier<Path> revocationsFile ) {
    this.clock = clock;
    this.limits = limits;
    this.revocationsFile = revocationsFile;
  }

  // ---- consents

  synchronized String newConsent( Consent c ) {
    purge();
    while ( consents.size() >= MAX_CONSENTS ) {
      Iterator<String> it = consents.keySet().iterator();
      it.next();
      it.remove();
    }
    String id = EmbedTokens.newId();
    consents.put( id, c );
    return id;
  }

  /** The consent with this id, for this user, still open; taken away, so a second answer finds nothing. */
  synchronized Consent takeConsent( String id, String user ) {
    purge();
    Consent c = id == null ? null : consents.get( id );
    if ( c == null || !c.user.equals( user ) ) {
      return null;
    }
    consents.remove( id );
    return c;
  }

  // ---- issuing

  private final Map<String, Deque<Long>> windows = new HashMap<>();
  private final Map<String, Object[]> keyUse = new HashMap<>();

  /** CWBA-819: an API key was used now, from this address (kept in memory: shown since the server started). */
  synchronized void used( String keyId, String ip ) {
    if ( keyUse.size() > 10_000 ) {
      keyUse.clear();
    }
    keyUse.put( keyId, new Object[] { clock.getAsLong(), ip } );
  }

  /** When and from where the key was last used since the server started: {time, ip}, or null. */
  synchronized Object[] lastUse( String keyId ) {
    return keyUse.get( keyId );
  }

  /**
   * CWBA-819: counts one more event under {@code key} (an API key's issues, a source address's failures, a grant's
   * requests); false when there were already {@code max} in the last {@code windowMs}.
   */
  synchronized boolean count( String key, int max, long windowMs ) {
    long now = clock.getAsLong();
    if ( windows.size() > 10_000 ) {
      windows.values().removeIf( d -> d.isEmpty() || d.peekLast() <= now - 3_600_000L );
    }
    Deque<Long> d = windows.computeIfAbsent( key, k -> new ArrayDeque<>() );
    while ( !d.isEmpty() && d.peekFirst() <= now - windowMs ) {
      d.removeFirst();
    }
    if ( d.size() >= max ) {
      return false;
    }
    d.addLast( now );
    return true;
  }

  /** Whether {@code key} already has {@code max} events in the last {@code windowMs}, without counting one. */
  synchronized boolean full( String key, int max, long windowMs ) {
    long now = clock.getAsLong();
    Deque<Long> d = windows.get( key );
    if ( d == null ) {
      return false;
    }
    while ( !d.isEmpty() && d.peekFirst() <= now - windowMs ) {
      d.removeFirst();
    }
    return d.size() >= max;
  }

  /** Counts one more token issued to the user; false when they've had their hour's share. */
  synchronized boolean mint( String user ) {
    long now = clock.getAsLong();
    Deque<Long> d = mints.computeIfAbsent( user, k -> new ArrayDeque<>() );
    while ( !d.isEmpty() && d.peekFirst() <= now - 3_600_000L ) {
      d.removeFirst();
    }
    if ( d.size() >= limits.mintsPerHour ) {
      return false;
    }
    d.addLast( now );
    return true;
  }

  /** Marks a launch token used; false when it already was. */
  synchronized boolean useLaunch( String jti, long exp ) {
    purge();
    return usedLaunches.putIfAbsent( jti, exp ) == null;
  }

  /** Starts or extends an embedding; false when the user already has as many alive as allowed. */
  synchronized boolean live( String user, String sid, long until ) {
    return live( user, sid, until, limits.livePerUser );
  }

  /** CWBA-819: the same for any key ("grant:<gid>") with its own limit. */
  synchronized boolean live( String key, String sid, long until, int max ) {
    long now = clock.getAsLong();
    Map<String, Long> m = live.computeIfAbsent( key, k -> new HashMap<>() );
    m.values().removeIf( t -> t <= now );
    if ( !m.containsKey( sid ) && m.size() >= max ) {
      return false;
    }
    m.merge( sid, until, Math::max );
    return true;
  }

  // ---- revocation

  /** Every token the user agreed to before now stops working, also after a restart. */
  synchronized void revokeAll( String user ) throws IOException {
    Map<String, Long> m = notBefore();
    if ( m == null ) {
      throw new IOException( "the revocations file can't be read" );
    }
    m.put( user, clock.getAsLong() );
    ObjectNode n = Json.MAPPER.createObjectNode();
    m.forEach( n::put );
    Path f = revocationsFile.get();
    Files.createDirectories( f.getParent() );
    Path tmp = Files.createTempFile( f.getParent(), REVOCATIONS, ".tmp" );
    try {
      Files.writeString( tmp, n.toString(), StandardCharsets.UTF_8 );
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
    live.remove( user );
    renderCache.keySet().removeIf( k -> k.startsWith( user + "\n" ) );
  }

  /** Whether the user revoked their embeddings after agreeing to this one. */
  synchronized boolean revoked( String user, long auth ) {
    Map<String, Long> m = notBefore();
    if ( m == null ) {
      return true;
    }
    Long t = m.get( user );
    return t != null && auth <= t;
  }

  private Map<String, Long> notBefore() {
    if ( notBefore == null ) {
      Map<String, Long> m = new HashMap<>();
      Path f = revocationsFile.get();
      if ( Files.exists( f ) ) {
        try {
          JsonNode n = Json.parse( Files.readString( f, StandardCharsets.UTF_8 ) );
          if ( !n.isObject() ) {
            throw new IllegalStateException( "not an object" );
          }
          n.fields().forEachRemaining( e -> m.put( e.getKey(), e.getValue().asLong( Long.MAX_VALUE ) ) );
        } catch ( IOException | RuntimeException e ) {
          // fail closed: nobody's tokens work until an administrator fixes or removes the file; it's read again each time
          LOG.error( "Studio Dashboards: " + f + " can't be read, so every embed token is refused: " + e.getClass().getSimpleName() );
          return null;
        }
      }
      notBefore = m;
    }
    return notBefore;
  }

  // ---- renders

  /** The embedding's render from the last {@link Limits#renderCacheMs}, or null. */
  synchronized byte[] cached( String user, String sid ) {
    Object[] e = renderCache.get( user + "\n" + sid );
    return e != null && (long) e[ 0 ] > clock.getAsLong() - limits.renderCacheMs ? (byte[]) e[ 1 ] : null;
  }

  synchronized void cache( String user, String sid, byte[] pdf ) {
    if ( pdf.length > limits.renderCacheBytes / 4 ) {
      return;
    }
    Object[] old = renderCache.remove( user + "\n" + sid );
    if ( old != null ) {
      renderCacheSize -= ( (byte[]) old[ 1 ] ).length;
    }
    renderCache.put( user + "\n" + sid, new Object[] { clock.getAsLong(), pdf } );
    renderCacheSize += pdf.length;
    Iterator<Object[]> it = renderCache.values().iterator();
    while ( renderCacheSize > limits.renderCacheBytes && it.hasNext() ) {
      renderCacheSize -= ( (byte[]) it.next()[ 1 ] ).length;
      it.remove();
    }
  }

  /** Takes a render turn: null when allowed (release it with {@link #done}), else why not. */
  synchronized String startRender( String user, String sid ) {
    return startRender( user, sid, limits.rendersAtOnce );
  }

  /** CWBA-819: the same with its own "at once" limit, for a grant ("grant:<gid>"). */
  synchronized String startRender( String user, String sid, int atOnce ) {
    long now = clock.getAsLong();
    Deque<Long> d = renders.computeIfAbsent( sid, k -> new ArrayDeque<>() );
    while ( !d.isEmpty() && d.peekFirst() <= now - 60_000L ) {
      d.removeFirst();
    }
    if ( d.size() >= limits.rendersPerMinute ) {
      return "per minute";
    }
    int busy = rendering.getOrDefault( user, 0 );
    if ( busy >= atOnce ) {
      return "at once";
    }
    d.addLast( now );
    rendering.put( user, busy + 1 );
    return null;
  }

  synchronized void done( String user ) {
    int busy = rendering.getOrDefault( user, 0 ) - 1;
    if ( busy <= 0 ) {
      rendering.remove( user );
    } else {
      rendering.put( user, busy );
    }
  }

  // ---- the interactive view (CWBA-820)

  /** The interactive view's limits per embedding (sid) and per user. */
  static final class LiveLimits {
    final int widgetsPerMinute;
    final int valuesPerMinute;
    final int atOnce;
    final int combinationsPer10Minutes;
    final int userPerMinute;
    final long answerMs;
    final long answerBytes;

    LiveLimits( int widgetsPerMinute, int valuesPerMinute, int atOnce, int combinationsPer10Minutes, int userPerMinute, long answerMs, long answerBytes ) {
      this.widgetsPerMinute = widgetsPerMinute;
      this.valuesPerMinute = valuesPerMinute;
      this.atOnce = atOnce;
      this.combinationsPer10Minutes = combinationsPer10Minutes;
      this.userPerMinute = userPerMinute;
      this.answerMs = answerMs;
      this.answerBytes = answerBytes;
    }

    static final LiveLimits DEFAULTS = new LiveLimits( 60, 30, 4, 40, 600, 60_000, 32L << 20 );
  }

  private LiveLimits liveLimits = LiveLimits.DEFAULTS;

  /** Tests: other limits for the interactive view. */
  synchronized void setLiveLimits( LiveLimits l ) {
    this.liveLimits = l;
  }

  /**
   * Takes a turn for an interactive call ({@code kind} "widget" or "values"; "layout" counts toward the user only):
   * null when allowed (release it with {@link #liveDone}), else which limit it hit. {@code combination} is the
   * request's canonical parameters (and drill), or null; a new one counts toward the embedding's distinct combinations.
   */
  synchronized String startLive( String user, String sid, String kind, String combination ) {
    long now = clock.getAsLong();
    Deque<Long> mine = window( calls, "u\n" + user, now, 60_000L );
    if ( mine.size() >= liveLimits.userPerMinute ) {
      return "user per minute";
    }
    Deque<Long> d = null;
    if ( !"layout".equals( kind ) ) {
      d = window( calls, kind + "\n" + sid, now, 60_000L );
      if ( d.size() >= ( "values".equals( kind ) ? liveLimits.valuesPerMinute : liveLimits.widgetsPerMinute ) ) {
        return kind + " per minute";
      }
    }
    int busy = working.getOrDefault( sid, 0 );
    if ( busy >= liveLimits.atOnce ) {
      return "at once";
    }
    if ( combination != null ) {
      LinkedHashMap<String, Long> seen = combinations.computeIfAbsent( sid, k -> new LinkedHashMap<>() );
      seen.values().removeIf( t -> t <= now - 600_000L );
      if ( !seen.containsKey( combination ) && seen.size() >= liveLimits.combinationsPer10Minutes ) {
        return "parameter combinations";
      }
      seen.putIfAbsent( combination, now );
    }
    mine.addLast( now );
    if ( d != null ) {
      d.addLast( now );
    }
    working.put( sid, busy + 1 );
    return null;
  }

  synchronized void liveDone( String sid ) {
    int busy = working.getOrDefault( sid, 0 ) - 1;
    if ( busy <= 0 ) {
      working.remove( sid );
    } else {
      working.put( sid, busy );
    }
  }

  private static Deque<Long> window( Map<String, Deque<Long>> m, String key, long now, long ms ) {
    Deque<Long> d = m.computeIfAbsent( key, k -> new ArrayDeque<>() );
    while ( !d.isEmpty() && d.peekFirst() <= now - ms ) {
      d.removeFirst();
    }
    return d;
  }

  /**
   * An interactive answer kept for {@link LiveLimits#answerMs}. The key holds the user, roles and locale, the dashboard
   * file id and its saved version, and the canonical request, so a change to the dashboard, or another user, never
   * gets it.
   */
  synchronized String answer( String key ) {
    Object[] e = answers.get( key );
    if ( e == null ) {
      return null;
    }
    if ( (long) e[ 0 ] <= clock.getAsLong() - liveLimits.answerMs ) {
      answers.remove( key );
      answersSize -= ( (String) e[ 1 ] ).length();
      return null;
    }
    return (String) e[ 1 ];
  }

  synchronized void keep( String key, String json ) {
    if ( json.length() > liveLimits.answerBytes / 8 ) {
      return;
    }
    Object[] old = answers.remove( key );
    if ( old != null ) {
      answersSize -= ( (String) old[ 1 ] ).length();
    }
    answers.put( key, new Object[] { clock.getAsLong(), json } );
    answersSize += json.length();
    Iterator<Object[]> it = answers.values().iterator();
    while ( answersSize > liveLimits.answerBytes && it.hasNext() ) {
      answersSize -= ( (String) it.next()[ 1 ] ).length();
      it.remove();
    }
  }

  private void purge() {
    long now = clock.getAsLong();
    consents.values().removeIf( c -> c.expires <= now );
    usedLaunches.values().removeIf( exp -> exp <= now - EmbedTokens.SKEW_MS );
    renders.values().removeIf( d -> d.isEmpty() || d.peekLast() <= now - 60_000L );
    calls.values().removeIf( d -> d.isEmpty() || d.peekLast() <= now - 60_000L );
    combinations.values().removeIf( m -> m.values().stream().allMatch( t -> t <= now - 600_000L ) );
  }
}
