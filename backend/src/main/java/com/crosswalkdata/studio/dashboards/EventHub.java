/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Dashboard events (CWBA-159), held in memory and handed to the open dashboards that listen for them over
 * server-sent events ({@link EventsResource}). A topic says what happened:
 *
 * <ul>
 *   <li>{@code etl:<name>}: a named event, such as the nightly load finishing (a PDI job posts it at its end);
 *       dashboards whose {@code refresh.onEvent} names it refresh all their widgets;</li>
 *   <li>{@code olap:flush}: Mondrian's cache was flushed; cube widgets run again;</li>
 *   <li>{@code meta:<domain>}: a metadata domain was published, changed or removed; widgets on it run again;</li>
 *   <li>{@code file:<path>}: a repository file changed; widgets showing it run again;</li>
 *   <li>{@code live:<channel>}: one point of a live tile's stream, {@code {value, at}}.</li>
 * </ul>
 *
 * <p>The last {@value #KEPT} events are kept, so a dashboard that reconnects (EventSource sends Last-Event-ID) gets
 * what it missed. Each listener has a bounded queue; one that falls {@value #QUEUE} events behind is dropped (its
 * browser reconnects and catches up from the kept events). Nothing here checks who may listen: that is decided when a
 * listener subscribes.</p>
 */
public final class EventHub {
  static final int KEPT = 500;
  static final int QUEUE = 256;
  /** Names in topics: letters, digits, dot, dash, underscore, at most 64. */
  static final Pattern NAME = Pattern.compile( "[A-Za-z0-9._-]{1,64}" );

  /** One event: its id (increasing), topic, time and data (already JSON). */
  public static final class Event {
    final long id;
    final String topic;
    final long at;
    final String data;

    Event( long id, String topic, long at, String data ) {
      this.id = id;
      this.topic = topic;
      this.at = at;
      this.data = data;
    }
  }

  /** A listener's subscription: its topics and its queue. Close it when the stream ends. */
  public final class Listener implements AutoCloseable {
    final Set<String> topics;
    final BlockingQueue<Event> queue = new ArrayBlockingQueue<>( QUEUE );
    volatile boolean dropped;

    Listener( Set<String> topics ) {
      this.topics = topics;
    }

    /** The next event, waiting at most {@code ms}; null on time-out. Throws when the listener was dropped. */
    public Event next( long ms ) throws InterruptedException, Dropped {
      if ( dropped ) {
        throw new Dropped();
      }
      Event e = queue.poll( ms, TimeUnit.MILLISECONDS );
      if ( e == null && dropped ) {
        throw new Dropped();
      }
      return e;
    }

    @Override
    public void close() {
      listeners.remove( this );
    }
  }

  /** The listener fell too far behind and was dropped. */
  public static final class Dropped extends Exception {
    Dropped() {
      super( "fell behind" );
    }
  }

  private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
  private final Deque<Event> kept = new ArrayDeque<>();
  private long seq;
  private final java.util.function.LongSupplier clock;

  public EventHub( java.util.function.LongSupplier clock ) {
    this.clock = clock;
  }

  /** The server's hub. */
  static final EventHub INSTANCE = new EventHub( System::currentTimeMillis );

  /** Whether a topic is well formed: a known kind and a valid name (a path for file:). */
  static boolean validTopic( String topic ) {
    if ( topic == null ) {
      return false;
    }
    if ( topic.equals( "olap:flush" ) ) {
      return true;
    }
    int c = topic.indexOf( ':' );
    if ( c < 0 ) {
      return false;
    }
    String kind = topic.substring( 0, c );
    String name = topic.substring( c + 1 );
    switch ( kind ) {
      case "etl":
      case "meta":
      case "live":
        return NAME.matcher( name ).matches();
      case "file":
        return name.startsWith( "/" ) && name.length() <= 1024 && !name.contains( ".." ) && name.chars().noneMatch( ch -> ch < 32 );
      default:
        return false;
    }
  }

  /** Publishes an event to everyone listening for its topic; returns it. {@code data} is a JSON object. */
  public Event publish( String topic, String data ) {
    Event e;
    synchronized ( this ) {
      e = new Event( ++seq, topic, clock.getAsLong(), data == null ? "{}" : data );
      kept.addLast( e );
      while ( kept.size() > KEPT ) {
        kept.removeFirst();
      }
    }
    for ( Listener l : listeners ) {
      if ( l.topics.contains( topic ) && !l.queue.offer( e ) ) {
        l.dropped = true;
        listeners.remove( l );
      }
    }
    return e;
  }

  /**
   * Starts listening for {@code topics}. With {@code lastEventId} &gt; 0 (a reconnect), the kept events after it are
   * queued first, so nothing is missed in between.
   */
  public Listener listen( Set<String> topics, long lastEventId ) {
    Listener l = new Listener( Collections.unmodifiableSet( new LinkedHashSet<>( topics ) ) );
    synchronized ( this ) {
      if ( lastEventId > 0 ) {
        for ( Event e : kept ) {
          if ( e.id > lastEventId && l.topics.contains( e.topic ) ) {
            l.queue.offer( e );
          }
        }
      }
      listeners.add( l );
    }
    return l;
  }

  /** How many listen to each topic: what the source watcher needs to look at. */
  public Map<String, Integer> topicsListenedTo() {
    Map<String, Integer> m = new HashMap<>();
    for ( Listener l : listeners ) {
      for ( String t : l.topics ) {
        m.merge( t, 1, Integer::sum );
      }
    }
    return m;
  }

  public int listenerCount() {
    return listeners.size();
  }

  /** The kept events, oldest first (tests). */
  synchronized List<Event> kept() {
    return new ArrayList<>( kept );
  }
}
