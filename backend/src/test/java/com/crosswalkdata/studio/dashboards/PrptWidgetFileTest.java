/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.pentaho.studio.common.PluginQueries;
import org.pentaho.studio.util.Json;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** CWBA-706: a report widget on a .prpt, in a dashboard PDF: its Quick settings come from Studio Reporting. */
class PrptWidgetFileTest {
  private static final String PATH = "/public/Sales.prpt";

  @Test
  void theSettingsComeFromStudioReporting() {
    List<String> asked = new ArrayList<>();
    JsonNode file = DashboardRenderer.readPrpt( PATH, req -> {
      asked.add( req );
      return "{\"kind\":\"report\",\"title\":\"Sales\"}";
    } );
    assertEquals( "report", file.path( "kind" ).asText() );
    assertEquals( List.of( "{\"path\":\"" + PATH + "\"}" ), asked );
  }

  @Test
  void eachRefusalSaysWhatToDo() {
    assertEquals( DashboardRenderer.NO_QUICK_SETTINGS, refusal( 400, "This report has no Quick settings that can be used" ) );
    assertEquals( PATH + " was not found (moved, deleted, or not shared with the schedule's owner)", refusal( 403, "You can't open this report" ) );
    assertEquals( PATH + " was not found (moved, deleted, or not shared with the schedule's owner)", refusal( 400, "No such report: " + PATH ) );
    assertEquals( "Studio Reporting isn't installed, so " + PATH + " can't be shown", refusal( 501, "No installed plugin answers prpt.query" ) );
  }

  private static String refusal( int status, String message ) {
    return assertThrows( Json.BadRequest.class, () -> DashboardRenderer.readPrpt( PATH, req -> {
      throw new PluginQueries.Failure( status, message );
    } ) ).getMessage();
  }
}
