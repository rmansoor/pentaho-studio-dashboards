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

  /**
   * A grant: for a service identity ({@code person} null, CWBA-819), or for a named person (CWBA-836), who must approve
   * it before it does anything.
   */
  record Grant( String id, String identity, List<Dashboard> dashboards, List<String> origins, int maxHours, long expires,
                List<String> ips, String createdBy, long created, Map<String, Key> keys, Person person ) {
    /** A service identity's grant (CWBA-819). */
    Grant( String id, String identity, List<Dashboard> dashboards, List<String> origins, int maxHours, long expires,
           List<String> ips, String createdBy, long created, Map<String, Key> keys ) {
      this( id, identity, dashboards, origins, maxHours, expires, ips, createdBy, created, keys, null );
    }

    boolean forPerson() {
      return person != null;
    }

    boolean has( String fileId ) {
      return dashboards.stream().anyMatch( d -> d.fileId().equals( fileId ) );
    }

    int liveKeys( long now ) {
      return (int) keys.values().stream().filter( k -> k.live( now ) ).count();
    }

    Grant with( Map<String, Key> newKeys ) {
      return new Grant( id, identity, dashboards, origins, maxHours, expires, ips, createdBy, created,
        Collections.unmodifiableMap( new LinkedHashMap<>( newKeys ) ), person );
    }

    Grant with( Person newPerson ) {
      return new Grant( id, identity, dashboards, origins, maxHours, expires, ips, createdBy, created, keys, newPerson );
    }
  }

  // ---- CWBA-836: grants for a named person

  /** Pending requests one person may have at once, so their status page can't be flooded. */
  static final int MAX_PENDING_PER_PERSON = 20;
  /** A request nobody answers lapses after this many days. */
  static final int REQUEST_DAYS = 14;
  /** What the approval HMAC is for, so the pepper's API-key hashes can never pass as one. */
  static final String APPROVAL_LABEL = "helix-embed-person-approval-v1";
  /** The approval key is HMAC(pepper, this): API-key hashing and approvals never share a raw key. */
  static final String APPROVAL_KEY_LABEL = "embed-approval-v1";

  /** Where a person grant stands, as saved. Lapsed isn't saved: it is a request older than {@link #REQUEST_DAYS}. */
  enum State {
    REQUESTED, APPROVED, DECLINED, ENDED;

    String json() {
      return name().toLowerCase( Locale.ROOT );
    }

    static State of( String s ) {
      for ( State x : values() ) {
        if ( x.json().equals( s ) ) {
          return x;
        }
      }
      throw new IllegalArgumentException( "state" );
    }
  }

  /** Where a grant stands now, all checks done: what the checks and the pages go by. */
  enum Standing { SERVICE, REQUESTED, APPROVED, DECLINED, ENDED, LAPSED }

  /**
   * What a person approved: who, the dashboards (file ids), the sites, the session length, the end date and the caller
   * addresses, each list sorted.
   */
  record Scope( String identity, List<String> fileIds, List<String> origins, int maxHours, long expires, List<String> ips ) {
    static Scope of( Grant g ) {
      return new Scope( g.identity(), sorted( g.dashboards().stream().map( Dashboard::fileId ).toList() ), sorted( g.origins() ),
        g.maxHours(), g.expires(), sorted( g.ips() ) );
    }

    /**
     * Whether the grant as it is now stays within what was approved: the same person, no new dashboard, site or address,
     * no longer sessions, no later end. Narrowing needs no new approval; anything wider does.
     */
    boolean covers( Scope now ) {
      return identity.equals( now.identity ) && fileIds.containsAll( now.fileIds ) && origins.containsAll( now.origins )
        && ips.containsAll( now.ips ) && !now.ips.isEmpty() && now.maxHours <= maxHours && now.expires <= expires;
    }

    private static List<String> sorted( List<String> l ) {
      return l.stream().sorted().distinct().toList();
    }
  }

  /**
   * One approval: when, what was approved, each dashboard's last-modified time then (for the audit), and an HMAC of all
   * that under the pepper, so an approval can't be written by hand.
   */
  record Approval( long at, Scope scope, Map<String, Long> modified, String mac ) {
  }

  /** A person grant's own part: where it stands, since when it waits, its approval, and how it ended. */
  record Person( State state, long requested, Approval approval, long ended, String endedReason ) {
    static Person request( long now ) {
      return new Person( State.REQUESTED, now, null, 0, "" );
    }
  }

  record Settings( boolean broken, Map<String, Grant> grants ) {
    static final Settings NONE = new Settings( false, Map.of() );
    static final Settings BROKEN = new Settings( true, Map.of() );

    boolean anyKeys() {
      return grants.values().stream().anyMatch( g -> !g.keys().isEmpty() );
    }

    /** Keys or approvals: either stops working without the pepper, so it is never made again by itself. */
    boolean anyKeysOrApprovals() {
      return anyKeys() || grants.values().stream().anyMatch( g -> g.forPerson() && g.person().approval() != null );
    }

    Settings with( Grant g ) {
      Map<String, Grant> all = new LinkedHashMap<>( grants );
      all.put( g.id(), g );
      return new Settings( false, Collections.unmodifiableMap( all ) );
    }

    /** Without the requests that lapsed: they are dropped with the next save. */
    Settings withoutLapsed( long now ) {
      Map<String, Grant> all = new LinkedHashMap<>();
      grants.forEach( ( id, g ) -> {
        if ( !lapsed( g, now ) ) {
          all.put( id, g );
        }
      } );
      return new Settings( broken, Collections.unmodifiableMap( all ) );
    }
  }

  static boolean lapsed( Grant g, long now ) {
    return g.forPerson() && g.person().state() == State.REQUESTED && now - g.person().requested() > REQUEST_DAYS * DAY;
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
          Supplier<Path> dir = () -> java.nio.file.Paths.get( PlatformAccess.applicationContext().getSolutionPath( SettingsFile.DIR ) );
          shared = new EmbedGrants( () -> dir.get().resolve( FILE ), () -> dir.get().resolve( PEPPER ) );
        }
      }
    }
    return shared;
  }

  /** How old the grants file must be before its cached copy is trusted: more than the coarsest file clock (FAT, 2 s). */
  static final long CACHE_SETTLE_MS = 3_000;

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
      // a file changed within the clock's resolution can look unchanged (same time and size): trusted only once it is
      // older than that, so a quick hand edit or a second save in the same second is never missed
      if ( cached != null && modified == cachedModified && size == cachedSize
        && System.currentTimeMillis() - modified > CACHE_SETTLE_MS ) {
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

  // ---- CWBA-836: where a person grant stands, and its changes

  /**
   * Where a grant stands now. A person grant counts as approved only while its approval's HMAC checks out under the
   * pepper and the grant stays within what was approved; otherwise it is a request again (fail closed).
   */
  Standing standing( Grant g, long now ) {
    if ( !g.forPerson() ) {
      return Standing.SERVICE;
    }
    Person p = g.person();
    switch ( p.state() ) {
      case DECLINED:
        return Standing.DECLINED;
      case ENDED:
        return Standing.ENDED;
      case APPROVED:
        if ( approvalHolds( g ) ) {
          return Standing.APPROVED;
        }
        return Standing.REQUESTED;
      default:
        return lapsed( g, now ) ? Standing.LAPSED : Standing.REQUESTED;
    }
  }

  private boolean approvalHolds( Grant g ) {
    Approval a = g.person().approval();
    if ( a == null ) {
      return false;
    }
    byte[] pepper = pepper();
    if ( pepper == null ) {
      return false;
    }
    byte[] kept;
    try {
      kept = Base64.getDecoder().decode( a.mac() );
    } catch ( IllegalArgumentException e ) {
      kept = new byte[ 0 ];
    }
    if ( !MessageDigest.isEqual( kept, approvalMac( pepper, g.id(), a ) ) ) {
      LOG.warn( "Studio Dashboards: the approval of embed grant " + g.id() + " doesn't verify, so it counts as a request again." );
      return false;
    }
    if ( !a.scope().covers( Scope.of( g ) ) ) {
      return false;
    }
    return true;
  }

  static byte[] approvalMac( byte[] pepper, String gid, Approval a ) {
    Scope sc = a.scope();
    ObjectNode n = Json.MAPPER.createObjectNode().put( "label", APPROVAL_LABEL ).put( "grant", gid ).put( "at", a.at() )
      .put( "identity", sc.identity() );
    // sorted here too, whatever order the file has them in
    sc.fileIds().stream().sorted().forEach( n.putArray( "fileIds" )::add );
    sc.origins().stream().sorted().forEach( n.putArray( "origins" )::add );
    n.put( "maxHours", sc.maxHours() ).put( "expires", sc.expires() );
    sc.ips().stream().sorted().forEach( n.putArray( "ips" )::add );
    ObjectNode m = n.putObject( "modified" );
    new java.util.TreeMap<>( a.modified() ).forEach( m::put );
    try {
      Mac mac = Mac.getInstance( "HmacSHA256" );
      mac.init( new SecretKeySpec( approvalKey( pepper ), "HmacSHA256" ) );
      return mac.doFinal( n.toString().getBytes( StandardCharsets.UTF_8 ) );
    } catch ( GeneralSecurityException e ) {
      throw new IllegalStateException( "HmacSHA256 is not available", e );
    }
  }

  /** The key approvals are signed with: derived from the pepper, never the pepper itself. */
  static byte[] approvalKey( byte[] pepper ) {
    try {
      Mac mac = Mac.getInstance( "HmacSHA256" );
      mac.init( new SecretKeySpec( pepper, "HmacSHA256" ) );
      return mac.doFinal( APPROVAL_KEY_LABEL.getBytes( StandardCharsets.UTF_8 ) );
    } catch ( GeneralSecurityException e ) {
      throw new IllegalStateException( "HmacSHA256 is not available", e );
    }
  }

  /**
   * Ends a person grant now and saves, read and written under one lock: for a refusal that ends it (a role that can't
   * be used, the person disabled or gone). The grant when it was ended now; null when there was nothing to end.
   */
  synchronized Grant endAndSave( String gid, String reason, long now ) {
    Settings s = read();
    Grant g = s.broken() ? null : s.grants().get( gid );
    if ( g == null || !g.forPerson() || g.person().state() == State.ENDED ) {
      return null;
    }
    try {
      write( end( s, gid, reason, now ) );
      return g;
    } catch ( Invalid | IOException e ) {
      LOG.error( "Studio Dashboards: embed grant " + gid + " should have ended (" + reason + ") but couldn't be saved: "
        + e.getClass().getSimpleName() + ". It is refused anyway." );
      return null;
    }
  }

  /**
   * Sends every approved person grant that {@code which} picks back to requested, and saves, under one lock
   * (CWBA-836): its keys and approval go, and the person must approve it again. The grants as they were before; empty
   * when nothing changed. Throws when the grants can't be read or saved, so the caller can say so.
   */
  synchronized List<Grant> backToRequestedAndSave( java.util.function.Predicate<Grant> which, long now ) throws IOException {
    Settings s = read();
    if ( s.broken() ) {
      throw new IOException( FILE + " can't be read" );
    }
    List<Grant> changed = new java.util.ArrayList<>();
    Settings out = s;
    for ( Grant g : s.grants().values() ) {
      if ( g.forPerson() && g.person().state() == State.APPROVED && which.test( g ) ) {
        out = out.with( g.with( Map.of() ).with( Person.request( now ) ) );
        changed.add( g );
      }
    }
    if ( !changed.isEmpty() ) {
      write( out );
    }
    return changed;
  }

  /**
   * Ends every person grant of {@code identity} that hasn't ended, and saves, under one lock (CWBA-836): for an account
   * that was removed, or made again under the same name. The grants as they were before.
   */
  synchronized List<Grant> endAllOfAndSave( String identity, String reason, long now ) throws IOException {
    Settings s = read();
    if ( s.broken() ) {
      throw new IOException( FILE + " can't be read" );
    }
    List<Grant> ended = new java.util.ArrayList<>();
    Settings out = s;
    for ( Grant g : s.grants().values() ) {
      if ( g.forPerson() && g.identity().equals( identity ) && g.person().state() != State.ENDED ) {
        try {
          out = end( out, g.id(), reason, now );
        } catch ( Invalid e ) {
          continue; // not a person grant: can't happen here
        }
        ended.add( g );
      }
    }
    if ( !ended.isEmpty() ) {
      write( out );
    }
    return ended;
  }

  /** Whether any person grant is approved now: what a missed account change could leave standing. */
  boolean anyApprovedPersonGrant( Settings s ) {
    return s.grants().values().stream().anyMatch( g -> g.forPerson() && g.person().state() == State.APPROVED );
  }

  /** The person grants waiting for {@code identity} now. */
  int pending( Settings s, String identity, long now ) {
    return (int) s.grants().values().stream()
      .filter( g -> g.forPerson() && g.identity().equals( identity ) && standing( g, now ) == Standing.REQUESTED ).count();
  }

  /**
   * A new request for a person, or a person grant changed so it needs approval again: it waits, with no keys. Refused
   * without caller addresses, or when the person already has {@link #MAX_PENDING_PER_PERSON} requests waiting.
   */
  Settings request( Settings s, Grant g, long now ) throws Invalid {
    if ( g.ips().isEmpty() ) {
      throw new Invalid( "A grant for a person needs the addresses the site's server calls from" );
    }
    Grant old = s.grants().get( g.id() );
    boolean alreadyWaiting = old != null && old.forPerson() && standing( old, now ) == Standing.REQUESTED;
    if ( !alreadyWaiting && pending( s, g.identity(), now ) >= MAX_PENDING_PER_PERSON ) {
      throw new Invalid( "This person already has " + MAX_PENDING_PER_PERSON + " requests waiting" );
    }
    return s.with( g.with( Map.of() ).with( Person.request( now ) ) );
  }

  /**
   * The person approves a waiting grant: what it is now is signed, with each dashboard's last-modified time. Only the
   * person named may approve it, and only while it waits.
   */
  synchronized Settings approve( Settings s, String gid, String person, Map<String, Long> modified, long now )
    throws Invalid, IOException {
    Grant g = waitingFor( s, gid, person, now );
    byte[] pepper = pepperForNew( s );
    Approval unsigned = new Approval( now, Scope.of( g ), Map.copyOf( modified ), "" );
    Approval a = new Approval( now, unsigned.scope(), unsigned.modified(),
      Base64.getEncoder().encodeToString( approvalMac( pepper, gid, unsigned ) ) );
    return s.with( g.with( new Person( State.APPROVED, g.person().requested(), a, 0, "" ) ) );
  }

  /** The person declines a waiting grant. */
  Settings decline( Settings s, String gid, String person, long now ) throws Invalid {
    Grant g = waitingFor( s, gid, person, now );
    return s.with( g.with( Map.of() ).with( new Person( State.DECLINED, g.person().requested(), null, now, "declined" ) ) );
  }

  /** A person grant ends for good: its keys go at once. Ending it again changes nothing. */
  Settings end( Settings s, String gid, String reason, long now ) throws Invalid {
    Grant g = s.grants().get( gid );
    if ( g == null || !g.forPerson() ) {
      throw new Invalid( "There's no such grant" );
    }
    if ( g.person().state() == State.ENDED ) {
      return s;
    }
    return s.with( g.with( Map.of() ).with( new Person( State.ENDED, g.person().requested(), null, now, reason ) ) );
  }

  private Grant waitingFor( Settings s, String gid, String person, long now ) throws Invalid {
    Grant g = s.grants().get( gid );
    if ( g == null || !g.forPerson() || !g.identity().equals( person ) ) {
      throw new Invalid( "There's no such request" );
    }
    if ( standing( g, now ) != Standing.REQUESTED ) {
      throw new Invalid( "This request isn't waiting any more" );
    }
    return g;
  }

  /** The pepper, made when there is none yet and nothing depends on one; refused when one was lost. */
  private byte[] pepperForNew( Settings s ) throws Invalid, IOException {
    byte[] pepper = pepper();
    if ( pepper != null ) {
      return pepper;
    }
    Path pf = pepperFile.get();
    if ( s.anyKeysOrApprovals() || Files.exists( pf ) ) {
      // never made again by itself: keys and approvals made with the old one would stop working without anyone knowing why
      throw new Invalid( "The API key pepper file (" + PEPPER + ") is missing or unreadable, so no key works. Restore it from a "
        + "backup, or revoke every key and then make new ones." );
    }
    return createPepper( pf );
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
    if ( g.forPerson() && standing( g, now ) != Standing.APPROVED ) {
      // CWBA-836: a person grant has keys only while the person's approval holds
      throw new Invalid( g.identity() + " hasn't approved this grant, so it can't have API keys" );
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
    byte[] pepper = pepperForNew( s );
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
      Person person;
      String kind = g.path( "kind" ).asText( "service" );
      if ( "service".equals( kind ) && !g.has( "person" ) ) {
        person = null;
      } else if ( "person".equals( kind ) ) {
        person = person( g.path( "person" ) );
      } else {
        throw new IllegalArgumentException( "kind" );
      }
      grants.put( e.getKey(), new Grant( e.getKey(), text( g, "identity" ), List.copyOf( dashboards ), List.copyOf( origins ), maxHours,
        number( g, "expires" ), List.copyOf( ips ), g.path( "createdBy" ).asText( "" ), g.path( "created" ).asLong( 0 ),
        Collections.unmodifiableMap( keys ), person ) );
    }
    return new Settings( false, Collections.unmodifiableMap( grants ) );
  }

  /** A person grant's part, strictly: an approval exactly when it is approved. */
  private static Person person( JsonNode n ) {
    if ( !n.isObject() ) {
      throw new IllegalArgumentException( "person" );
    }
    State state = State.of( text( n, "state" ) );
    JsonNode an = n.path( "approval" );
    Approval approval = null;
    if ( state == State.APPROVED ) {
      if ( !an.isObject() ) {
        throw new IllegalArgumentException( "approval" );
      }
      JsonNode sc = an.path( "scope" );
      if ( !sc.isObject() ) {
        throw new IllegalArgumentException( "scope" );
      }
      Map<String, Long> modified = new java.util.TreeMap<>();
      JsonNode mn = an.path( "modified" );
      if ( !mn.isObject() ) {
        throw new IllegalArgumentException( "modified" );
      }
      mn.fields().forEachRemaining( m -> modified.put( m.getKey(), number( mn, m.getKey() ) ) );
      int maxHours = sc.path( "maxHours" ).asInt( 0 );
      if ( maxHours < 1 || maxHours > EmbedResource.MAX_HOURS ) {
        throw new IllegalArgumentException( "maxHours" );
      }
      approval = new Approval( number( an, "at" ), new Scope( text( sc, "identity" ), texts( sc.path( "fileIds" ) ),
        texts( sc.path( "origins" ) ), maxHours, number( sc, "expires" ), texts( sc.path( "ips" ) ) ),
        Collections.unmodifiableMap( modified ), text( an, "mac" ) );
    } else if ( !an.isMissingNode() ) {
      throw new IllegalArgumentException( "approval" );
    }
    return new Person( state, number( n, "requested" ), approval, n.path( "ended" ).asLong( 0 ), n.path( "endedReason" ).asText( "" ) );
  }

  private static List<String> texts( JsonNode a ) {
    List<String> out = new ArrayList<>();
    for ( JsonNode x : array( a ) ) {
      if ( !x.isTextual() || x.asText().isBlank() ) {
        throw new IllegalArgumentException( "text" );
      }
      out.add( x.asText() );
    }
    return List.copyOf( out );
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
      if ( g.forPerson() ) {
        Person p = g.person();
        one.put( "kind", "person" );
        ObjectNode pn = one.putObject( "person" ).put( "state", p.state().json() ).put( "requested", p.requested() );
        if ( p.ended() > 0 ) {
          pn.put( "ended", p.ended() ).put( "endedReason", p.endedReason() );
        }
        Approval a = p.approval();
        if ( a != null ) {
          ObjectNode an = pn.putObject( "approval" ).put( "at", a.at() );
          Scope sc = a.scope();
          ObjectNode sn = an.putObject( "scope" ).put( "identity", sc.identity() );
          sc.fileIds().forEach( sn.putArray( "fileIds" )::add );
          sc.origins().forEach( sn.putArray( "origins" )::add );
          sn.put( "maxHours", sc.maxHours() ).put( "expires", sc.expires() );
          sc.ips().forEach( sn.putArray( "ips" )::add );
          ObjectNode mn = an.putObject( "modified" );
          new java.util.TreeMap<>( a.modified() ).forEach( mn::put );
          an.put( "mac", a.mac() );
        }
      }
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
