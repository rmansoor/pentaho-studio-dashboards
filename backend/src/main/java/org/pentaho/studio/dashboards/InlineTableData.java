package org.pentaho.studio.dashboards;

import com.fasterxml.jackson.databind.JsonNode;
import org.pentaho.studio.render.TableData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A table built in the dashboard, ready for its PDF (CWBA-351): its cells already formatted by their columns' number
 * and date formats, plus each data cell's conditional formatting and each column's own style, which the shared
 * {@link TableData} has no place for.
 */
final class InlineTableData extends TableData {
  /** Conditional formatting by {@code "row:column"} (data rows, in order). */
  final Map<String, InlineTableStyle.Effect> effects = new HashMap<>();
  /** Each column's own style in the spec ({@code bold, italic, align, color, background}), or null. */
  final List<JsonNode> styles = new ArrayList<>();
}
