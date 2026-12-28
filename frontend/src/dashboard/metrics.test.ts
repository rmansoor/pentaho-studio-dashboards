/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { QueryClient } from '@tanstack/react-query';
import { buildMdx } from '@studio/common/lib/mdx';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import type { AnalysisSpec } from '@studio/common/lib/types';
import { MetricUnavailable, chartMetricIds, chartMetricMeasure, metricIds, metricMeasure, metricSource, resolveMetrics, sortedMetrics, withoutMetricFormulas, type Metric } from './metrics';
import { inputsValid, metricInput } from './MetricsDialog';
import { chartToTable } from './modelChart';
import type { ModelChartSpec } from '@studio/common/lib/types';
import { ANALYSIS, META, dashboard, widget } from './testFixtures';
import { dashboardExec } from './exec';

/* CWBA-160: widgets keep a metric's id and run its current formula. */

const metric = (p: Partial<Metric> = {}): Metric => ({
  id: 'm-avg', name: 'Average price', catalog: 'SteelWheels', cube: 'SteelWheelsSales', formula: '[Measures].[Sales] / [Measures].[Quantity]',
  format: { category: 'currency', decimals: 2, currencySymbol: '$' }, description: '', owner: 'suzy', state: 'certified',
  certification: { by: 'admin', at: '2026-12-23T10:00:00Z' }, version: 2, updatedAt: '2026-12-23T10:00:00Z', updatedBy: 'admin', canEdit: false, canDelete: false, ...p,
});

const usesMetric: AnalysisSpec = { ...ANALYSIS, measures: [{ id: 'a', kind: 'calc', metric: 'm-avg', caption: 'Average price' }] };

describe('metrics (CWBA-160)', () => {
  it('puts the current formula and format in when a widget runs', () => {
    const r = resolveMetrics(usesMetric, [metric()]);
    expect(r.measures[0]).toMatchObject({ kind: 'calc', metric: 'm-avg', expression: '[Measures].[Sales] / [Measures].[Quantity]', format: { category: 'currency' } });
    const mdx = buildMdx(r, META.cube, depthLookup(META), META).mdx;
    expect(mdx).toContain('[Measures].[Sales] / [Measures].[Quantity]');
  });

  it('never runs a stale copy: the catalog wins, and a widget’s own format stays', () => {
    const stale: AnalysisSpec = { ...usesMetric, measures: [{ ...usesMetric.measures[0], expression: '999', format: { category: 'number', decimals: 0 } }] };
    const r = resolveMetrics(stale, [metric({ formula: '[Measures].[Sales] / 2' })]);
    expect(r.measures[0].expression).toBe('[Measures].[Sales] / 2');
    expect(r.measures[0].format).toEqual({ category: 'number', decimals: 0 });
  });

  it('refuses a metric that is gone, invisible or on another cube', () => {
    expect(() => resolveMetrics(usesMetric, [])).toThrow(MetricUnavailable);
    expect(() => resolveMetrics(usesMetric, undefined)).toThrow(MetricUnavailable);
    expect(() => resolveMetrics(usesMetric, [metric({ cube: 'Quadrant Analysis' })])).toThrow(MetricUnavailable);
  });

  it('leaves analyses without metrics alone', () => {
    expect(resolveMetrics(ANALYSIS, undefined)).toBe(ANALYSIS);
    expect(metricIds(ANALYSIS)).toEqual([]);
  });

  it('saves only the id', () => {
    const added = metricMeasure(metric(), []);
    expect(added).toMatchObject({ kind: 'calc', metric: 'm-avg', caption: 'Average price' });
    const saved = withoutMetricFormulas({ ...ANALYSIS, measures: [added] });
    expect(saved.measures[0].expression).toBeUndefined();
    expect(saved.measures[0].metric).toBe('m-avg');
    // a second use of the same metric gets its own measure id
    expect(metricMeasure(metric(), [added]).id).not.toBe(added.id);
  });

  it('lists certified metrics first', () => {
    const list = sortedMetrics([metric({ id: 'b', name: 'B', state: 'draft' }), metric({ id: 'z', name: 'Z' }), metric({ id: 'a', name: 'A' })]);
    expect(list.map((m) => m.id)).toEqual(['a', 'z', 'b']);
  });

  it('two dashboards using one certified metric both follow a change to it', async () => {
    const boards = ['one', 'two'].map((id) => dashboard([widget({ id, type: 'analysis', query: { kind: 'analysis', spec: usesMetric } })]));
    for (const formula of ['[Measures].[Sales] / [Measures].[Quantity]', '[Measures].[Sales] / ([Measures].[Quantity] + 1)']) {
      const qc = new QueryClient();
      qc.setQueryData(['metrics', 'SteelWheels', 'SteelWheelsSales'], { metrics: [metric({ formula })], canCreate: false, canCertify: false });
      qc.setQueryData(['cube', 'SteelWheels', 'SteelWheelsSales'], META);
      for (const [i, b] of boards.entries()) {
        const snap = await dashboardExec(b, qc);
        expect((snap.widgets as Record<string, { mdx?: string }>)[['one', 'two'][i]]?.mdx).toContain(formula);
      }
    }
  });

  it('the form sends a cube only for a new metric, and the version it read for a change', () => {
    const base = { kind: 'cube' as const, domain: '', model: '', inputs: [], catalog: 'SteelWheels', cube: 'SteelWheelsSales', name: ' Average price ', formula: 'x', description: '', category: 'currency' as const, decimals: '2', currencySymbol: '$' };
    expect(metricInput(base)).toEqual({ catalog: 'SteelWheels', cube: 'SteelWheelsSales', name: 'Average price', formula: 'x', description: '', format: { category: 'currency', decimals: 2, currencySymbol: '$' } });
    expect(metricInput({ ...base, id: 'm-avg', version: 4, category: 'default', decimals: '0' })).toEqual({ version: 4, name: 'Average price', formula: 'x', description: '' });
  });
});

/* CWBA-804: metrics on report models. */
describe('model metrics', () => {
  const margin = metric({ id: 'm-margin', name: 'Margin', kind: 'model', catalog: '', cube: '', domain: 'orders.xmi', model: 'Orders', formula: '([revenue] - [cost]) / [revenue]',
    inputs: [{ name: 'revenue', column: 'REVENUE', agg: 'SUM' }, { name: 'cost', column: 'COST', agg: 'SUM' }] });

  it('the form sends the model and its inputs for a new metric, and only inputs and the version for a change', () => {
    const d = { kind: 'model' as const, catalog: '', cube: '', domain: 'orders.xmi', model: 'Orders', inputs: [{ name: ' revenue ', column: 'REVENUE', agg: 'SUM' as const }],
      name: 'Margin', formula: '[revenue]', description: '', category: 'default' as const, decimals: '0', currencySymbol: '' };
    expect(metricInput(d)).toEqual({ kind: 'model', domain: 'orders.xmi', model: 'Orders', inputs: [{ name: 'revenue', column: 'REVENUE', agg: 'SUM' }], name: 'Margin', formula: '[revenue]', description: '' });
    expect(metricInput({ ...d, id: 'm-1', version: 3 })).toEqual({ version: 3, inputs: [{ name: 'revenue', column: 'REVENUE', agg: 'SUM' }], name: 'Margin', formula: '[revenue]', description: '' });
  });

  it('inputs need a name the formula can use, once each, and a column', () => {
    expect(inputsValid([])).toBe(false);
    expect(inputsValid([{ name: 'a', column: 'X', agg: 'SUM' }])).toBe(true);
    expect(inputsValid([{ name: '1a', column: 'X', agg: 'SUM' }])).toBe(false);
    expect(inputsValid([{ name: 'a', column: 'X', agg: 'SUM' }, { name: 'a', column: 'Y', agg: 'SUM' }])).toBe(false);
    expect(inputsValid([{ name: 'a', column: '', agg: 'SUM' }])).toBe(false);
  });

  it('a chart keeps only the metric id; the formula and inputs never go into the widget', () => {
    const m = chartMetricMeasure(margin) as unknown as Record<string, unknown>;
    expect(m).toEqual({ metric: 'm-margin', column: 'metric:m-margin', category: '', caption: 'Margin', dataType: 'NUMERIC', agg: 'METRIC' });
    expect(JSON.stringify(m)).not.toContain('REVENUE');
    expect(metricSource(margin)).toBe('orders.xmi · Orders');
  });

  it('Chart → Table drops metrics, which only charts work out', () => {
    const chart = {
      version: 1, kind: 'modelChart', title: 'T', source: { domain: 'orders.xmi', model: 'Orders' }, filters: [], limit: 1000, view: 'column',
      dimensions: [{ column: 'REGION', category: 'c', caption: 'Region', dataType: 'STRING' }],
      measures: [{ column: 'REVENUE', category: 'c', caption: 'Revenue', dataType: 'NUMERIC', agg: 'SUM' }, chartMetricMeasure(margin)],
      encoding: { x: 'REGION', color: null }, options: { legend: 'top', dataLabels: false, palette: 'studio' },
    } as ModelChartSpec;
    expect(chartMetricIds(chart)).toEqual(['m-margin']);
    expect(chartToTable(chart).columns.map((c) => c.column)).toEqual(['REGION', 'REVENUE']);
  });
});
