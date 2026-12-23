import { describe, expect, it } from 'vitest';
import { QueryClient } from '@tanstack/react-query';
import { buildMdx } from '@studio/common/lib/mdx';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import type { AnalysisSpec } from '@studio/common/lib/types';
import { MetricUnavailable, metricIds, metricMeasure, resolveMetrics, sortedMetrics, withoutMetricFormulas, type Metric } from './metrics';
import { metricInput } from './MetricsDialog';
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
    const base = { catalog: 'SteelWheels', cube: 'SteelWheelsSales', name: ' Average price ', formula: 'x', description: '', category: 'currency' as const, decimals: '2', currencySymbol: '$' };
    expect(metricInput(base)).toEqual({ catalog: 'SteelWheels', cube: 'SteelWheelsSales', name: 'Average price', formula: 'x', description: '', format: { category: 'currency', decimals: 2, currencySymbol: '$' } });
    expect(metricInput({ ...base, id: 'm-avg', version: 4, category: 'default', decimals: '0' })).toEqual({ version: 4, name: 'Average price', formula: 'x', description: '' });
  });
});
