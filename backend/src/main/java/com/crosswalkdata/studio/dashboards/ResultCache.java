/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.util.Json;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Server-side cache of widget query results (CWBA-161), for the batched query endpoint ({@link QueryBatch}): a
 * second open of a dashboard is answered from memory instead of running every widget's query again.
 *
 * <p><b>What a result is keyed on.</b> Everything that can change it: the query kind and its full request (catalog
 * and MDX, or domain, model, columns, filters and parameter values) and the caller's {@link Sources#scope scope},
 * which is the user name, every role the user has and the locale (or the session as well, with
 * {@code result-cache-scope=session}). Row-level security in a metadata model and Mondrian roles are decided by the
 * user and their roles, so one user is never answered with rows computed for another, and a change of roles is a
 * different key. The key is a SHA-256 of those parts, so the cache holds no query text.</p>
 *
 * <p><b>When a result is no longer served.</b></p>
 * <ul>
 *   <li>after the time to live ({@code result-cache-seconds} in settings.xml, 300 by default; 0 turns the cache
 *       off);</li>
 *   <li>when its source changes: each entry carries the {@link Sources#stamp stamp} its source had before the query
 *       ran, and a different stamp now (a Mondrian cache flush, a metadata domain published, changed or
 *       removed) makes it a miss;</li>
 *   <li>when the caller can no longer read the source ({@link Sources#canRead}, checked before every hit), so a
 *       permission taken away is not outlived by a cached result;</li>
 *   <li>when the widget asks for fresh data (a manual or timed refresh sends {@code fresh}): the query runs and its
 *       result replaces the cached one;</li>
 *   <li>when an administrator {@link #clear clears} the cache.</li>
 * </ul>
 *
 * <p>Only successful answers are kept, each at most {@code maxEntryBytes}, all of them at most {@code maxBytes};
 * the least recently used go first.</p>
 */
public final class ResultCache implements QueryBatch.Cache {
  /** What the cache needs from the server; {@link PlatformSources} on the server, a stub in tests. */
  public interface Sources {
    /**
     * Who is asking, in every way that changes a result (user, roles, locale...), or null when nobody is signed in
     * (nothing is cached or served then).
     */
    String scope();

    /**
     * The current stamp of the source this query reads (its Mondrian catalog, its metadata domain), which changes
     * whenever the source is flushed or changed; null when it can't be known, and the query is then neither served
     * from nor kept in the cache.
     */
    String stamp( String extension, JsonNode request );

    /** Whether the caller may still read the query's source. */
    boolean canRead( String extension, JsonNode request );
  }

  /** The limits, read from settings.xml on each use so a change applies without a restart. */
  public static final class Settings {
    final long ttlMs;
    final long maxBytes;
    final long maxEntryBytes;

    public Settings( long ttlMs, long maxBytes, long maxEntryBytes ) {
      this.ttlMs = ttlMs;
      this.maxBytes = maxBytes;
      this.maxEntryBytes = maxEntryBytes;
    }

    boolean on() {
      return ttlMs > 0 && maxBytes > 0 && maxEntryBytes > 0;
    }
  }

  private static final class Entry {
    final String result;
    final String stamp;
    final long at;
    final long bytes;

    Entry( String result, String stamp, long at ) {
      this.result = result;
      this.stamp = stamp;
      this.at = at;
      this.bytes = bytesOf( result );
    }
  }

  private final Sources sources;
  private final Supplier<Settings> settings;
  private final LongSupplier clock;
  /** access order: the eldest is the least recently used */
  private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>( 64, 0.75f, true );
  private long bytes;
  private long hits;
  private long misses;

  public ResultCache( Sources sources, Supplier<Settings> settings, LongSupplier clock ) {
    this.sources = sources;
    this.settings = settings;
    this.clock = clock;
  }

  /** Roughly what a string holds in memory. */
  static long bytesOf( String s ) {
    return 2L * s.length() + 64;
  }

  @Override
  public QueryBatch.Cache.Lookup lookup( String extension, String request, boolean fresh ) {
    Settings s = settings.get();
    if ( s == null || !s.on() ) {
      return null;
    }
    String scope = sources.scope();
    if ( scope == null ) {
      return null;
    }
    JsonNode req;
    try {
      req = Json.parse( request );
    } catch ( RuntimeException e ) {
      return null;
    }
    // the stamp is read before the query runs: a flush while it runs leaves the entry with the old stamp, a miss
    String stamp = sources.stamp( extension, req );
    if ( stamp == null ) {
      return null;
    }
    String key = key( scope, extension, request );
    long now = clock.getAsLong();
    Entry hit = null;
    if ( !fresh ) {
      Entry e;
      synchronized ( this ) {
        e = entries.get( key );
        if ( e != null && ( !e.stamp.equals( stamp ) || now - e.at >= s.ttlMs ) ) {
          remove( key );
          e = null;
        }
      }
      // asked outside the lock: it may read the repository
      if ( e != null && sources.canRead( extension, req ) ) {
        hit = e;
      }
    }
    synchronized ( this ) {
      if ( hit != null ) {
        hits++;
      } else {
        misses++;
      }
    }
    Entry found = hit;
    return new QueryBatch.Cache.Lookup() {
      @Override
      public String result() {
        return found == null ? null : found.result;
      }

      @Override
      public long cachedAt() {
        return found == null ? 0 : found.at;
      }

      @Override
      public void store( String result ) {
        if ( result == null || result.isBlank() ) {
          return;
        }
        put( key, new Entry( result, stamp, now ) );
      }
    };
  }

  private synchronized void put( String key, Entry e ) {
    Settings s = settings.get();
    if ( s == null || !s.on() || e.bytes > s.maxEntryBytes ) {
      return;
    }
    remove( key );
    entries.put( key, e );
    bytes += e.bytes;
    for ( Iterator<Map.Entry<String, Entry>> i = entries.entrySet().iterator(); bytes > s.maxBytes && i.hasNext(); ) {
      bytes -= i.next().getValue().bytes;
      i.remove();
    }
  }

  private void remove( String key ) {
    Entry old = entries.remove( key );
    if ( old != null ) {
      bytes -= old.bytes;
    }
  }

  /** Drops every entry (an administrator's flush). */
  public synchronized void clear() {
    entries.clear();
    bytes = 0;
  }

  /** {@code {entries, bytes, hits, misses}}, for administrators. */
  public synchronized Map<String, Object> stats() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put( "entries", entries.size() );
    m.put( "bytes", bytes );
    m.put( "hits", hits );
    m.put( "misses", misses );
    return m;
  }

  /** SHA-256 of the parts, each prefixed by its length so no two different sets of parts can run together. */
  static String key( String... parts ) {
    try {
      MessageDigest md = MessageDigest.getInstance( "SHA-256" );
      for ( String p : parts ) {
        byte[] b = p.getBytes( StandardCharsets.UTF_8 );
        md.update( ( b.length + ":" ).getBytes( StandardCharsets.UTF_8 ) );
        md.update( b );
      }
      return HexFormat.of().formatHex( md.digest() );
    } catch ( NoSuchAlgorithmException e ) {
      throw new IllegalStateException( e );
    }
  }
}
