/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { formatNumber, formatValue } from '@studio/common/lib/format';
import type { PivotColumn, PivotModel, PivotRow } from '@studio/common/lib/pivot';
import type { KpiConfig, MetaQueryResult, ReportColumn, ReportSpec } from '@studio/common/lib/types';
import { kpiResult, type KpiResult, type KpiRow } from './kpi';

/**
 * Comparison values beside a widget's own (CWBA-147). The comparison window runs as a second query with the same
 * layout; its numbers are added as one more column per data column, named after the comparison ("Sales · last
 * year"), so charts draw them as a second series and tables as more columns. Tables also get a change column.
 *
 * Rows are matched by key, so a product line meets the same product line. When the rows are periods of the time
 * hierarchy the windows differ (2005 Q2 against 2004 Q2), so rows are matched by position instead; the same for
 * columns of periods.
 */
export function withComparison(model: PivotModel, cmp: PivotModel | null | undefined, label: string, opts: { byPosition: boolean; delta: boolean; columnsByPosition?: boolean }): PivotModel {
  if (!cmp) return model;
  const cols = model.columns.map((c, i) => ({ c, i })).filter(({ c }) => !c.key.startsWith('coltotal-'));
  if (!cols.length) return model;
  // columns of periods (2005 against 2004) are matched by position too
  const cmpCols = cmp.columns.map((c, i) => ({ c, i })).filter(({ c }) => !c.key.startsWith('coltotal-'));
  const cmpCol = new Map(cmp.columns.map((c, i) => [c.key, i]));
  const cmpIndex = (key: string, k: number) => (opts.columnsByPosition ? cmpCols[k]?.i : cmpCol.get(key));
  const offset = Math.max(0, ...model.columns.map((c) => c.measureIndex)) + 1;
  const added: PivotColumn[] = cols.map(({ c }, k) => ({
    ...c,
    // periods on the columns are the comparison's own (2004 beside 2005)
    path: opts.columnsByPosition ? cmp.columns[cmpCols[k]?.i ?? -1]?.path ?? c.path : c.path,
    key: `cmp:${c.key}`,
    // not a stored measure: details of these numbers would list the current window's rows
    measure: { ...c.measure, id: `cmp-${c.measure.id}`, kind: 'calc', base: undefined, caption: `${c.measure.caption} · ${label}`, sort: undefined },
    measureIndex: c.measureIndex + offset,
  }));
  const deltas: PivotColumn[] = opts.delta
    ? cols.map(({ c }) => ({
        ...c,
        additive: false, // a change in percent
        key: `delta:${c.key}`,
        measure: { ...c.measure, id: `delta-${c.measure.id}`, kind: 'calc', base: undefined, caption: `${c.measure.caption} Δ %`, sort: undefined, hideInChart: true },
        measureIndex: c.measureIndex + 2 * offset,
        format: { category: 'percent', decimals: 1 },
      }))
    : [];

  const cmpData = cmp.rows.filter((r) => r.kind === 'data');
  const byKey = new Map(cmp.rows.map((r) => [`${r.kind}|${r.key}`, r]));
  let dataIndex = 0;
  const match = (r: PivotRow): PivotRow | undefined => {
    if (r.kind === 'data' && opts.byPosition) return cmpData[dataIndex++];
    if (r.kind === 'total') return cmp.rows.find((x) => x.kind === 'total');
    return byKey.get(`${r.kind}|${r.key}`);
  };

  const rows = model.rows.map((r) => {
    const other = match(r);
    const prev = cols.map(({ c }, k) => {
      const j = cmpIndex(c.key, k);
      return other && j !== undefined ? other.values[j] ?? null : null;
    });
    const change = cols.map(({ i }, k) => {
      const cur = r.values[i];
      const was = prev[k];
      return cur === null || was === null || was === 0 ? null : (cur - was) / Math.abs(was);
    });
    const values = [...r.values, ...prev, ...(opts.delta ? change : [])];
    const formatted = [
      ...r.formatted,
      ...prev.map((v, k) => (v === null ? null : formatNumber(v, cols[k].c.format))),
      ...(opts.delta ? change.map((v) => (v === null ? null : formatNumber(v, { category: 'percent', decimals: 1 }))) : []),
    ];
    return { ...r, values, formatted };
  });
  const all = [...model.columns, ...added, ...deltas];
  const stats = all.map((_, j) => {
    const vs = rows.filter((r) => r.kind === 'data').map((r) => r.values[j]).filter((v): v is number => v !== null);
    return vs.length ? { min: Math.min(...vs), max: Math.max(...vs) } : { min: 0, max: 0 };
  });
  return { ...model, columns: all, rows, stats, colCount: all.length };
}

/**
 * A KPI tile under the dashboard period: the period's total against the comparison window's total, with the change
 * and status worked out as for any other comparison.
 */
export function periodKpi(current: KpiRow[], previous: KpiRow[], kpi: KpiConfig, label: string): KpiResult {
  const cur = current[current.length - 1];
  const was = previous[previous.length - 1];
  const row: KpiRow = { label: '', value: cur?.value ?? null, formatted: cur?.formatted ?? '', compare: was?.value ?? null, compareFormatted: was?.formatted ?? '' };
  const r = kpiResult([row], { ...kpi, compare: 'previous', compareLevel: undefined, sparkline: false });
  return r.compare ? { ...r, compare: { ...r.compare, label } } : r;
}

export interface ReportComparison {
  caption: string;
  current: number;
  previous: number;
  previousText: string;
  /** The change as a fraction (0.12 for +12%), or null when the comparison is zero. */
  change: number | null;
}

/**
 * A report's numbers over the comparison window: the total of each summed, counted or plain numeric column in both
 * results (averages and distinct counts don't add up) (group values come first in a row, then the columns), with the change.
 */
export function reportComparison(spec: ReportSpec, current: MetaQueryResult, previous: MetaQueryResult): ReportComparison[] {
  const at = (c: ReportColumn) => spec.groups.length + spec.columns.indexOf(c);
  const total = (res: MetaQueryResult, i: number) => res.rows.reduce((a, r) => a + (typeof r[i] === 'number' ? (r[i] as number) : 0), 0);
  return spec.columns
    .filter((c) => c.dataType === 'NUMERIC' && ['SUM', 'COUNT', 'NONE'].includes(c.aggregation))
    .map((c) => {
      const cur = total(current, at(c));
      const prev = total(previous, at(c));
      return { caption: c.caption, current: cur, previous: prev, previousText: formatValue(prev, 'NUMERIC', c.format) || String(prev), change: prev === 0 ? null : (cur - prev) / Math.abs(prev) };
    });
}
