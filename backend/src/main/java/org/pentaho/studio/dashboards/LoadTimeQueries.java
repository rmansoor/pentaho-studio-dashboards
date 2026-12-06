package org.pentaho.studio.dashboards;

import org.pentaho.platform.api.engine.IUserRoleListService;
import java.util.function.Predicate;
import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.platform.api.data.IDBDatasourceService;
import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAce;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.api.repository2.unified.data.simple.SimpleRepositoryFileData;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.studio.util.Json;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Administrators' load-time queries (CWBA-189): named SQL queries, each on a Pentaho database connection, whose
 * single value is when a data source was last loaded (e.g. {@code SELECT MAX(LOAD_TS) FROM ETL_AUDIT}).
 *
 * <p>The SQL never lives in a dashboard: anyone who can edit a dashboard file could otherwise run any SQL on any
 * connection. Administrators keep the queries in the repository at {@link #PATH} (under /etc, written only after an
 * administrator check), and a dashboard names one by id. Each run is read-only, a single SELECT (or WITH ... SELECT),
 * one row, with a timeout.</p>
 */
final class LoadTimeQueries {
  private static final org.apache.commons.logging.Log LOG = org.apache.commons.logging.LogFactory.getLog( LoadTimeQueries.class );

  static final String FOLDER = "/etc/studio-dashboards";
  static final String PATH = FOLDER + "/load-time-queries.json";
  /** Seconds a load-time query may run. */
  static final int TIMEOUT_SECONDS = 10;
  static final int MAX_QUERIES = 100;
  static final int MAX_SQL = 4000;
  private static final Pattern ID = Pattern.compile( "[A-Za-z0-9][A-Za-z0-9_-]{0,39}" );
  private static final Pattern STARTS_AS_QUERY = Pattern.compile( "(?is)^(select|with)\\b.*" );

  private LoadTimeQueries() {
  }

  /** One administrator-defined query. */
  static final class Query {
    final String id;
    final String name;
    final String connection;
    final String sql;

    Query( String id, String name, String connection, String sql ) {
      this.id = id;
      this.name = name;
      this.connection = connection;
      this.sql = sql;
    }

    /** What any user may see: everything but the SQL, which only administrators get. */
    Map<String, Object> toJson( boolean withSql ) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put( "id", id );
      m.put( "name", name );
      m.put( "connection", connection );
      if ( withSql ) {
        m.put( "sql", sql );
      }
      return m;
    }
  }

  /** Where the list is kept: the repository on the server, a string in tests. */
  interface Store {
    /**
     * Whether the stored list can be trusted to run: only administrators can change it. Users' dashboards run its
     * SQL, so a list someone else could have written isn't run.
     */
    default boolean trusted() throws Exception {
      return true;
    }

    String read() throws Exception;

    void write( String json ) throws Exception;
  }

  /** Opens a named Pentaho database connection: the platform's datasource service on the server. */
  interface Connections {
    Connection open( String name ) throws Exception;
  }

  /** Reads and checks the stored list; a missing file is an empty list. */
  static List<Query> list( Store store ) throws Exception {
    String json = store.read();
    return json == null || json.isBlank() ? new ArrayList<>() : parse( Json.parse( json ) );
  }

  /** {@code {"queries":[{"id","name","connection","sql"}]}}, every entry checked. */
  static List<Query> parse( JsonNode body ) {
    JsonNode qs = body.path( "queries" );
    if ( !qs.isArray() ) {
      throw new Json.BadRequest( "Send {\"queries\": [...]}" );
    }
    if ( qs.size() > MAX_QUERIES ) {
      throw new Json.BadRequest( "At most " + MAX_QUERIES + " load-time queries" );
    }
    List<Query> out = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    for ( JsonNode q : qs ) {
      Query query = new Query( Json.text( q, "id", "" ).trim(), Json.text( q, "name", "" ).trim(), Json.text( q, "connection", "" ).trim(),
        sql( Json.text( q, "sql", "" ) ) );
      if ( !ID.matcher( query.id ).matches() ) {
        throw new Json.BadRequest( "Query id '" + query.id + "': use letters, digits, - and _ (up to 40)" );
      }
      if ( !ids.add( query.id.toLowerCase( Locale.ROOT ) ) ) {
        throw new Json.BadRequest( "Two queries have the id '" + query.id + "'" );
      }
      if ( query.name.isEmpty() || query.name.length() > 100 ) {
        throw new Json.BadRequest( "Query '" + query.id + "' needs a name (up to 100 characters)" );
      }
      if ( query.connection.isEmpty() ) {
        throw new Json.BadRequest( "Query '" + query.name + "' needs a database connection" );
      }
      out.add( query );
    }
    return out;
  }

  /**
   * The SQL, checked: one SELECT (or WITH ... SELECT) statement, without a trailing semicolon. This is a guard against
   * mistakes, not the security boundary: only administrators write these, and each run is read-only.
   */
  static String sql( String raw ) {
    String s = raw == null ? "" : raw.trim();
    while ( s.endsWith( ";" ) ) {
      s = s.substring( 0, s.length() - 1 ).trim();
    }
    if ( s.isEmpty() ) {
      throw new Json.BadRequest( "Write the SQL, e.g. SELECT MAX(LOAD_TS) FROM ETL_AUDIT" );
    }
    if ( s.length() > MAX_SQL ) {
      throw new Json.BadRequest( "The SQL is longer than " + MAX_SQL + " characters" );
    }
    if ( !STARTS_AS_QUERY.matcher( s ).matches() ) {
      throw new Json.BadRequest( "Only a SELECT (or WITH ... SELECT) statement can be a load-time query" );
    }
    if ( s.contains( ";" ) ) {
      throw new Json.BadRequest( "Write a single statement (no ';' in the middle)" );
    }
    return s;
  }

  static Query find( List<Query> queries, String id ) {
    for ( Query q : queries ) {
      if ( q.id.equalsIgnoreCase( id ) ) {
        return q;
      }
    }
    return null;
  }

  /**
   * Runs the query with a timeout and reads the first column of the first row as a time. The connection is set
   * read-only and the transaction is rolled back, but not every database or driver enforces a read-only session; the
   * real guard is that only administrators write these queries, and a connection whose database user can only read.
   */
  static Date run( Query q, Connections connections ) throws Exception {
    try ( Connection con = connections.open( q.connection ) ) {
      if ( con == null ) {
        throw new Json.BadRequest( "There is no database connection named '" + q.connection + "'" );
      }
      // pooled connections go back to the pool: put their read-only and auto-commit settings back afterwards
      boolean readOnly = con.isReadOnly();
      boolean auto = con.getAutoCommit();
      con.setReadOnly( true );
      con.setAutoCommit( false );
      try ( Statement st = con.createStatement() ) {
        st.setQueryTimeout( TIMEOUT_SECONDS );
        st.setMaxRows( 1 );
        try ( ResultSet rs = st.executeQuery( q.sql ) ) {
          return rs.next() ? toDate( rs.getObject( 1 ) ) : null;
        }
      } finally {
        con.rollback(); // nothing to keep: a load-time query only reads
        con.setAutoCommit( auto );
        con.setReadOnly( readOnly );
      }
    }
  }

  /** A query value as a time: a timestamp or date, a java.time value, ms since 1970, or an ISO date-time string. */
  static Date toDate( Object v ) {
    if ( v == null ) {
      return null;
    }
    if ( v instanceof Date ) {
      return new Date( ( (Date) v ).getTime() );
    }
    if ( v instanceof LocalDateTime ) {
      return Date.from( ( (LocalDateTime) v ).atZone( ZoneId.systemDefault() ).toInstant() );
    }
    if ( v instanceof LocalDate ) {
      return Date.from( ( (LocalDate) v ).atStartOfDay( ZoneId.systemDefault() ).toInstant() );
    }
    if ( v instanceof java.time.OffsetDateTime ) {
      return Date.from( ( (java.time.OffsetDateTime) v ).toInstant() );
    }
    if ( v instanceof Number ) {
      long ms = ( (Number) v ).longValue();
      return ms > 0 ? new Date( ms ) : null;
    }
    return DashboardRenderer.parseLoadTime( Json.MAPPER.getNodeFactory().textNode( String.valueOf( v ).trim().replace( ' ', 'T' ) ) );
  }

  // ---------- the server's store, connections and permission ----------

  /** The administrator role: the platform's singleTenantAdminRoleName ("Administrator" by default). */
  static String adminRole() {
    String r = null;
    try {
      r = PentahoSystem.get( String.class, "singleTenantAdminRoleName", null );
    } catch ( RuntimeException e ) {
      // no such bean: the default
    }
    return r == null || r.isBlank() ? "Administrator" : r;
  }

  /** {@code current} with every entry replaced by full control for the administrator role, nothing inherited. */
  static RepositoryFileAcl adminOnly( RepositoryFileAcl current, String role ) {
    return new RepositoryFileAcl.Builder( current ).entriesInheriting( false ).clearAces()
      .ace( new RepositoryFileSid( role, RepositoryFileSid.Type.ROLE ), RepositoryFilePermission.ALL ).build();
  }

  /**
   * Whether an ACL lets only administrators in: no inherited entries, and no entries but the administrator role's.
   * No entries at all counts (CWBA-205): that is how Pentaho stores an administrators-only ACL. Administrators get in
   * implicitly, the stored ACL drops their role's entry, and the REST view adds it back for show.
   */
  static boolean isAdminOnly( RepositoryFileAcl acl, String role ) {
    if ( acl == null || acl.isEntriesInheriting() ) {
      return false;
    }
    for ( RepositoryFileAce ace : acl.getAces() ) {
      RepositoryFileSid sid = ace.getSid();
      if ( sid.getType() != RepositoryFileSid.Type.ROLE || !role.equals( sid.getName() ) ) {
        return false;
      }
    }
    return true;
  }

  /** The list in the repository, read as the system so every user's dashboards can use it. */
  static final Store REPOSITORY = adminFile( "load-time-queries.json", "Studio Dashboards load-time queries" );

  /**
   * A settings file in {@link #FOLDER}, read as the system so every user's dashboards can use it, and written with
   * its own administrator-only permissions (on the file and the folder) instead of what it would inherit from /etc:
   * whoever can write it decides what every user's dashboards do. Also used for the widget assistant (CWBA-151).
   */
  static Store adminFile( String name, String comment ) {
    String path = FOLDER + "/" + name;
    return new Store() {
      @Override
      public String read() throws Exception {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          RepositoryFile f = repo.getFile( path );
          if ( f == null ) {
            return null;
          }
          SimpleRepositoryFileData data = repo.getDataForRead( f.getId(), SimpleRepositoryFileData.class );
          try ( InputStream in = data.getInputStream() ) {
            return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
          }
        } );
      }

      /** The file and its folder have the administrator-only permissions the editor's Save gives them. */
      @Override
      public boolean trusted() throws Exception {
        return SecurityHelper.getInstance().runAsSystem( () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          RepositoryFile f = repo.getFile( path );
          RepositoryFile folder = repo.getFile( FOLDER );
          String role = adminRole();
          if ( f == null ) {
            return true;
          }
          RepositoryFileAcl fileAcl = repo.getAcl( f.getId() );
          RepositoryFileAcl folderAcl = folder == null ? null : repo.getAcl( folder.getId() );
          Predicate<String> adminUser = name -> isAdminUser( name, role );
          // with no entries, the owner still has full rights: it must be an administrator too (CWBA-205 review)
          boolean ok = isAdminOnly( fileAcl, role ) && isAdminOnly( folderAcl, role ) && ownerIsAdmin( fileAcl, role, adminUser ) && ownerIsAdmin( folderAcl, role, adminUser );
          if ( !ok ) {
            // an untrusted settings file is ignored: say why, so it never fails silently (CWBA-205)
            LOG.warn( path + " is not administrators-only, so it is ignored until an administrator saves it again (file: " + describe( fileAcl )
              + "; folder: " + describe( folderAcl ) + "; administrator role: " + role + ")" );
          }
          return ok;
        } );
      }

      @Override
      public void write( String json ) throws Exception {
        SecurityHelper.getInstance().runAsSystem( () -> {
          IUnifiedRepository repo = PentahoSystem.get( IUnifiedRepository.class );
          SimpleRepositoryFileData data = new SimpleRepositoryFileData(
            new ByteArrayInputStream( json.getBytes( StandardCharsets.UTF_8 ) ), "UTF-8", "application/json" );
          String role = adminRole();
          RepositoryFile folder = repo.getFile( FOLDER );
          if ( folder == null ) {
            RepositoryFile etc = repo.getFile( "/etc" );
            folder = repo.createFolder( etc.getId(), new RepositoryFile.Builder( "studio-dashboards" ).folder( true ).build(), "Studio Dashboards settings" );
          }
          lockDown( repo, folder, role );
          RepositoryFile f = repo.getFile( path );
          if ( f != null ) {
            repo.updateFile( f, data, comment );
          } else {
            f = repo.createFile( folder.getId(), new RepositoryFile.Builder( name ).build(), data, comment );
          }
          lockDown( repo, f, role );
          return null;
        } );
      }
    };
  }

  /**
   * Whether an ACL's owner is an administrator. With no entries, the owner keeps full rights, so a file some other
   * user created (an import, a restore) mustn't pass as administrators-only (CWBA-205 review).
   */
  static boolean ownerIsAdmin( RepositoryFileAcl acl, String role, Predicate<String> adminUser ) {
    RepositoryFileSid owner = acl == null ? null : acl.getOwner();
    if ( owner == null || owner.getName() == null ) {
      return false;
    }
    return owner.getType() == RepositoryFileSid.Type.ROLE ? role.equals( owner.getName() ) : adminUser.test( owner.getName() );
  }

  /** The platform's own users (the system and the repository administrator), or a member of the administrator role. */
  static boolean isAdminUser( String name, String role ) {
    if ( SYSTEM_USERS.contains( name ) || name.equals( bean( "repositoryAdminUsername" ) ) ) {
      return true;
    }
    try {
      IUserRoleListService roles = PentahoSystem.get( IUserRoleListService.class );
      List<String> of = roles == null ? null : roles.getRolesForUser( tenant(), name );
      return of != null && of.contains( role );
    } catch ( RuntimeException e ) {
      LOG.warn( "Couldn't read the roles of " + name + ", so its files don't count as administrators-only", e );
      return false;
    }
  }

  /** This request's tenant, or the single default one. */
  private static org.pentaho.platform.api.mt.ITenant tenant() {
    org.pentaho.platform.api.mt.ITenant t = org.pentaho.platform.engine.core.system.TenantUtils.getCurrentTenant();
    return t != null ? t : new org.pentaho.platform.core.mt.Tenant( org.pentaho.platform.engine.core.system.TenantUtils.getDefaultTenant(), true );
  }

  private static final Set<String> SYSTEM_USERS = Set.of( "system", "pentahoRepoAdmin" );

  private static String bean( String name ) {
    try {
      return PentahoSystem.get( String.class, name, null );
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  /** An ACL in a log line: whether it inherits, its owner and its entries' recipients; nothing else. */
  static String describe( RepositoryFileAcl acl ) {
    if ( acl == null ) {
      return "none";
    }
    StringBuilder b = new StringBuilder( acl.isEntriesInheriting() ? "inherits" : "own" );
    if ( acl.getOwner() != null ) {
      b.append( ", owner " ).append( acl.getOwner().getName() );
    }
    for ( RepositoryFileAce ace : acl.getAces() ) {
      b.append( ", " ).append( ace.getSid().getType() ).append( ' ' ).append( ace.getSid().getName() );
    }
    return b.toString();
  }

  private static void lockDown( IUnifiedRepository repo, RepositoryFile f, String role ) {
    RepositoryFileAcl acl = repo.getAcl( f.getId() );
    if ( !isAdminOnly( acl, role ) ) {
      repo.updateAcl( adminOnly( acl, role ) );
    }
  }

  /** Pentaho's named database connections (Data Sources), through the platform's datasource service. */
  static final Connections PENTAHO_CONNECTIONS = name -> {
    IDBDatasourceService svc = PentahoSystem.getObjectFactory().get( IDBDatasourceService.class, null );
    DataSource ds = svc.getDataSource( name );
    return ds == null ? null : ds.getConnection();
  };

  /** Whether the current user administers the server (Administer Security). */
  static boolean isAdmin() {
    IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
    return policy != null && policy.isAllowed( "org.pentaho.security.administerSecurity" );
  }
}
