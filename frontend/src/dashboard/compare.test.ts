/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { PivotModel } from '@studio/common/lib/pivot';
import type { KpiConfig, MetaQueryResult, ReportSpec } from '@studio/common/lib/types';
import { periodKpi, reportComparison, withComparison } from './compare';

const col = (key: string, caption = 'Sales', measureIndex = 0) => ({ key, path: [], measure: { id: 'm', kind: 'base', base: '[Measures].[Sales]', caption }, measureIndex });
const row = (key: string, v: number | null, kind = 'data') => ({ key, kind, headers: [{ caption: key }], values: [v], formatted: [v === null ? null : String(v)] });
const model = (rows: ReturnType<typeof row>[]) => ({ rowLevels: [], columnLevels: [], columns: [col('c')], rows, stats: [], rowCount: rows.length, colCount: 1 }) as unknown as PivotModel;

describe('withComparison', () => {
  it('adds a comparison column matched by row key, and a change column for tables', () => {
    const m = withComparison(model([row('Planes', 120), row('Ships', 50), row('t', 170, 'total')]), model([row('Ships', 40), row('Planes', 100), row('t', 140, 'total')]), 'last year', { byPosition: false, delta: true });
    expect(m.columns.map((c) => c.measure.caption)).toEqual(['Sales', 'Sales · last year', 'Sales Δ %']);
    expect(m.rows.map((r) => r.values)).toEqual([[120, 100, 0.2], [50, 40, 0.25], [170, 140, 30 / 140]]);
    // comparison numbers aren't stored measures, so they offer no details; Δ % stays out of charts
    expect(m.columns[1].measure.kind).toBe('calc');
    expect(m.columns[2].measure.hideInChart).toBe(true);
    expect(new Set(m.columns.map((c) => c.measureIndex)).size).toBe(3);
  });

  it('matches periods by position, and leaves gaps empty', () => {
    const m = withComparison(model([row('2005 Q1', 10), row('2005 Q2', 20)]), model([row('2004 Q1', 8)]), 'prev.', { byPosition: true, delta: false });
    expect(m.rows.map((r) => r.values)).toEqual([[10, 8], [20, null]]);
    expect(m.columns).toHaveLength(2);
  });

  it('matches columns of periods by position', () => {
    const two = (y: number, a: number, b: number) => ({ ...model([]), columns: [{ ...col(`${y}`), path: [{ caption: `${y}` }] }, { ...col(`${y - 1}`), path: [{ caption: `${y - 1}` }] }], rows: [{ ...row('EMEA', a), values: [a, b], formatted: [String(a), String(b)] }] }) as unknown as PivotModel;
    const m = withComparison(two(2005, 10, 20), two(2004, 1, 2), 'last year', { byPosition: false, columnsByPosition: true, delta: false });
    expect(m.rows[0].values).toEqual([10, 20, 1, 2]);
    expect(m.columns.map((c) => c.path[0]?.caption)).toEqual(['2005', '2004', '2004', '2003']);
  });

  it('leaves the model alone without a comparison', () => {
    const base = model([row('a', 1)]);
    expect(withComparison(base, null, 'x', { byPosition: false, delta: false })).toBe(base);
  });
});

describe('periodKpi', () => {
  it('compares the period total with the comparison total and keeps the thresholds', () => {
    const kpi = { measure: '[Measures].[Sales]', compare: 'none', thresholds: { good: 5, warn: 0 } } as KpiConfig;
    const r = periodKpi([{ label: '', value: 110, formatted: '110', compare: null, compareFormatted: '' }], [{ label: '', value: 100, formatted: '100', compare: null, compareFormatted: '' }], kpi, 'same period last year');
    expect(r.value).toBe(110);
    expect(r.compare).toEqual({ value: 100, formatted: '100', label: 'same period last year' });
    expect(r.deltaPct).toBeCloseTo(10);
    expect(r.status).toBe('good');
  });
});

describe('reportComparison', () => {
  it('totals summed, counted and plain numeric columns over both windows', () => {
    const spec = {
      groups: [{ column: 'T' }],
      columns: [
        { caption: 'Order date', dataType: 'DATE', aggregation: 'NONE' },
        { caption: 'Sales', dataType: 'NUMERIC', aggregation: 'SUM' },
        { caption: 'Avg price', dataType: 'NUMERIC', aggregation: 'AVERAGE' },
      ],
    } as unknown as ReportSpec;
    const res = (rows: unknown[][]) => ({ columns: [], rows, truncated: false }) as unknown as MetaQueryResult;
    const out = reportComparison(spec, res([['EMEA', 'x', 100, 5], ['NA', 'y', 50, 7]]), res([['EMEA', 'x', 120, 1]]));
    expect(out.map((x) => [x.caption, x.current, x.previous])).toEqual([['Sales', 150, 120]]);
    expect(out[0].change).toBeCloseTo(0.25);
    expect(reportComparison(spec, res([['a', 'x', 5, 1]]), res([]))[0].change).toBeNull();
  });
});
