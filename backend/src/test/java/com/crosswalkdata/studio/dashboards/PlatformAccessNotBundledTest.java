/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import com.crosswalkdata.platform.access.PlatformAccess;
import org.junit.jupiter.api.Test;

/**
 * CWBA-1287: the platform accessor ships once, in the server's WEB-INF/lib. This plugin must never carry its classes:
 * a plugin with an overriding class loader would get a second PlatformBridge class, and no bridge.
 */
class PlatformAccessNotBundledTest {

  @Test
  void theAccessorComesFromTheServersJarNotFromThisPlugin() throws Exception {
    Path classes = Path.of( GroupAlert.class.getProtectionDomain().getCodeSource().getLocation().toURI() );
    assertTrue( Files.isDirectory( classes ) || Files.isRegularFile( classes ), String.valueOf( classes ) );
    if ( Files.isDirectory( classes ) ) {
      assertFalse( Files.exists( classes.resolve( "com/crosswalkdata/platform/access" ) ),
        "the plugin's own classes hold the platform accessor" );
    }
    String accessorJar = PlatformAccess.class.getProtectionDomain().getCodeSource().getLocation().getPath();
    assertTrue( accessorJar.matches( ".*/platform-access-[^/]*\\.jar" ), accessorJar );
  }
}
