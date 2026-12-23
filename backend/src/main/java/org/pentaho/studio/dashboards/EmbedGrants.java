package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.studio.util.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * CWBA-819: embed grants. An administrator names a service identity (a Helix user with the Service Identity role,
 * never an administrator), the dashboards (by repository file id) and the sites, and makes API keys for the grant. A
 * host site's server sends a key to {@code embed/issue} and gets a launch token for that identity, one of those
 * dashboards and one of those sites; nothing else.
 *
 * <p>Two files in the server's settings folder, next to the signing keys, outside the repository, readable by the
 * server's account only and always written whole:</p>
 * <ul>
 * <li>{@code embed-grants.json}: {@code {"version":1,"grants":{"<gid>":{identity, dashboards:[{fileId,path}],
 * origins, maxHours, expires, ips, createdBy, created, keys:{"<keyId>":{hash, created, expires, retireAt}}}}}}. A key
 * is kept only as HMAC-SHA256(pepper, secret).</li>
 * <li>{@code embed-api-pepper}: 32 random bytes (base64), made only when the first key is made. When keys exist and
 * the pepper is missing or unreadable, every key fails closed and no new key can be made; it is never made again
 * by itself (an administrator restores it, or deletes every key first).</li>
 * </ul>
 * <p>Fail closed: a grants file that exists but can't be read or makes no sense means no grant works; the log says
 * so (never what the file holds), and nothing overwrites it until an administrator saves.</p>
 */
final class EmbedGrants {
  private static final Log LOG = LogFactory.getLog( EmbedGrants.class );
  static final String FILE = "embed-grants.json";
  static final String PEPPER = "embed-api-pepper";
  static final String PREFIX = "hxe_";

  static final int MAX_GRANTS = 50;
  static final int MAX_DASHBOARDS = 100;
  static final int MAX_SITES = 20;
  static final int MAX_IPS = 20;
  static final int MAX_LIVE_KEYS = 5;
  static final int DEFAULT_KEY_DAYS = 90;
  static final int MAX_KEY_DAYS = 365;
  static final int MAX_OVERLAP_DAYS = 7;
  static final int MAX_GRANT_DAYS = 365;
  static final long DAY = 24L * 3600 * 1000;

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Pattern KEY_ID = Pattern.compile( "[0-9a-f]{12}" );
  private static final Pattern SECRET = Pattern.compile( "[A-Za-z0-9_-]{43}" );
  private static final Pattern GRANT_ID = Pattern.compile( "[0-9a-f]{12}" );

  /** One dashboard of a grant: its file id (what counts) and where it was when saved (only shown). */
  record Dashboard( String fileId, String path ) {
  }

  /** One API key: only its hash is kept. {@code retireAt} (0: none) ends a key that another one replaced. */
  record Key( String id, String hash, long created, long expires, long retireAt ) {
    /** When the key stops working: its expiry, or its retirement when sooner. */
    long ends() {
      return retireAt > 0 ? Math.min( expires, retireAt ) : expires;
    }

    boolean live( long now ) {
      return now < ends();
    }
  }

  record Grant( String id, String identity, List<Dashboard> dashboards, List<String> origins, int maxHours, long expires,
                List<String> ips, String createdBy, long created, Map<String, Key> keys ) {
    boolean has( String fileId ) {
      return dashboards.stream().anyMatch( d -> d.fileId().equals( fileId ) );
    }

    int liveKeys( long now ) {
      return (int) keys.values().stream().filter( k -> k.live( now ) ).count();
    }

    Grant with( Map<String, Key> newKeys ) {
      return new Grant( id, identity, dashboards, origins, maxHours, expires, ips, createdBy, created,
        Collections.unmodifiableMap( new LinkedHashMap<>( newKeys ) ) );
    }
  }

  record Settings( boolean broken, Map<String, Grant> grants ) {
    static final Settings NONE = new Settings( false, Map.of() );
    static final Settings BROKEN = new Settings( true, Map.of() );

    boolean anyKeys() {
      return grants.values().stream().anyMatch( g -> !g.keys().isEmpty() );
    }
  }

  /** A save refused, with a message for the administrator. */
  static final class Invalid extends Exception {
    Invalid( String message ) {
      super( message );
    }
  }

  /** A presented key that matched: its grant and key. */
  record Match( Grant grant, Key key ) {
  }

  private static volatile EmbedGrants shared;

  static EmbedGrants shared() {
    if ( shared == null ) {
      synchronized ( EmbedGrants.class ) {
        if ( shared == null ) {
          Supplier<Path> dir = () -> java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem
            .getApplicationContext().getSolutionPath( SettingsFile.DIR ) );
          shared = new EmbedGrants( () -> dir.get().resolve( FILE ), () -> dir.get().resolve( PEPPER ) );
        }
      }
    }
    return shared;
  }

  private final Supplier<Path> file;
  private final Supplier<Path> pepperFile;
  private Settings cached;
  private long cachedModified = -1;
  private long cachedSize = -1;
  private boolean pepperWarned;

  EmbedGrants( Supplier<Path> file, Supplier<Path> pepperFile ) {
    this.file = file;
    this.pepperFile = pepperFile;
  }

  // ---- reading

  /** The grants now; {@link Settings#NONE} when there's no file, {@link Settings#BROKEN} when it can't be used. */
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
        LOG.error( "Studio Dashboards: the embed grants (" + f + ") can't be read, so no API key works until an administrator "
          + "saves the grants again." );
      }
      cached = s;
      cachedModified = modified;
      cachedSize = size;
      return s;
    } catch ( IOException | RuntimeException e ) {
      LOG.error( "Studio Dashboards: the embed grants (" + f + ") can't be read, so no API key works: " + e.getClass().getSimpleName() );
      cached = null;
      return Settings.BROKEN;
    }
  }

  /** The pepper, or null when there is none or it can't be used (then every key fails closed). */
  synchronized byte[] pepper() {
    Path f = pepperFile.get();
    try {
      if ( !Files.exists( f ) ) {
        return null;
      }
      byte[] p = Base64.getDecoder().decode( Files.readString( f, StandardCharsets.US_ASCII ).trim() );
      if ( p.length != 32 ) {
        throw new IllegalArgumentException( "length" );
      }
      pepperWarned = false;
      return p;
    } catch ( IOException | RuntimeException e ) {
      if ( !pepperWarned ) {
        pepperWarned = true;
        LOG.error( "Studio Dashboards: the embed API key pepper (" + f + ") can't be read, so no API key works." );
      }
      return null;
    }
  }

  /**
   * The grant and key for a presented key, checked in constant time; null when it is malformed, unknown, retired,
   * expired, or when the pepper or the grants can't be used. {@code why} gets the reason, for the audit log only.
   */
  Match find( String presented, long now, StringBuilder why ) {
    if ( presented == null || !presented.startsWith( PREFIX ) || presented.length() != PREFIX.length() + 12 + 1 + 43
      || presented.charAt( PREFIX.length() + 12 ) != '_' ) {
      why.append( "malformed key" );
      return null;
    }
    String id = presented.substring( PREFIX.length(), PREFIX.length() + 12 );
    String secret = presented.substring( PREFIX.length() + 13 );
    if ( !KEY_ID.matcher( id ).matches() || !SECRET.matcher( secret ).matches() ) {
      why.append( "malformed key" );
      return null;
    }
    Settings s = read();
    if ( s.broken() ) {
      why.append( "grants file unusable" );
      return null;
    }
    byte[] pepper = pepper();
    if ( pepper == null ) {
      why.append( "no pepper" );
      return null;
    }
    byte[] given = hash( pepper, secret );
    for ( Grant g : s.grants().values() ) {
      Key k = g.keys().get( id );
      if ( k == null ) {
        continue;
      }
      byte[] kept;
      try {
        kept = Base64.getDecoder().decode( k.hash() );
      } catch ( IllegalArgumentException e ) {
        why.append( "unknown key" );
        return null;
      }
      if ( !MessageDigest.isEqual( kept, given ) ) {
        why.append( "unknown key" );
        return null;
      }
      if ( !k.live( now ) ) {
        why.append( k.retireAt() > 0 && k.retireAt() <= now ? "key replaced" : "key expired" );
        return null;
      }
      return new Match( g, k );
    }
    why.append( "unknown key" );
    return null;
  }

  // ---- changing

  /** Saves the grants whole. */
  synchronized void write( Settings s ) throws IOException {
    Path f = file.get();
    Files.createDirectories( f.getParent() );
    writeWhole( f, json( s ).toString() );
    cached = null;
  }

  /** A key made: the key to show once (never kept), its id, and the settings to save. */
  record NewKey( String key, String keyId, Settings settings ) {
  }

  /**
   * A new key for a grant. With {@code replaces}, that key stops working after {@code overlapDays} (0: at once), so a
   * host can switch over. Makes the pepper only when no key exists yet anywhere.
   */
  synchronized NewKey newKey( Settings s, String gid, int days, String replaces, int overlapDays, long now ) throws Invalid, IOException {
    Grant g = s.grants().get( gid );
    if ( g == null ) {
      throw new Invalid( "There's no such grant" );
    }
    if ( days < 1 || days > MAX_KEY_DAYS ) {
      throw new Invalid( "A key lasts between 1 and " + MAX_KEY_DAYS + " days" );
    }
    Map<String, Key> keys = new LinkedHashMap<>( g.keys() );
    if ( replaces != null ) {
      Key old = keys.get( replaces );
      if ( old == null || !old.live( now ) ) {
        throw new Invalid( "The key to replace isn't in use" );
      }
      if ( overlapDays < 0 || overlapDays > MAX_OVERLAP_DAYS ) {
        throw new Invalid( "The old key may keep working for 0 to " + MAX_OVERLAP_DAYS + " days" );
      }
      keys.put( replaces, new Key( old.id(), old.hash(), old.created(), old.expires(), now + overlapDays * DAY ) );
    }
    if ( keys.values().stream().filter( k -> k.live( now ) ).count() >= MAX_LIVE_KEYS ) {
      throw new Invalid( "A grant can have at most " + MAX_LIVE_KEYS + " keys in use. Revoke one first." );
    }
    byte[] pepper = pepper();
    if ( pepper == null ) {
      Path pf = pepperFile.get();
      if ( s.anyKeys() || Files.exists( pf ) ) {
        // never made again by itself: keys made with the old one would stop working without anyone knowing why
        throw new Invalid( "The API key pepper file (" + PEPPER + ") is missing or unreadable, so no key works. Restore it from a "
          + "backup, or revoke every key and then make new ones." );
      }
      pepper = createPepper( pf );
    }
    String id = HexFormat.of().formatHex( random( 6 ) );
    String secret = Base64.getUrlEncoder().withoutPadding().encodeToString( random( 32 ) );
    keys.put( id, new Key( id, Base64.getEncoder().encodeToString( hash( pepper, secret ) ), now, now + days * DAY, 0 ) );
    Map<String, Grant> grants = new LinkedHashMap<>( s.grants() );
    grants.put( gid, g.with( keys ) );
    return new NewKey( PREFIX + id + "_" + secret, id, new Settings( false, Collections.unmodifiableMap( grants ) ) );
  }

  private static byte[] createPepper( Path f ) throws IOException {
    Files.createDirectories( f.getParent() );
    byte[] p = random( 32 );
    try {
      Files.createFile( f, PosixFilePermissions.asFileAttribute( PosixFilePermissions.fromString( "rw-------" ) ) );
    } catch ( UnsupportedOperationException e ) {
      Files.createFile( f );
    } catch ( FileAlreadyExistsException e ) {
      throw new IOException( "the pepper file appeared meanwhile" );
    }
    Files.writeString( f, Base64.getEncoder().encodeToString( p ), StandardCharsets.US_ASCII, StandardOpenOption.TRUNCATE_EXISTING );
    return p;
  }

  static String newGrantId() {
    return HexFormat.of().formatHex( random( 6 ) );
  }

  static boolean validGrantId( String id ) {
    return id != null && GRANT_ID.matcher( id ).matches();
  }

  static byte[] hash( byte[] pepper, String secret ) {
    try {
      Mac m = Mac.getInstance( "HmacSHA256" );
      m.init( new SecretKeySpec( pepper, "HmacSHA256" ) );
      return m.doFinal( secret.getBytes( StandardCharsets.US_ASCII ) );
    } catch ( GeneralSecurityException e ) {
      throw new IllegalStateException( "HmacSHA256 is not available", e );
    }
  }

  private static byte[] random( int n ) {
    byte[] b = new byte[ n ];
    RANDOM.nextBytes( b );
    return b;
  }

  private static void writeWhole( Path f, String text ) throws IOException {
    Path tmp = Files.createTempFile( f.getParent(), f.getFileName().toString(), ".tmp" );
    try {
      try {
        Files.setPosixFilePermissions( tmp, PosixFilePermissions.fromString( "rw-------" ) );
      } catch ( UnsupportedOperationException e ) {
        // not a POSIX file system (Windows): the folder's own permissions apply
      }
      Files.writeString( tmp, text, StandardCharsets.UTF_8 );
      Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
    } finally {
      Files.deleteIfExists( tmp );
    }
  }

  // ---- source addresses

  /** Whether {@code ip} is in the list (exact addresses or CIDR blocks); an empty list allows any address. */
  static boolean allowedIp( List<String> list, String ip ) {
    if ( list.isEmpty() ) {
      return true;
    }
    byte[] a = address( ip );
    if ( a == null ) {
      return false;
    }
    for ( String entry : list ) {
      int slash = entry.indexOf( '/' );
      byte[] net = address( slash < 0 ? entry : entry.substring( 0, slash ) );
      if ( net == null || net.length != a.length ) {
        continue;
      }
      int bits = slash < 0 ? a.length * 8 : Integer.parseInt( entry.substring( slash + 1 ) );
      if ( sameBits( a, net, bits ) ) {
        return true;
      }
    }
    return false;
  }

  private static boolean sameBits( byte[] a, byte[] b, int bits ) {
    for ( int i = 0; i < a.length && bits > 0; i++, bits -= 8 ) {
      int mask = bits >= 8 ? 0xff : ( 0xff << ( 8 - bits ) ) & 0xff;
      if ( ( a[ i ] & mask ) != ( b[ i ] & mask ) ) {
        return false;
      }
    }
    return true;
  }

  /** A literal IPv4 or IPv6 address, never a host name (no lookups). */
  static byte[] address( String s ) {
    if ( s == null || s.isBlank() || !s.trim().matches( "[0-9a-fA-F:.]+" ) || !( s.contains( "." ) || s.contains( ":" ) ) ) {
      return null;
    }
    try {
      return InetAddress.getByName( s.trim() ).getAddress();
    } catch ( UnknownHostException e ) {
      return null;
    }
  }

  /** One entry of an IP list as saved: an address, or address/bits; null when it isn't one. */
  static String ipEntry( String s ) {
    if ( s == null ) {
      return null;
    }
    String t = s.trim().toLowerCase( Locale.ROOT );
    int slash = t.indexOf( '/' );
    byte[] a = address( slash < 0 ? t : t.substring( 0, slash ) );
    if ( a == null ) {
      return null;
    }
    if ( slash >= 0 ) {
      String bits = t.substring( slash + 1 );
      if ( !bits.matches( "[0-9]{1,3}" ) || Integer.parseInt( bits ) > a.length * 8 ) {
        return null;
      }
    }
    return t;
  }

  // ---- the file

  /** Strict: anything unexpected makes the whole file unusable, so it can't allow more than meant. */
  static Settings parse( JsonNode n ) {
    if ( !n.isObject() || n.path( "version" ).asInt( 0 ) != 1 ) {
      throw new IllegalArgumentException( "not version 1" );
    }
    JsonNode gs = n.path( "grants" );
    if ( !gs.isObject() ) {
      throw new IllegalArgumentException( "grants" );
    }
    Map<String, Grant> grants = new LinkedHashMap<>();
    for ( java.util.Iterator<Map.Entry<String, JsonNode>> it = gs.fields(); it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      JsonNode g = e.getValue();
      if ( !validGrantId( e.getKey() ) || !g.isObject() ) {
        throw new IllegalArgumentException( "grant" );
      }
      List<Dashboard> dashboards = new ArrayList<>();
      for ( JsonNode d : array( g.path( "dashboards" ) ) ) {
        String id = text( d, "fileId" );
        dashboards.add( new Dashboard( id, d.path( "path" ).asText( "" ) ) );
      }
      List<String> origins = new ArrayList<>();
      for ( JsonNode o : array( g.path( "origins" ) ) ) {
        List<String> one = o.isTextual() ? EmbedHosts.origins( o.asText() ) : List.of();
        if ( one.size() != 1 ) {
          throw new IllegalArgumentException( "origin" );
        }
        origins.add( one.get( 0 ) );
      }
      List<String> ips = new ArrayList<>();
      for ( JsonNode ip : array( g.path( "ips" ) ) ) {
        String entry = ipEntry( ip.asText( null ) );
        if ( entry == null ) {
          throw new IllegalArgumentException( "ip" );
        }
        ips.add( entry );
      }
      Map<String, Key> keys = new LinkedHashMap<>();
      JsonNode ks = g.path( "keys" );
      if ( !ks.isObject() ) {
        throw new IllegalArgumentException( "keys" );
      }
      for ( java.util.Iterator<Map.Entry<String, JsonNode>> kt = ks.fields(); kt.hasNext(); ) {
        Map.Entry<String, JsonNode> k = kt.next();
        if ( !KEY_ID.matcher( k.getKey() ).matches() ) {
          throw new IllegalArgumentException( "key id" );
        }
        JsonNode kv = k.getValue();
        keys.put( k.getKey(), new Key( k.getKey(), text( kv, "hash" ), number( kv, "created" ), number( kv, "expires" ),
          kv.path( "retireAt" ).asLong( 0 ) ) );
      }
      int maxHours = g.path( "maxHours" ).asInt( 0 );
      if ( maxHours < 1 || maxHours > EmbedResource.MAX_HOURS ) {
        throw new IllegalArgumentException( "maxHours" );
      }
      grants.put( e.getKey(), new Grant( e.getKey(), text( g, "identity" ), List.copyOf( dashboards ), List.copyOf( origins ), maxHours,
        number( g, "expires" ), List.copyOf( ips ), g.path( "createdBy" ).asText( "" ), g.path( "created" ).asLong( 0 ),
        Collections.unmodifiableMap( keys ) ) );
    }
    return new Settings( false, Collections.unmodifiableMap( grants ) );
  }

  private static Iterable<JsonNode> array( JsonNode a ) {
    if ( !a.isArray() ) {
      throw new IllegalArgumentException( "array" );
    }
    return a;
  }

  private static String text( JsonNode n, String field ) {
    String v = n.path( field ).asText( "" );
    if ( !n.path( field ).isTextual() || v.isBlank() ) {
      throw new IllegalArgumentException( field );
    }
    return v;
  }

  private static long number( JsonNode n, String field ) {
    if ( !n.path( field ).canConvertToLong() ) {
      throw new IllegalArgumentException( field );
    }
    return n.path( field ).asLong();
  }

  static ObjectNode json( Settings s ) {
    ObjectNode n = Json.MAPPER.createObjectNode().put( "version", 1 );
    ObjectNode gs = n.putObject( "grants" );
    s.grants().forEach( ( id, g ) -> {
      ObjectNode one = gs.putObject( id ).put( "identity", g.identity() );
      ArrayNode d = one.putArray( "dashboards" );
      g.dashboards().forEach( x -> d.addObject().put( "fileId", x.fileId() ).put( "path", x.path() ) );
      ArrayNode o = one.putArray( "origins" );
      g.origins().forEach( o::add );
      one.put( "maxHours", g.maxHours() ).put( "expires", g.expires() );
      ArrayNode ips = one.putArray( "ips" );
      g.ips().forEach( ips::add );
      one.put( "createdBy", g.createdBy() ).put( "created", g.created() );
      ObjectNode ks = one.putObject( "keys" );
      g.keys().forEach( ( kid, k ) -> {
        ObjectNode kn = ks.putObject( kid ).put( "hash", k.hash() ).put( "created", k.created() ).put( "expires", k.expires() );
        if ( k.retireAt() > 0 ) {
          kn.put( "retireAt", k.retireAt() );
        }
      } );
    } );
    return n;
  }
}
