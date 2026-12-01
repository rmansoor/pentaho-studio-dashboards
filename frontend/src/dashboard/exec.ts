import type { QueryClient } from '@tanstack/react-query';
import { analysisExec, type LevelBinding } from '@studio/common/analyzer/exec';
import { olapApi } from '@studio/common/lib/api';
import { readJsonFile } from '@studio/common/lib/repo';
import type { AnalysisSpec, DashboardSpec, ReportSpec } from '@studio/common/lib/types';
import { reportExec, type ColumnBinding } from '@studio/common/report/reportModel';
import { kpiProblem, kpiSpec } from './kpi';

/**
 * Snapshots for dashboard widgets that are wired to dashboard parameters, saved in the dashboard's
 * `exec.widgets[<widget id>]`. The server renders other widgets straight from their own saved file.
 * A widget whose document cannot be read is skipped (the server then reports it in the PDF).
 */
export async function dashboardExec(spec: DashboardSpec, qc: QueryClient) {
  const widgets: Record<string, unknown> = {};
  const label = (name: string) => spec.parameters.find((p) => p.name === name)?.label || name;
  const defaults = (name: string) => spec.parameters.find((p) => p.name === name)?.defaults ?? [];
  // Date, period and number parameters aren't member lists; the server-side snapshot can't substitute them yet,
  // so those widgets run with their own saved filters on the server.
  const memberParam = (name: string) => (spec.parameters.find((p) => p.name === name)?.type ?? 'members') === 'members';
  for (const w of spec.widgets) {
    if (!w.path || !['analysis', 'kpi', 'report'].includes(w.type)) continue;
    // a configured KPI tile always needs its derived query on the server; other widgets only when bound
    const kpiTile = w.type === 'kpi' && !!w.kpi?.measure;
    const bound = (w.bindings ?? []).filter((b) => memberParam(b.parameter));
    if (!bound.length && !kpiTile) continue;
    try {
      const file = await qc.fetchQuery({ queryKey: ['file', w.path], queryFn: () => readJsonFile<AnalysisSpec | ReportSpec>(w.path!), staleTime: 60_000 });
      if (file.kind === 'analysis') {
        const meta = await qc.fetchQuery({ queryKey: ['cube', file.catalog, file.cube], queryFn: () => olapApi.cube(file.catalog, file.cube), staleTime: 10 * 60_000 });
        const bindings: LevelBinding[] = bound.flatMap((b) =>
          b.target.kind === 'olapLevel'
            ? [{ param: b.parameter, label: label(b.parameter), level: b.target.level, hierarchy: b.target.hierarchy, caption: b.target.caption, values: defaults(b.parameter) }]
            : [],
        );
        if (kpiTile) {
          if (!kpiProblem(w.kpi, meta)) widgets[w.id] = analysisExec(kpiSpec(file, meta, w.kpi!), meta, bindings);
        } else if (bindings.length && file.measures.length) widgets[w.id] = analysisExec(file, meta, bindings);
      } else if (file.kind === 'report') {
        const bindings: ColumnBinding[] = bound.flatMap((b) =>
          b.target.kind === 'metaColumn'
            ? [{ param: b.parameter, label: label(b.parameter), column: b.target.column, category: b.target.category, caption: b.target.caption, dataType: b.target.dataType, values: defaults(b.parameter) }]
            : [],
        );
        if (bindings.length && file.columns.length) widgets[w.id] = reportExec(file, bindings);
      }
    } catch {
      /* unreadable widget: rendered as an error on the server */
    }
  }
  return { widgets };
}
