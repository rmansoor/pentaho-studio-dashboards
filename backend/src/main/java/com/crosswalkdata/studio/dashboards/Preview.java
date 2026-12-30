/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.IPentahoSession;
import org.pentaho.platform.api.engine.IUserRoleListService;
import org.pentaho.platform.engine.core.system.PentahoSessionHolder;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.engine.core.system.StandaloneSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Preview as role (CWBA-164): an administrator sees a dashboard's data as a member of one role sees it.
 *
 * <p>The widget queries of a preview (the batched query endpoint and the builder's inline tables and charts) run as a
 * stand-in user who has only that role and the authenticated role every user has: a session and a Spring Security
 * context of their own, with a name no real user can have. Nothing of the administrator's own identity goes with
 * them, so neither their roles nor permissions granted to them by name apply: Mondrian roles, the metadata
 * model's row-level security and repository permissions see exactly that role. The preview never grants more than
 * the role has, and anything the role can't read fails as it would for its members.</p>
 *
 * <ul>
 *   <li>Only administrators (Administer Security) may preview; anyone else asking is refused, never served as
 *       themselves silently.</li>
 *   <li>The role must exist in the user and role service.</li>
 *   <li>Only queries honour it: nothing is saved or changed as the stand-in user.</li>
 *   <li>The stand-in is never signed in through Spring Security's authentication manager, so no authentication
 *       success event fires for it: the platform's listeners that create a user's home folder and start a session
 *       never see it, and the query paths don't read or write user settings. Its session is kept per role and
 *       dropped once the role is deleted.</li>
 *   <li>Each preview is audited: a log line ({@code helix.audit.studio-dashboards}) for the administrator, role and
 *       dashboard, at most once per ten minutes for the same three, and a usage record ({@link UsageStore}).</li>
 * </ul>
 */
final class Preview {
  static final Log AUDIT = LogFactory.getLog( "helix.audit.studio-dashboards" );
  /** The stand-in user's name: the role in it, and characters no user name in Pentaho can have. */
  static final String USER_PREFIX = "<preview as role> ";
  static final int MAX_ROLE = 200;
  static final long AUDIT_EVERY_MS = 10 * 60_000;

  /** What the server is asked: is the caller an administrator, which roles exist, who is the caller. */
  interface Server {
    boolean callerIsAdmin();

    boolean roleExists( String role );

    String caller();

    String authenticatedRole();

    /** A new session for the stand-in user (a StandaloneSession on the server). */
    IPentahoSession newSession( String name );

    /** Keeps the audit record of a preview in the usage records. */
    void recordPreview( String admin, String role, String dashboard, long now );
  }

  /** A refusal: the HTTP status and the message. */
  static final class Refused extends Exception {
    final int status;

    Refused( int status, String message ) {
      super( message );
      this.status = status;
    }
  }

  /** The stand-in user's session and security context. */
  static final class Identity {
    final String role;
    final IPentahoSession session;
    final SecurityContext security;

    Identity( String role, IPentahoSession session, SecurityContext security ) {
      this.role = role;
      this.session = session;
      this.security = security;
    }

    /** Runs {@code task} as the stand-in user, restoring the caller's context after. */
    <T> T run( Supplier<T> task ) {
      IPentahoSession before = PentahoSessionHolder.getSession();
      SecurityContext beforeSecurity = SecurityContextHolder.getContext();
      PentahoSessionHolder.setSession( session );
      SecurityContextHolder.setContext( security );
      try {
        return task.get();
      } finally {
        if ( before == null ) {
          PentahoSessionHolder.removeSession();
        } else {
          PentahoSessionHolder.setSession( before );
        }
        SecurityContextHolder.setContext( beforeSecurity );
      }
    }
  }

  private static final Map<String, Long> AUDITED = new ConcurrentHashMap<>();
  /** The stand-in sessions, by role and tenant; only roles that exist get one. */
  private static final Map<String, IPentahoSession> SESSIONS = new ConcurrentHashMap<>();

  private Preview() {
  }

  /**
   * The preview identity for {@code role}, or null when no preview was asked (null or empty role). Refused (403) for
   * anyone but an administrator, (400) for a role that doesn't exist.
   */
  static Identity identity( String role, String dashboard, Server server ) throws Refused {
    if ( role == null || role.isEmpty() ) {
      return null;
    }
    if ( !server.callerIsAdmin() ) {
      throw new Refused( 403, "Only administrators can preview a dashboard as a role" );
    }
    if ( role.length() > MAX_ROLE || role.chars().anyMatch( c -> c < 32 ) ) {
      throw new Refused( 400, "There is no role by that name" );
    }
    if ( !server.roleExists( role ) ) {
      forget( role ); // a role deleted since: its stand-in session goes too
      throw new Refused( 400, "There is no role by that name" );
    }
    List<GrantedAuthority> authorities = authorities( role, server.authenticatedRole() );
    String name = USER_PREFIX + role;
    IPentahoSession caller = PentahoSessionHolder.getSession();
    Object tenant = caller == null ? null : caller.getAttribute( IPentahoSession.TENANT_ID_KEY );
    // one stand-in session per role (and tenant), so caches keyed by session id don't grow with each request
    IPentahoSession session = SESSIONS.computeIfAbsent( role + "\n" + tenant, k -> {
      IPentahoSession s = server.newSession( name );
      s.setAttribute( IPentahoSession.SESSION_ROLES, authorities );
      if ( tenant != null ) {
        s.setAttribute( IPentahoSession.TENANT_ID_KEY, tenant );
      }
      return s;
    } );
    SecurityContext security = new SecurityContextImpl( new UsernamePasswordAuthenticationToken( name, null, authorities ) );
    audit( server, role, dashboard, System.currentTimeMillis() );
    return new Identity( role, session, security );
  }

  /** Drops the stand-in sessions of a role (every tenant's). */
  static void forget( String role ) {
    SESSIONS.keySet().removeIf( k -> k.startsWith( role + "\n" ) );
  }

  /** How many stand-in sessions are kept (for tests). */
  static int sessions() {
    return SESSIONS.size();
  }

  /** The role and the authenticated role; nothing else. */
  static List<GrantedAuthority> authorities( String role, String authenticated ) {
    List<GrantedAuthority> a = new ArrayList<>();
    a.add( new SimpleGrantedAuthority( role ) );
    if ( authenticated != null && !authenticated.isEmpty() && !authenticated.equals( role ) ) {
      a.add( new SimpleGrantedAuthority( authenticated ) );
    }
    return a;
  }

  /** Logs the preview at most once per ten minutes per administrator, role and dashboard; true when it logged. */
  static boolean audit( Server server, String role, String dashboard, long now ) {
    String admin = server.caller();
    String key = admin + "\n" + role + "\n" + dashboard;
    Long last = AUDITED.get( key );
    if ( last != null && now - last < AUDIT_EVERY_MS ) {
      return false;
    }
    AUDITED.put( key, now );
    if ( AUDITED.size() > 10_000 ) {
      AUDITED.entrySet().removeIf( e -> now - e.getValue() >= AUDIT_EVERY_MS );
    }
    AUDIT.warn( "Studio Dashboards: administrator " + admin + " previewed " + ( dashboard == null || dashboard.isEmpty() ? "a dashboard" : dashboard )
      + " as role " + role );
    server.recordPreview( admin, role, dashboard, now );
    return true;
  }

  /** On the server. */
  static final Server PLATFORM = new Server() {
    @Override
    public boolean callerIsAdmin() {
      return LoadTimeQueries.isAdmin();
    }

    @Override
    public boolean roleExists( String role ) {
      IUserRoleListService roles = PentahoSystem.get( IUserRoleListService.class );
      Collection<String> all = roles == null ? null : roles.getAllRoles();
      return all != null && all.contains( role );
    }

    @Override
    public String caller() {
      IPentahoSession s = PentahoSessionHolder.getSession();
      return s == null ? "?" : s.getName();
    }

    @Override
    public IPentahoSession newSession( String name ) {
      StandaloneSession s = new StandaloneSession( name );
      s.setAuthenticated( name );
      return s;
    }

    @Override
    public void recordPreview( String admin, String role, String dashboard, long now ) {
      UsageStore.recordPreview( admin, role, dashboard, now );
    }

    @Override
    public String authenticatedRole() {
      try {
        String r = PentahoSystem.get( String.class, "singleTenantAuthenticatedAuthorityName", null );
        return r == null || r.isEmpty() ? "Authenticated" : r;
      } catch ( RuntimeException e ) {
        return "Authenticated";
      }
    }
  };

  /** The roles an administrator may preview as (the user and role service's), sorted; refused for anyone else. */
  static List<String> roles( Server server, Supplier<Collection<String>> all ) throws Refused {
    if ( !server.callerIsAdmin() ) {
      throw new Refused( 403, "Only administrators can preview a dashboard as a role" );
    }
    Collection<String> r = all.get();
    List<String> out = new ArrayList<>( r == null ? List.of() : r );
    // stand-in sessions of roles that no longer exist are dropped
    java.util.Set<String> exist = new java.util.HashSet<>( out );
    SESSIONS.keySet().removeIf( k -> !exist.contains( k.substring( 0, k.indexOf( '\n' ) ) ) );
    out.sort( String.CASE_INSENSITIVE_ORDER );
    return out;
  }
}
