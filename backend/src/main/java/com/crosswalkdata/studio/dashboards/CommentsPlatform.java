/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.email.IEmailService;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.api.repository2.unified.IUnifiedRepository;
import org.pentaho.platform.api.repository2.unified.RepositoryFile;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAce;
import org.pentaho.platform.api.repository2.unified.RepositoryFileAcl;
import org.pentaho.platform.api.repository2.unified.RepositoryFilePermission;
import org.pentaho.platform.api.repository2.unified.RepositoryFileSid;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.security.SecurityHelper;
import org.pentaho.platform.util.Emailer;
import org.pentaho.studio.common.UserEmail;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** {@link CommentsResource.Platform} on the server: the repository, users and roles, email and the plugins' queries. */
class CommentsPlatform implements CommentsResource.Platform {
  private static final Log LOG = LogFactory.getLog( CommentsPlatform.class );

  @Override
  public String user() {
    IPentahoSession s = PentahoSessionHolder.getSession();
    return s == null || s.getName() == null ? null : s.getName();
  }

  @Override
  public boolean admin() {
    return LoadTimeQueries.isAdmin();
  }

  static boolean dashboardPath( String path ) {
    return path != null && path.startsWith( "/" ) && path.endsWith( ".xboard" ) && path.length() <= 1024 && !path.contains( ".." );
  }

  @Override
  public CommentsResource.Dashboard open( String path ) {
    if ( !dashboardPath( path ) ) {
      return null;
    }
    try {
      RepositoryFile f = repo().getFile( path ); // as the caller: null when they can't read it
      if ( f == null || f.isFolder() ) {
        return null;
      }
      JsonNode json = DashboardRenderer.readRepositoryJson( path );
      String title = f.getTitle() == null || f.getTitle().isBlank() ? f.getName() : f.getTitle();
      return new CommentsResource.Dashboard( String.valueOf( f.getId() ), path, title, json );
    } catch ( Exception e ) {
      LOG.debug( "Studio Dashboards comments: couldn't open " + path, e );
      return null;
    }
  }

  @Override
  public CommentsResource.Dashboard openById( String fileId ) {
    try {
      RepositoryFile f = repo().getFileById( fileId );
      return f == null ? null : open( f.getPath() );
    } catch ( RuntimeException e ) {
      return null;
    }
  }

  @Override
  public boolean canManage( String path ) {
    try {
      return repo().hasAccess( path, EnumSet.of( RepositoryFilePermission.ACL_MANAGEMENT ) );
    } catch ( RuntimeException e ) {
      return false;
    }
  }

  @Override
  public List<String> users() {
    try {
      List<String> all = asSystem( () -> PentahoSystem.get( IUserRoleListService.class ).getAllUsers() );
      return all == null ? List.of() : all;
    } catch ( Exception e ) {
      LOG.warn( "Studio Dashboards comments: couldn't list the users", e );
      return List.of();
    }
  }

  /**
   * Whether the user can read the file: an administrator, its owner, or a user or one of their roles (the authenticated
   * role included) with read in the file's effective permissions. Read as the system, so the caller's own access to the
   * permissions doesn't matter; fails closed.
   */
  @Override
  public boolean canRead( String fileId, String user ) {
    try {
      return asSystem( () -> {
        if ( LoadTimeQueries.isAdminUser( user, LoadTimeQueries.adminRole() ) ) {
          return true;
        }
        IUnifiedRepository repo = repo();
        RepositoryFileAcl acl = repo.getAcl( fileId );
        if ( acl == null ) {
          return false;
        }
        if ( acl.getOwner() != null && acl.getOwner().getType() == RepositoryFileSid.Type.USER && user.equals( acl.getOwner().getName() ) ) {
          return true;
        }
        Set<String> roles = new HashSet<>();
        List<String> of = PentahoSystem.get( IUserRoleListService.class ).getRolesForUser( LoadTimeQueries.tenant(), user );
        if ( of != null ) {
          roles.addAll( of );
        }
        roles.add( authenticatedRole() );
        List<RepositoryFileAce> aces = repo.getEffectiveAces( fileId );
        return readable( aces == null ? List.of() : aces, user, roles );
      } );
    } catch ( Exception e ) {
      LOG.debug( "Studio Dashboards comments: couldn't check whether " + user + " reads " + fileId, e );
      return false;
    }
  }

  static boolean readable( List<RepositoryFileAce> aces, String user, Set<String> roles ) {
    for ( RepositoryFileAce ace : aces ) {
      EnumSet<RepositoryFilePermission> p = ace.getPermissions();
      if ( !p.contains( RepositoryFilePermission.READ ) && !p.contains( RepositoryFilePermission.ALL ) ) {
        continue;
      }
      RepositoryFileSid sid = ace.getSid();
      if ( sid.getType() == RepositoryFileSid.Type.USER ? user.equals( sid.getName() ) : roles.contains( sid.getName() ) ) {
        return true;
      }
    }
    return false;
  }

  private static String authenticatedRole() {
    try {
      String r = PentahoSystem.get( String.class, "singleTenantAuthenticatedAuthorityName", null );
      return r == null || r.isBlank() ? "Authenticated" : r;
    } catch ( RuntimeException e ) {
      return "Authenticated";
    }
  }

  /** The address from the shared lookup in studio-common (Lane D3, CWBA-158), the same one alerts use. */
  @Override
  public String email( String user ) {
    try {
      return UserEmail.of( user );
    } catch ( RuntimeException e ) {
      LOG.debug( "Studio Dashboards comments: couldn't find an address for " + user, e );
      return null;
    }
  }

  @Override
  public CommentsResource.Mail mail() {
    IEmailService service = PentahoSystem.get( IEmailService.class, "IEmailService", PentahoSessionHolder.getSession() );
    if ( service == null || !service.isValid() ) {
      return null;
    }
    return ( to, subject, body ) -> {
      Emailer e = new Emailer();
      if ( !e.setup() ) {
        throw new IllegalStateException( "the server's email settings couldn't be read" );
      }
      e.setTo( to );
      e.setSubject( subject );
      e.setBody( body );
      if ( !e.send() ) {
        throw new IllegalStateException( "the mail server refused the message" );
      }
    };
  }

  @Override
  public boolean visible( JsonNode dash, JsonNode anchor ) {
    return CommentAnchor.visible( dash, anchor, BuilderResource.PLUGIN, BuilderResource.PLUGIN_CUBES, DashboardRenderer::readRepositoryJson );
  }

  @Override
  public String link( String path ) {
    String base = "";
    try {
      base = PentahoSystem.getApplicationContext().getFullyQualifiedServerURL();
    } catch ( RuntimeException e ) {
      // a relative link
    }
    if ( base == null ) {
      base = "";
    }
    if ( !base.isEmpty() && !base.endsWith( "/" ) ) {
      base += "/";
    }
    List<String> parts = new ArrayList<>();
    for ( String p : path.split( "/" ) ) {
      if ( !p.isEmpty() ) {
        parts.add( URLEncoder.encode( p, StandardCharsets.UTF_8 ).replace( "+", "%20" ) );
      }
    }
    return base + "api/repos/:" + String.join( ":", parts ) + "/xboard.view";
  }

  @Override
  public long setting( String key, long fallback ) {
    return UsageStore.setting( key, fallback );
  }

  private static IUnifiedRepository repo() {
    IUnifiedRepository r = PentahoSystem.get( IUnifiedRepository.class );
    if ( r == null ) {
      throw new IllegalStateException( "The repository isn't available" );
    }
    return r;
  }

  private static <T> T asSystem( Callable<T> work ) throws Exception {
    return SecurityHelper.getInstance().runAsSystem( work );
  }

  // ---------- removing the comments of deleted dashboards ----------

  private static ScheduledExecutorService sweeper;

  /** Starts the sweep: a few minutes after start, then daily. Never blocks start-up. */
  static synchronized void startSweeps() {
    if ( sweeper != null ) {
      return;
    }
    sweeper = Executors.newSingleThreadScheduledExecutor( r -> {
      Thread t = new Thread( r, "studio-dashboards-comments-sweep" );
      t.setDaemon( true );
      return t;
    } );
    sweeper.scheduleWithFixedDelay( CommentsPlatform::sweepOnce, 5, 24 * 60, TimeUnit.MINUTES );
  }

  static synchronized void stopSweeps() {
    if ( sweeper != null ) {
      sweeper.shutdownNow();
      sweeper = null;
    }
  }

  /**
   * Removes the comments of dashboards whose file is gone. A dashboard in the trash still has its file, so its comments
   * stay until the trash is emptied (and come back with it if it is restored).
   */
  static void sweepOnce() {
    try {
      int n = asSystem( () -> CommentsStore.SERVER.sweep( id -> repo().getFileById( id ) != null ) );
      if ( n > 0 ) {
        LOG.warn( "Studio Dashboards comments: removed the comments of " + n + " deleted dashboard(s)" );
      }
    } catch ( Exception e ) {
      LOG.warn( "Studio Dashboards comments: the sweep for deleted dashboards didn't run; it tries again tomorrow", e );
    }
  }
}
