/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.crosswalkdata.platform.access.PlatformAccess;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * CWBA-821: which of the server's embed sites may show which dashboard. An administrator's file in the server's
 * settings folder (pentaho-solutions/system/studio-dashboards-settings/embed-dashboards.json), next to the signing
 * keys, outside the repository: {@code {"version":1,"restricted":[origins],"dashboards":{"<fileId>":{"path","origins"}}}}.
 *
 * <p>It can only narrow the server's list ({@code embed-host-origins}, S): a dashboard with its own list L allows
 * L ∩ S; one without allows S less the restricted sites, which show only the dashboards that name them. Keyed by the
 * repository file id, which embed tokens carry, so a rename or move keeps the list; the path is only shown.</p>
 *
 * <p>Fail closed: when the file exists but can't be read or makes no sense, no dashboard may be shown on any site,
 * the log says so once per change of the file (never what it holds), and nothing overwrites it until an
 * administrator saves new settings. Written whole (a temporary file moved into place), readable by the server's
 * account only.</p>
 */
final class EmbedDashboards {
  private static final Log LOG = LogFactory.getLog( EmbedDashboards.class );
  static final String FILE = "embed-dashboards.json";

  /** One dashboard's own list. */
  record Entry( String path, List<String> origins ) {
  }

  /** The settings as read; {@link #BROKEN} when the file can't be used. */
  record Settings( boolean broken, Set<String> restricted, Map<String, Entry> dashboards ) {
    static final Settings NONE = new Settings( false, Set.of(), Map.of() );
    static final Settings BROKEN = new Settings( true, Set.of(), Map.of() );

    /** The sites that may show this dashboard: never one outside {@code server}, nothing when broken. */
    List<String> allowed( String fileId, List<String> server ) {
      if ( broken ) {
        return List.of();
      }
      Entry own = fileId == null ? null : dashboards.get( fileId );
      List<String> out = new ArrayList<>();
      for ( String o : server ) {
        if ( own != null ? own.origins().contains( o ) : !restricted.contains( o ) ) {
          out.add( o );
        }
      }
      return out;
    }
  }

  /** A save the settings refuse, with a message for the administrator. */
  static final class Invalid extends Exception {
    Invalid( String message ) {
      super( message );
    }
  }

  private static volatile EmbedDashboards shared;

  /** The server's one store, in the settings folder. */
  static EmbedDashboards shared() {
    if ( shared == null ) {
      synchronized ( EmbedDashboards.class ) {
        if ( shared == null ) {
          shared = new EmbedDashboards( () -> java.nio.file.Paths.get( PlatformAccess.applicationContext().getSolutionPath( SettingsFile.DIR + "/" + FILE ) ) );
        }
      }
    }
    return shared;
  }

  private final Supplier<Path> file;
  private Settings cached;
  private long cachedModified = -1;
  private long cachedSize = -1;

  EmbedDashboards( Supplier<Path> file ) {
    this.file = file;
  }

  /** The settings now; {@link Settings#NONE} when there's no file, {@link Settings#BROKEN} when it can't be used. */
  synchronized Settings read() {
    Path f = file.get();
    try {
      if ( !Files.exists( f ) ) {
        cached = null;
        return Settings.NONE;
      }
      long modified = Files.getLastModifiedTime( f ).toMillis();
      long size = Files.size( f );
      if ( cached != null && modified == cachedModified && size == cachedSize ) {
        return cached;
      }
      Settings s;
      try {
        s = parse( Json.parse( Files.readString( f, StandardCharsets.UTF_8 ) ) );
      } catch ( RuntimeException e ) {
        s = Settings.BROKEN;
        LOG.error( "Studio Dashboards: the embed sites per dashboard (" + f + ") can't be read, so no dashboard may be shown on "
          + "another site until an administrator saves them again." );
      }
      cached = s;
      cachedModified = modified;
      cachedSize = size;
      return s;
    } catch ( IOException | RuntimeException e ) {
      LOG.error( "Studio Dashboards: the embed sites per dashboard (" + f + ") can't be read, so no dashboard may be shown on "
        + "another site: " + e.getClass().getSimpleName() );
      cached = null;
      return Settings.BROKEN;
    }
  }

  /**
   * Checks and saves new settings, whole. Origins must be among the server's ({@code server}); the answer is what
   * was saved.
   */
  synchronized Settings write( JsonNode in, List<String> server ) throws Invalid, IOException {
    Settings s;
    try {
      s = parse( in );
    } catch ( RuntimeException e ) {
      throw new Invalid( "Send {restricted:[sites], dashboards:{<file id>:{path, origins:[sites]}}}" );
    }
    for ( String o : s.restricted() ) {
      outside( o, server );
    }
    for ( Entry e : s.dashboards().values() ) {
      for ( String o : e.origins() ) {
        outside( o, server );
      }
    }
    Path f = file.get();
    Files.createDirectories( f.getParent() );
    Path tmp = Files.createTempFile( f.getParent(), FILE, ".tmp" );
    try {
      try {
        Files.setPosixFilePermissions( tmp, PosixFilePermissions.fromString( "rw-------" ) );
      } catch ( UnsupportedOperationException e ) {
        // not a POSIX file system (Windows): the folder's own permissions apply
      }
      Files.writeString( tmp, json( s ).toString(), StandardCharsets.UTF_8 );
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
    cached = null;
    return s;
  }

  private static void outside( String o, List<String> server ) throws Invalid {
    if ( !server.contains( o ) ) {
      throw new Invalid( o + " isn't one of the server's embed sites (embed-host-origins), so it can't be allowed for a dashboard." );
    }
  }

  /** Strict: anything unexpected makes the whole file unusable, so it can't allow more than meant. */
  static Settings parse( JsonNode n ) {
    if ( !n.isObject() || n.path( "version" ).asInt( 1 ) != 1 ) {
      throw new IllegalArgumentException( "not version 1" );
    }
    Set<String> restricted = new LinkedHashSet<>( origins( n.path( "restricted" ) ) );
    Map<String, Entry> dashboards = new LinkedHashMap<>();
    JsonNode d = n.path( "dashboards" );
    if ( !d.isMissingNode() && !d.isObject() ) {
      throw new IllegalArgumentException( "dashboards" );
    }
    for ( java.util.Iterator<Map.Entry<String, JsonNode>> it = d.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      if ( e.getKey().isBlank() || !e.getValue().isObject() ) {
        throw new IllegalArgumentException( "dashboard entry" );
      }
      String path = e.getValue().path( "path" ).asText( "" );
      dashboards.put( e.getKey(), new Entry( path, origins( e.getValue().path( "origins" ) ) ) );
    }
    return new Settings( false, Collections.unmodifiableSet( restricted ), Collections.unmodifiableMap( dashboards ) );
  }

  private static List<String> origins( JsonNode a ) {
    if ( a.isMissingNode() ) {
      return List.of();
    }
    if ( !a.isArray() ) {
      throw new IllegalArgumentException( "origins" );
    }
    List<String> out = new ArrayList<>();
    for ( JsonNode o : a ) {
      List<String> one = o.isTextual() ? EmbedHosts.origins( o.asText() ) : List.of();
      if ( one.size() != 1 ) {
        throw new IllegalArgumentException( "origin" );
      }
      if ( !out.contains( one.get( 0 ) ) ) {
        out.add( one.get( 0 ) );
      }
    }
    return List.copyOf( out );
  }

  static ObjectNode json( Settings s ) {
    ObjectNode n = Json.MAPPER.createObjectNode().put( "version", 1 );
    ArrayNode r = n.putArray( "restricted" );
    s.restricted().forEach( r::add );
    ObjectNode d = n.putObject( "dashboards" );
    s.dashboards().forEach( ( id, e ) -> {
      ObjectNode one = d.putObject( id ).put( "path", e.path() );
      ArrayNode o = one.putArray( "origins" );
      e.origins().forEach( o::add );
    } );
    return n;
  }
}
