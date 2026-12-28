/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { QueryClient } from '@tanstack/react-query';
import { analysisExec, type LevelBinding } from '@studio/common/analyzer/exec';
import { olapApi } from '@studio/common/lib/api';
import { readWidgetFile } from './prptReports';
import type { AnalysisSpec, CubeMeta, DashboardSpec, DashboardWidget, ReportSpec } from '@studio/common/lib/types';
import { metricIds, metricsApi, resolveMetrics } from './metrics';
import { reportExec, type ColumnBinding } from '@studio/common/report/reportModel';
import { kpiProblem, kpiSpec } from './kpi';
import { canWindow, dateColumnOf, periodKpiConfig, timeLevelOf, windowMeasuresOver, type DashboardTime } from './time';
import { scenarioExec, usesScenario } from './scenario';
import { rowsUnit } from './insights';

/**
 * What the server needs to put the dashboard period on a widget when a schedule runs (CWBA-196): the parameter
 * marker to fill and where. For a cube widget, the level, hierarchy and date format the window's periods are named
 * with (and whether the periods are on the rows, which a comparison matches by position); for a report, the date
 * column a BETWEEN goes on. A KPI tile also carries its settings under the period.
 */
export type PeriodExec =
  | { param: string; kind: 'olap'; level: string; hierarchy: string; dateFormat: string; onRows: boolean; kpi?: DashboardWidget['kpi'] }
  | { param: string; kind: 'report'; column: string };

/** The level a period goes on in a cube widget: its own binding to the period, else the cube's finest dated level. */
function periodLevel(w: DashboardWidget, time: DashboardTime, file: AnalysisSpec, meta: CubeMeta) {
  const own = (w.bindings ?? []).find((b) => b.parameter === time.parameter)?.target;
  const target = own ?? timeLevelOf(meta, [...file.rows, ...file.columns].map((l) => l.hierarchy));
  if (!target || target.kind !== 'olapLevel') return null;
  const dateFormat = meta.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels)).find((l) => l.uniqueName === target.level)?.dateFormat;
  return dateFormat ? { ...target, dateFormat } : null;
}

/** Java's String.hashCode: the server compares it with the query the analysis holds when a PDF is made (CWBA-446). */
export function textHash(s: string): number {
  let h = 0;
  for (let i = 0; i < s.length; i++) h = (Math.imul(31, h) + s.charCodeAt(i)) | 0;
  return h;
}

/**
 * Snapshots for dashboard widgets that are wired to dashboard parameters, saved in the dashboard's
 * `exec.widgets[<widget id>]`. The server renders other widgets straight from their own saved file.
 * A widget whose document cannot be read is skipped (the server then reports it in the PDF).
 */
export async function dashboardExec(spec: DashboardSpec, qc: QueryClient) {
  const widgets: Record<string, unknown> = {};
  const time = spec.time;
  const label = (name: string) => spec.parameters.find((p) => p.name === name)?.label || name;
  const defaults = (name: string) => spec.parameters.find((p) => p.name === name)?.defaults ?? [];
  // Other date, period and number parameters aren't member lists and the snapshot can't substitute them, so those
  // widgets run with their own saved filters on the server. The dashboard period is the exception: the server works
  // its window out when the schedule runs.
  const memberParam = (name: string) => name !== time?.parameter && (spec.parameters.find((p) => p.name === name)?.type ?? 'members') === 'members';
  const scenarios = spec.parameters.some((p) => p.type === 'scenario');
  for (const w of spec.widgets) {
    // a cube chart built in the dashboard (CWBA-308) always gets a snapshot here. The server doesn't run it: since
    // CWBA-350 it builds the same snapshot itself from the checked spec (InlineExec.java, equal to this code's output
    // by inlineCubeGolden.test.ts), so a saved copy can't change what a PDF or schedule runs. Tables and charts on a
    // model are built on the server, so they need none.
    const inline = !w.path && w.query?.kind === 'analysis' ? w.query.spec : null;
    if (!(w.path || inline) || !['analysis', 'kpi', 'report'].includes(w.type)) continue;
    // a configured KPI tile always needs its derived query on the server; other widgets when bound or time-aware
    const kpiTile = w.type === 'kpi' && !!w.kpi?.measure;
    const bound = (w.bindings ?? []).filter((b) => memberParam(b.parameter));
    // what-if sliders (CWBA-148) reach any analysis whose formulas use them, bound or not
    if (!bound.length && !kpiTile && !time && !scenarios && !inline) continue;
    try {
      const read: AnalysisSpec | ReportSpec = inline ?? (await qc.fetchQuery({ queryKey: ['file', w.path], queryFn: () => readWidgetFile<AnalysisSpec | ReportSpec>(w.path!), staleTime: 60_000 }));
      // certified metrics (CWBA-160): the catalog's current formulas; a metric not available leaves the widget out
      const file: AnalysisSpec | ReportSpec =
        read.kind === 'analysis' && metricIds(read).length
          ? resolveMetrics(read, (await qc.fetchQuery({ queryKey: ['metrics', read.catalog, read.cube], queryFn: () => metricsApi.list(read.catalog, read.cube), staleTime: 60_000 })).metrics)
          : read;
      if (file.kind === 'analysis') {
        const meta = await qc.fetchQuery({ queryKey: ['cube', file.catalog, file.cube], queryFn: () => olapApi.cube(file.catalog, file.cube), staleTime: 10 * 60_000 });
        const bindings: LevelBinding[] = bound.flatMap((b) =>
          b.target.kind === 'olapLevel'
            ? [{ param: b.parameter, label: label(b.parameter), level: b.target.level, hierarchy: b.target.hierarchy, caption: b.target.caption, values: defaults(b.parameter) }]
            : [],
        );
        const pl = time ? periodLevel(w, time, file, meta) : null;
        // what-if references become markers the server fills with the schedule's number
        const scen = usesScenario(file) ? scenarioExec(file, spec) : { spec: file, params: [] };
        // `window` is set below, by the period only: the server doesn't read a saved one either
        let base: AnalysisSpec = { ...scen.spec, measures: scen.spec.measures.map(({ window: _, ...m }) => m) };
        let period: PeriodExec | undefined;
        let kpi = w.kpi;
        if (time && pl) {
          // no values: the server fills the marker with the window's periods
          bindings.push({ param: time.parameter, label: label(time.parameter), level: pl.level, hierarchy: pl.hierarchy, caption: pl.caption, values: [] });
          base = windowMeasuresOver(base, pl.hierarchy, pl.level, `/*@p:${time.parameter}*/{${pl.level}.Members}/*@/p*/`, `p-${time.parameter}`, canWindow(meta));
          if (kpiTile) kpi = periodKpiConfig(w.kpi!);
          period = { param: time.parameter, kind: 'olap', level: pl.level, hierarchy: pl.hierarchy, dateFormat: pl.dateFormat, onRows: file.rows.some((l) => l.hierarchy === pl.hierarchy), ...(kpiTile ? { kpi } : {}) };
        }
        if (!bindings.length && !kpiTile && !scen.params.length && !inline) continue;
        const exec = (s: AnalysisSpec) => {
          const e = analysisExec(s, meta, bindings);
          return { ...e, params: [...e.params, ...scen.params], ...(period ? { period } : {}), ...(inline ? {} : { from: textHash(file.exec?.mdx ?? '') }) };
        };
        if (kpiTile) {
          if (!kpiProblem(kpi, meta)) widgets[w.id] = exec(kpiSpec(base, meta, kpi!));
        } else if (base.measures.length) widgets[w.id] = exec(base);
      } else if (file.kind === 'report') {
        const bindings: ColumnBinding[] = bound.flatMap((b) =>
          b.target.kind === 'metaColumn'
            ? [{ param: b.parameter, label: label(b.parameter), column: b.target.column, category: b.target.category, caption: b.target.caption, dataType: b.target.dataType, values: defaults(b.parameter) }]
            : [],
        );
        const own = time ? (w.bindings ?? []).find((b) => b.parameter === time.parameter)?.target : undefined;
        const col = time ? (own?.kind === 'metaColumn' ? own : own ? null : dateColumnOf(file)) : null;
        let period: PeriodExec | undefined;
        if (time && col) {
          bindings.push({ param: time.parameter, label: label(time.parameter), column: col.column, category: col.category, caption: col.caption, dataType: col.dataType, values: [] });
          period = { param: time.parameter, kind: 'report', column: col.column };
        }
        if (bindings.length && file.columns.length) widgets[w.id] = { ...reportExec(file, bindings), ...(period ? { period } : {}) };
      }
    } catch {
      /* unreadable widget: rendered as an error on the server */
    }
  }
  return { widgets };
}

/**
 * Narrative insights (CWBA-153): each insight widget gets the period its rows run over (null for a breakdown), read
 * from its analysis and cube, so the server's PDF words the caption the way the browser does. A widget whose document
 * can't be read keeps what it had.
 */
export async function withInsightUnits(spec: DashboardSpec, qc: QueryClient): Promise<DashboardSpec> {
  const widgets = await Promise.all(
    spec.widgets.map(async (w) => {
      const inline = !w.path && w.query?.kind === 'analysis' ? w.query.spec : null;
      if (!w.insight?.show || w.type !== 'analysis' || !(w.path || inline)) return w;
      try {
        const file: AnalysisSpec = inline ?? (await qc.fetchQuery({ queryKey: ["file", w.path], queryFn: () => readWidgetFile<AnalysisSpec>(w.path!), staleTime: 60_000 }));
        if (file.kind !== 'analysis') return w;
        const meta = await qc.fetchQuery({ queryKey: ['cube', file.catalog, file.cube], queryFn: () => olapApi.cube(file.catalog, file.cube), staleTime: 10 * 60_000 });
        return { ...w, insight: { ...w.insight, unit: rowsUnit(file, meta) } };
      } catch {
        return w;
      }
    }),
  );
  return { ...spec, widgets };
}
