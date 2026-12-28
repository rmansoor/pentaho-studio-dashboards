/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { CONTEXT, postJson } from '@studio/common/lib/api';
import { buildPivot } from '@studio/common/lib/pivot';
import { newReport } from '@studio/common/report/reportModel';
import type { AnalysisSpec, CellSetJson, ModelChartSpec, OlapMember, ReportFilter, ReportSpec } from '@studio/common/lib/types';
import { isNumeric } from './tableSpec';
import { withPreview } from './preview';

/**
 * Charts on a metadata model or dataset (CWBA-305). The server builds and runs the grouped query (CWBA-304, with the
 * model's row-level security in it) and answers a cell set with every dimension on the rows; here a second dimension
 * ("colour by") becomes the series, and the result is drawn by the same chart code as cube charts.
 */

export const CHART_POINTS = 1000;
const MODEL_CHART = `${CONTEXT}/plugin/studio-dashboards/api/builder/model-chart`;
export const AGGS = ['SUM', 'AVERAGE', 'COUNT', 'COUNT_DISTINCT', 'MINIMUM', 'MAXIMUM'] as const;
export type Agg = (typeof AGGS)[number];
type Measure = ModelChartSpec['measures'][number];
type Dimension = ModelChartSpec['dimensions'][number];

export const modelChartApi = {
  run: (body: { query: { kind: 'chart'; spec: ModelChartSpec }; filters?: ReportFilter[] }, signal?: AbortSignal) => postJson<CellSetJson>(MODEL_CHART, withPreview(body), signal),
};

/** A measure's key, as the server names it in the cell set and sorts take it. */
export const measureKey = (m: Pick<Measure, 'column' | 'agg'>) => `${m.column}|${m.agg}`;

/**
 * A table's fields as a chart (Table → Chart keeps them): its groups and plain text columns are the dimensions (at most
 * three), its aggregated columns the measures, and a plain number column is summed. With no number, rows are counted.
 */
export function tableToChart(r: ReportSpec): ModelChartSpec {
  const dims: Dimension[] = [];
  const add = (d: Dimension) => dims.length < 3 && !dims.some((x) => x.column === d.column) && dims.push(d);
  r.groups.forEach((g) => add({ column: g.column, category: g.category, caption: g.caption, dataType: g.dataType }));
  r.columns.filter((c) => !c.calc && c.aggregation === 'NONE' && !isNumeric(c.dataType)).forEach((c) => add({ column: c.column, category: c.category, caption: c.caption, dataType: c.dataType }));
  let measures: Measure[] = r.columns
    .filter((c) => !c.calc && (c.aggregation !== 'NONE' || isNumeric(c.dataType)))
    .slice(0, 10)
    .map((c) => ({ column: c.column, category: c.category, caption: c.caption, dataType: c.dataType, agg: (c.aggregation !== 'NONE' ? c.aggregation : 'SUM') as Agg }));
  if (!measures.length && dims.length) measures = [{ ...dims[0], caption: t('checks.countOf', { field: dims[0].caption }), agg: 'COUNT' }];
  return {
    version: 1,
    kind: 'modelChart',
    title: r.title,
    source: { domain: r.domain, model: r.model, modelName: r.modelName },
    dimensions: dims,
    measures,
    filters: r.filters,
    limit: CHART_POINTS,
    view: 'column',
    encoding: { x: dims[0]?.column, color: dims[1]?.column ?? null },
    options: { legend: 'top', dataLabels: false, palette: 'studio' },
  };
}

/** A chart's fields as a table (Chart → Table keeps them): its dimensions, then its measures with their aggregation. */
export function chartToTable(c: ModelChartSpec, rowLimit = 5000): ReportSpec {
  const base = newReport(c.source.domain, c.source.model, c.source.modelName ?? '');
  return {
    ...base,
    title: c.title,
    columns: [
      ...c.dimensions.map((d, i) => ({ id: `c${i + 1}`, column: d.column, category: d.category, caption: d.caption, dataType: d.dataType, aggregation: 'NONE', summary: 'NONE' as const })),
      // a metric (CWBA-804) is worked out on the server for charts only; a table doesn't take it
      ...c.measures.filter((m) => !(m as { metric?: string }).metric).map((m, i) => ({ id: `c${c.dimensions.length + i + 1}`, column: m.column, category: m.category, caption: m.caption, dataType: m.dataType, aggregation: m.agg, summary: 'NONE' as const })),
    ],
    filters: c.filters,
    options: { ...base.options, distinct: false, rowLimit, pageSize: 0 },
  };
}

/** The dimensions in the order the chart draws them: x first, then colour, then any other. */
export function orderedDimensions(c: ModelChartSpec): Dimension[] {
  const x = c.dimensions.find((d) => d.column === c.encoding.x) ?? c.dimensions[0];
  const color = c.encoding.color ? c.dimensions.find((d) => d.column === c.encoding.color && d !== x) : undefined;
  return [x, color, ...c.dimensions.filter((d) => d !== x && d !== color)].filter((d): d is Dimension => !!d);
}

/** Whether an aggregation's values may be added up: a sum or a count (not a distinct one). */
export const aggAdds = (agg: string) => agg === 'SUM' || agg === 'COUNT';

/** The chart's measures as the chart type list needs them (CWBA-417). */
export const modelChartMeasures = (c: ModelChartSpec) => c.measures.map((m) => ({ name: m.caption, adds: aggAdds(m.agg) }));

/** The spec the chart draws from: the dimensions as levels (x on rows, colour as series), the measures by key. */
export function drawingSpec(c: ModelChartSpec): AnalysisSpec {
  const [x, color, ...rest] = orderedDimensions(c);
  const lvl = (d: Dimension) => ({ level: d.column, hierarchy: d.column, caption: d.caption });
  return {
    version: 1,
    kind: 'analysis',
    title: c.title,
    catalog: c.source.domain,
    cube: c.source.model,
    rows: [x, ...rest].filter(Boolean).map((d) => lvl(d!)),
    columns: color ? [lvl(color)] : [],
    // there's no cube to ask, so the chart says which values KPI tiles may add up (CWBA-411)
    measures: c.measures.map((m) => ({ id: measureKey(m), kind: 'base', base: `m:${m.column}:${m.agg}`, caption: m.caption, additive: aggAdds(m.agg) })),
    filters: [],
    view: c.view,
    options: { showEmpty: false, grandTotalRows: false, grandTotalCols: false, legend: c.options.legend, dataLabels: c.options.dataLabels, palette: c.options.palette, ...(c.options.mapCountry ? { mapCountry: c.options.mapCountry } : {}), emptyCellText: '', autoRefresh: false },
  };
}

/**
 * The server's cell set (every dimension on the rows, in the spec's order) reshaped for drawing: rows by x (and any
 * further dimension), columns by colour × measure. Members carry their dimension as `h`, as the pivot expects.
 */
export function reshape(c: ModelChartSpec, cs: CellSetJson): CellSetJson {
  const order = c.dimensions.map((d) => d.column);
  const [x, color, ...rest] = orderedDimensions(c);
  const at = (col: string) => order.indexOf(col);
  // a member names its dimension as both hierarchy and level, so the pivot takes its own caption
  const mem = (m: OlapMember, h: string): OlapMember => ({ ...m, h, l: h, d: 0 });
  if (!color) {
    return { ...cs, rows: cs.rows.map((t) => [x, ...rest].filter(Boolean).map((d) => mem(t[at(d!.column)], d!.column))) };
  }
  const rowKeys: string[] = [];
  const rowTuples: OlapMember[][] = [];
  const series: OlapMember[] = [];
  const cells = new Map<string, CellSetJson['cells'][number][number]>();
  cs.rows.forEach((t, r) => {
    const rowTuple = [x, ...rest].map((d) => mem(t[at(d.column)], d.column));
    const rk = rowTuple.map((m) => m.u).join('|');
    if (!rowKeys.includes(rk)) {
      rowKeys.push(rk);
      rowTuples.push(rowTuple);
    }
    const s = mem(t[at(color.column)], color.column);
    if (!series.some((x2) => x2.u === s.u)) series.push(s);
    (cs.cells[r] ?? []).forEach((cell, mi) => cells.set(`${rk}#${s.u}#${mi}`, cell));
  });
  const columns: OlapMember[][] = series.flatMap((s) => cs.columns.map((mc) => [s, ...mc]));
  return {
    ...cs,
    rows: rowTuples,
    columns,
    cells: rowKeys.map((rk) => series.flatMap((s) => cs.columns.map((_, mi) => cells.get(`${rk}#${s.u}#${mi}`) ?? [null, null]))),
  };
}

/** What's missing before the chart can run, or null. */
export function chartProblem(c: ModelChartSpec): string | null {
  if (!c.measures.length) return t('checks.addMeasure');
  if (!c.dimensions.length && c.view !== 'kpi') return t('checks.chooseX');
  const empty = c.filters.find((f) => f.op !== 'IS_NULL' && f.op !== 'NOT_NULL' && !f.values.length);
  if (empty) return t('checks.filterValue', { field: empty.caption });
  return null;
}

/** A model chart run through the server and drawn as a pivot model (CWBA-305). */
export function useModelChart(spec: ModelChartSpec | null | undefined, extra?: ReportFilter[]) {
  const own = useMemo(() => (spec && extra?.length ? { ...spec, filters: spec.filters.filter((f) => !extra.some((x) => x.column === f.column)) } : spec), [spec, extra]);
  const runnable = !!own && !chartProblem(own);
  const q = useQuery({
    queryKey: ['model-chart', own && { ...own, view: null, options: null, encoding: null }, extra ?? []],
    queryFn: ({ signal }) => modelChartApi.run({ query: { kind: 'chart', spec: own! }, filters: extra ?? [] }, signal),
    enabled: runnable,
    placeholderData: keepPreviousData,
    retry: false,
    staleTime: 60_000,
  });
  const model = useMemo(() => {
    if (!q.data || !own) return null;
    try {
      return buildPivot(drawingSpec(own), reshape(own, q.data), () => 0);
    } catch {
      return null;
    }
  }, [q.data, own]);
  return { model, data: q.data, loading: q.isFetching, error: q.error as Error | null, refetch: q.refetch, updatedAt: q.dataUpdatedAt, truncated: !!q.data?.truncated };
}

type Field = { id: string; name: string; dataType: string; categoryId: string };

/**
 * A field clicked in chart mode: a number becomes a measure (summed); anything else goes on the x axis if it's
 * empty, then colours the series, then (up to three) groups further. Clicking a field already in the chart does nothing.
 */
export function addChartField(c: ModelChartSpec, f: Field): ModelChartSpec {
  const inDims = c.dimensions.some((d) => d.column === f.id);
  if (isNumeric(f.dataType)) {
    if (c.measures.length >= 10 || c.measures.some((m) => m.column === f.id && m.agg === 'SUM')) return c;
    return { ...c, measures: [...c.measures, { column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType, agg: 'SUM' }] };
  }
  if (inDims || c.dimensions.length >= 3) return c;
  const d = { column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType };
  const encoding = !c.encoding.x ? { ...c.encoding, x: f.id } : !c.encoding.color ? { ...c.encoding, color: f.id } : c.encoding;
  return { ...c, dimensions: [...c.dimensions, d], encoding };
}

/** Sets the x axis or the colour to a field (added as a dimension if needed), or clears the colour. */
export function setEncoding(c: ModelChartSpec, role: 'x' | 'color', f: Field | null): ModelChartSpec {
  if (!f) {
    if (role === 'x') return c;
    const drop = c.encoding.color;
    return { ...c, encoding: { ...c.encoding, color: null }, dimensions: c.dimensions.filter((d) => d.column !== drop || d.column === c.encoding.x) };
  }
  const dims = c.dimensions.some((d) => d.column === f.id) ? c.dimensions : [...c.dimensions, { column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType }];
  const encoding = { ...c.encoding, [role]: f.id, ...(role === 'x' && c.encoding.color === f.id ? { color: null } : {}), ...(role === 'color' && c.encoding.x === f.id ? { x: c.encoding.color ?? undefined } : {}) };
  const used = new Set([encoding.x, encoding.color].filter(Boolean));
  // keep only dimensions the chart uses (x, colour) and up to three in all
  return { ...c, encoding, dimensions: dims.filter((d) => used.has(d.column)).slice(0, 3) };
}
