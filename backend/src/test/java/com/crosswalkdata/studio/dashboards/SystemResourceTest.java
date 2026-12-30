/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SystemResourceTest {
  @Test
  void splitsEmbedHostsOnCommasAndWhitespace() {
    assertEquals( List.of( "example.com", "*.corp.example", "maps.test" ),
      SystemResource.embedAllowedHosts( " Example.com, *.corp.example\n\tmaps.test ,, " ) );
  }

  @Test
  void emptyOrMissingMeansNoList() {
    assertEquals( List.of(), SystemResource.embedAllowedHosts( "" ) );
    assertEquals( List.of(), SystemResource.embedAllowedHosts( null ) );
  }
}
