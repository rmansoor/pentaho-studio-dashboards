/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.pentaho.studio.util.Json;

/** A cube and an analysis on it, for the tests. The checks they pass are tested in studio-common (AnalysisCheckTest). */
final class ChartFixtures {
  private ChartFixtures() {
  }

  static final JsonNode META = meta();

  static JsonNode meta() {
    try {
      return InlineCubeGoldenTest.golden().path( "meta" );
    } catch ( Exception e ) {
      throw new IllegalStateException( e );
    }
  }

  static final String BASE = "{\"kind\":\"analysis\",\"catalog\":\"SteelWheels\",\"cube\":\"SteelWheelsSales\","
    + "\"rows\":[{\"level\":\"[Time].[Months]\",\"hierarchy\":\"[Time]\",\"caption\":\"Months\"}],\"columns\":[],"
    + "\"measures\":[{\"id\":\"m1\",\"kind\":\"base\",\"base\":\"[Measures].[Sales]\",\"caption\":\"Sales\"}],\"filters\":[],\"view\":\"column\","
    + "\"options\":{\"showEmpty\":false,\"grandTotalRows\":false,\"grandTotalCols\":false}}";

  static ObjectNode spec() {
    return (ObjectNode) Json.parse( BASE );
  }
}
