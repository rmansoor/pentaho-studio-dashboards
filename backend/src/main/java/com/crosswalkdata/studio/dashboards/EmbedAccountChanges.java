/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.pentaho.platform.api.engine.security.userroledao.IUserAccountListener;
import com.crosswalkdata.studio.dashboards.EmbedGrants.Grant;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Person grants and changes to the person's account (CWBA-836, step 2b).
 * <ul>
 *   <li>Someone else sets the person's password, changes their roles or their single sign-on account: every approved
 *   grant of theirs goes back to requested ("account changed by an administrator").</li>
 *   <li>The account is removed, or a new account is made under the name: their grants end for good. It is a different
 *   account, so an approval must never carry over to it.</li>
 *   <li>On start: if the platform counted account changes this plugin didn't hear (it was removed or turned off for a
 *   while), or the two counts don't fit, every approved person grant goes back to requested.</li>
 * </ul>
 * The number of the last change heard is kept beside the grants, in {@value #SEEN_FILE}.
 */
final class EmbedAccountChanges implements IUserAccountListener {
  private static final Log LOG = LogFactory.getLog( EmbedAccountChanges.class );

  static final String SEEN_FILE = "embed-account-changes";
  static final String CHANGED_REASON = "account changed by an administrator";
  static final String REMOVED_REASON = "the account was removed";
  static final String CREATED_REASON = "a new account has this name";
  static final String RECHECK_REASON = "account changes may have been missed while the plugin wasn't running";

  /** The platform's count of account changes; empty: never counted; throws: unreadable. */
  interface Count {
    OptionalLong get() throws IOException;
  }

  private final EmbedGrants grants;
  private final Supplier<Path> seenFile;
  private final Count platformCount;
  private final LongSupplier clock;

  EmbedAccountChanges( EmbedGrants grants, Supplier<Path> seenFile, Count platformCount, LongSupplier clock ) {
    this.grants = grants;
    this.seenFile = seenFile;
    this.platformCount = platformCount;
    this.clock = clock;
  }

  /** The plugin's own, on the server: the shared grants, the platform's count, the real time. */
  static EmbedAccountChanges server() {
    return new EmbedAccountChanges( EmbedGrants.shared(),
      () -> java.nio.file.Paths.get( org.pentaho.platform.engine.core.system.PentahoSystem.getApplicationContext()
        .getSolutionPath( SettingsFile.DIR ) ).resolve( SEEN_FILE ),
      EmbedAccountChanges::platformCount, System::currentTimeMillis );
  }

  /**
   * The platform's count through its api interface (CWBA-1285 moved the class out of core). No such service: unreadable,
   * so the start-up check treats it as "may have missed changes".
   */
  static OptionalLong platformCount() throws IOException {
    org.pentaho.platform.api.engine.security.userroledao.IUserAccountChanges changes =
      org.pentaho.platform.engine.core.system.PentahoSystem.get(
        org.pentaho.platform.api.engine.security.userroledao.IUserAccountChanges.class );
    if ( changes == null ) {
      throw new IOException( "The server has no IUserAccountChanges service" );
    }
    return changes.count();
  }

  // ---- while running

  @Override
  public void accountChanged( AccountChange c ) {
    try {
      if ( !c.isOwn() ) {
        long now = clock.getAsLong();
        switch ( c.getChange() ) {
          case REMOVED:
            ended( grants.endAllOfAndSave( c.getUser(), REMOVED_REASON, now ), REMOVED_REASON );
            break;
          case CREATED:
            ended( grants.endAllOfAndSave( c.getUser(), CREATED_REASON, now ), CREATED_REASON );
            break;
          default:
            backToRequested( grants.backToRequestedAndSave( g -> g.identity().equals( c.getUser() ), now ),
              CHANGED_REASON );
        }
      }
    } catch ( IOException | RuntimeException e ) {
      // the grants file can't be changed: they're unusable anyway until it can be read; never in the admin's way
      LOG.error( "Studio Dashboards: embed grants of " + c.getUser() + " should have changed (" + c.getChange()
        + ") but couldn't be saved: " + e.getClass().getSimpleName() );
      return;
    }
    if ( c.getNumber() > 0 ) {
      seen( c.getNumber() );
    }
  }

  // ---- on start

  /**
   * Compares the number of the last change heard with the platform's count, and re-checks every approved person grant
   * unless they match (or neither exists yet: a first start). Fails closed: a count that can't be read, or one lower
   * than ours (a restore or roll back), re-checks too. Returns how many grants went back to requested.
   */
  int checkOnStart() {
    OptionalLong ours;
    OptionalLong theirs;
    boolean unreadable = false;
    try {
      ours = readSeen();
    } catch ( IOException e ) {
      ours = OptionalLong.empty();
      unreadable = true;
    }
    try {
      theirs = platformCount.get();
    } catch ( IOException | RuntimeException e ) {
      theirs = OptionalLong.empty();
      unreadable = true;
    }
    boolean firstStart = !unreadable && ours.isEmpty() && theirs.isEmpty();
    boolean same = !unreadable && ours.isPresent() && theirs.isPresent() && ours.getAsLong() == theirs.getAsLong();
    int n = 0;
    if ( !firstStart && !same ) {
      try {
        if ( grants.anyApprovedPersonGrant( grants.read() ) ) {
          List<Grant> changed = grants.backToRequestedAndSave( g -> true, clock.getAsLong() );
          n = changed.size();
          EmbedResource.AUDIT.info( "embed grants-rechecked count=" + n + " reason=\"" + RECHECK_REASON + "\"" );
          backToRequested( changed, RECHECK_REASON );
        }
      } catch ( IOException | RuntimeException e ) {
        LOG.error( "Studio Dashboards: embed person grants should have been re-checked (" + RECHECK_REASON
          + ") but couldn't be saved: " + e.getClass().getSimpleName() + ". They are re-checked at the next start." );
        return 0; // our number isn't moved on, so the next start tries again
      }
    }
    if ( theirs.isPresent() ) {
      seen( theirs.getAsLong() );
    }
    return n;
  }

  // ---- the number heard

  OptionalLong readSeen() throws IOException {
    Path f = seenFile.get();
    if ( !Files.exists( f ) ) {
      return OptionalLong.empty();
    }
    try {
      long n = Long.parseLong( Files.readString( f, StandardCharsets.US_ASCII ).trim() );
      if ( n < 0 ) {
        throw new IOException( SEEN_FILE + " holds a negative number" );
      }
      return OptionalLong.of( n );
    } catch ( NumberFormatException e ) {
      throw new IOException( SEEN_FILE + " doesn't hold a number", e );
    }
  }

  /** Saves {@code n} as the number heard, unless a higher one is saved already; whole or not at all. */
  synchronized void seen( long n ) {
    try {
      OptionalLong old;
      try {
        old = readSeen();
      } catch ( IOException e ) {
        old = OptionalLong.empty();
      }
      if ( old.isPresent() && old.getAsLong() >= n ) {
        return;
      }
      Path f = seenFile.get();
      Files.createDirectories( f.getParent() );
      Path tmp = Files.createTempFile( f.getParent(), SEEN_FILE, ".tmp" );
      try {
        Files.writeString( tmp, n + "\n", StandardCharsets.US_ASCII );
        try {
          Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE );
        } catch ( AtomicMoveNotSupportedException e ) {
          Files.move( tmp, f, StandardCopyOption.REPLACE_EXISTING );
        }
      } finally {
        Files.deleteIfExists( tmp );
      }
    } catch ( IOException | RuntimeException e ) {
      // the next start then sees a lower number than the platform's and re-checks: safe
      LOG.warn( "Studio Dashboards: the number of the last account change couldn't be saved: " + e.getClass().getSimpleName() );
    }
  }

  // ---- audit

  private static void backToRequested( List<Grant> changed, String reason ) {
    for ( Grant g : changed ) {
      EmbedResource.AUDIT.info( "embed grant-changed grant=" + g.id() + " user=" + g.identity() + " keys=" + g.keys().size()
        + " reason=\"" + reason + "\"" );
    }
  }

  private static void ended( List<Grant> ended, String reason ) {
    for ( Grant g : ended ) {
      EmbedResource.AUDIT.info( "embed grant-ended grant=" + g.id() + " user=" + g.identity() + " reason=\"" + reason + "\"" );
    }
  }
}
