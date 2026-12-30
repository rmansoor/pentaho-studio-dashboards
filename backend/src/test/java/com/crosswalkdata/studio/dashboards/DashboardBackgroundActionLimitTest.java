/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DashboardBackgroundActionLimitTest {

  @Test
  void countsAgainstItsOwnersLimitOfBackgroundRuns() throws Exception {
    // CWBA-482: the scheduler looks the method up by name on the public class, reflectively
    Method m = DashboardBackgroundAction.class.getMethod( "isLimitedPerPerson" );
    assertEquals( boolean.class, m.getReturnType() );
    assertEquals( Boolean.TRUE, m.invoke( new DashboardBackgroundAction() ) );
  }
}
