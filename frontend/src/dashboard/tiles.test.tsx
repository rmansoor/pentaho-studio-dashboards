/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { olapApi } from '@studio/common/lib/api';
import type { AnalysisSpec, CellSetJson, CubeMeta, DashboardWidget, ModelChartSpec } from '@studio/common/lib/types';
import { builderApi } from './builder';
import { dateValue } from './dates';
import { modelChartApi } from './modelChart';
import { ANALYSIS, META } from './testFixtures';
import { AnalysisWidget } from './widgets';

// the click menu isn't tested here, and its library brings studio-common's own copy of React into the tests
vi.mock('@studio/common/components/ui', async (original) => ({ ...(await original<object>()), PointMenu: () => null }));

/*
 * CWBA-411: what KPI tiles show, whatever the numbers come from. A tile for several rows is the source's own total when
 * it gives one; only sums and counts may be added up instead; everything else is a dash.
 */

const CUBE: CubeMeta = {
  ...META,
  measures: [...META.measures, { uniqueName: '[Measures].[Average]', name: 'Average', caption: 'Average', aggregator: 'AVG', calculated: false }, { uniqueName: '[Measures].[Buyers]', name: 'Buyers', caption: 'Buyers', aggregator: 'UNKNOWN', calculated: false }],
};
const member = (u: string, l: string, h: string, d: number) => ({ u, c: u.slice(u.lastIndexOf('[') + 1, -1), l, h, d });
const column = (u: string) => [{ u, c: u, l: '[Measures].[MeasuresLevel]', h: '[Measures]', d: 0 }];
const territory = (c: string) => [member(`[Markets].[${c}]`, '[Markets].[Territory]', '[Markets]', 1)];
const year = (c: string) => [member(`[Time].[${c}]`, '[Time].[Years]', '[Time]', 1)];
const cell = (v: number | null): [number | null, string | null] => [v, v === null ? null : String(v)];
/** The measures a query asks for, in order. */
const asked = (mdx: string) => /\{(\[Measures\][^}]*)\} ON COLUMNS/.exec(mdx)![1].split(', ');

const measures = ['Sales', 'Average', 'Buyers'].map((n) => ({ id: n, kind: 'base' as const, base: `[Measures].[${n}]`, caption: n }));
const spec: AnalysisSpec = { ...ANALYSIS, measures, view: 'table', options: { ...ANALYSIS.options, grandTotalRows: false } };
const ROWS: Record<string, number[]> = { Sales: [10, 20], Average: [4, 6], Buyers: [3, 3] };
const TOTAL: Record<string, number> = { Sales: 30, Average: 5, Buyers: 4 };
const nameOf = (u: string) => ['Sales', 'Average', 'Buyers'].find((n) => u.includes(n))!;

const queries: string[] = [];
/** A cube that answers the report's query with `rows` rows, and totals queries with the cube's own totals. */
function cube(rows: number, headers: (c: string) => ReturnType<typeof territory>, names: string[], totals: 'answer' | 'fail' = 'answer') {
  return async (mdx: string): Promise<CellSetJson> => {
    queries.push(mdx);
    const ms = asked(mdx);
    const total = /Levels\(0\)|__rt/.test(mdx);
    if (total && totals === 'fail') throw new Error('no totals today');
    return total
      ? { columns: ms.map(column), rows: [headers('All')], cells: [ms.map((m) => cell(TOTAL[nameOf(m)]))] }
      : { columns: ms.map(column), rows: names.slice(0, rows).map(headers), cells: names.slice(0, rows).map((_, i) => ms.map((m) => cell(ROWS[nameOf(m)][i]))) };
  };
}

const cubeWidget = (s: AnalysisSpec, x: Partial<DashboardWidget> = {}): DashboardWidget => ({ id: 'w', type: 'analysis', title: '', showTitle: false, viewOverride: 'kpi', query: { kind: 'analysis', spec: s }, ...x });
const show = (widget: DashboardWidget, more: Partial<Parameters<typeof AnalysisWidget>[0]> = {}) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <AnalysisWidget widget={widget} params={{}} setParam={() => {}} refreshKey={0} {...more} />
    </QueryClientProvider>,
  );
const tiles = () => [...document.querySelectorAll('.text-2xl')].map((e) => e.textContent);
const expectTiles = (values: string[]) => waitFor(() => expect(tiles()).toEqual(values));

beforeEach(() => {
  queries.length = 0;
  vi.spyOn(olapApi, 'cube').mockResolvedValue(CUBE);
  vi.spyOn(olapApi, 'members').mockResolvedValue({ members: [member('[Time].[2004].[QTR1].[Jan]', '[Time].[Months]', '[Time]', 3), member('[Time].[2005].[QTR1].[Jan]', '[Time].[Months]', '[Time]', 3)], total: 2, truncated: false });
});
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});
const serve = (answer: (mdx: string) => Promise<CellSetJson>) => vi.spyOn(builderApi, 'chart').mockImplementation((body) => answer(body.mdx) as never);

describe('tiles on a cube', () => {
  it('one row: the row itself', async () => {
    serve(cube(1, territory, ['EMEA', 'NA']));
    show(cubeWidget(spec));
    await expectTiles(['10', '4', '3']);
  });

  it('several rows: the cube’s own totals, though the analysis has grand totals off', async () => {
    serve(cube(2, territory, ['EMEA', 'NA']));
    show(cubeWidget(spec));
    await expectTiles(['30', '5', '4']);
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('a KPI widget without a chosen measure does the same', async () => {
    serve(cube(2, territory, ['EMEA', 'NA']));
    show(cubeWidget(spec, { type: 'kpi', viewOverride: null }), { kpi: true });
    await expectTiles(['30', '5', '4']);
  });

  it('no totals: sums add up, the rest are dashes, and the widget says why', async () => {
    serve(cube(2, territory, ['EMEA', 'NA'], 'fail'));
    show(cubeWidget(spec));
    await expectTiles(['30', '—', '—']);
    await waitFor(() => expect(screen.getByRole('status').textContent).toContain('no totals today'));
  });

  it.each([[1, ['10', '4', '3']], [2, ['30', '5', '4']]])('under a dashboard period, with years on the rows (%i of them)', async (rows, values) => {
    serve(cube(rows, year, ['2004', '2005']));
    const years: AnalysisSpec = { ...spec, rows: [{ level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years' }] };
    show(cubeWidget(years), { time: { parameter: 'period' }, params: { period: [dateValue('2004-01-01'), dateValue('2005-01-31')] } });
    await expectTiles(values);
    // the sum limits itself to the period, so its total reads All, not an aggregate of the years
    const sums = queries.filter((q) => q.includes('[Measures].[__Sales]} ON COLUMNS') && q.includes('Levels(0)'));
    expect(sums).toHaveLength(1);
    expect(sums[0]).not.toContain('__rt');
  });

  it('a table says why its totals are blank', async () => {
    serve(cube(2, territory, ['EMEA', 'NA'], 'fail'));
    show(cubeWidget({ ...spec, options: { ...spec.options, grandTotalRows: true } }, { viewOverride: null }));
    await waitFor(() => expect(screen.getByRole('status').textContent).toContain('no totals today'));
  });
});

describe.each([['a dataset', 'sales-dataset'], ['a model', 'steel-wheels.xmi']])('tiles on %s', (_, domain) => {
  const aggs = ['SUM', 'COUNT', 'AVERAGE', 'COUNT_DISTINCT'] as const;
  const chart: ModelChartSpec = {
    version: 1, kind: 'modelChart', title: 'Orders', source: { domain, model: 'M' },
    dimensions: [{ column: 'REGION', category: 'c', caption: 'Region', dataType: 'STRING' }],
    measures: aggs.map((agg) => ({ column: 'AMOUNT', category: 'c', caption: agg, dataType: 'NUMERIC', agg })),
    filters: [], limit: 1000, view: 'kpi', encoding: { x: 'REGION' }, options: { legend: 'top', dataLabels: false, palette: 'studio' },
  };
  const answer = (rows: number, truncated = false): CellSetJson => ({
    columns: aggs.map((a) => column(`m:AMOUNT:${a}`)),
    rows: ['EMEA', 'NA'].slice(0, rows).map((r) => [{ u: `REGION=${r}`, c: r, l: 'REGION', h: '', d: 0 }]),
    cells: [[10, 2, 4, 3], [20, 3, 6, 3]].slice(0, rows).map((r) => r.map(cell)),
    truncated,
  });
  const widget: DashboardWidget = { id: 'w', type: 'analysis', title: '', showTitle: false, query: { kind: 'chart', spec: chart } };

  it('one row: the row itself', async () => {
    vi.spyOn(modelChartApi, 'run').mockResolvedValue(answer(1));
    show(widget);
    await expectTiles(['10', '2', '4', '3']);
  });

  it('several rows: sums and counts add up, averages and distinct counts don’t', async () => {
    vi.spyOn(modelChartApi, 'run').mockResolvedValue(answer(2));
    show(widget);
    await expectTiles(['30', '5', '—', '—']);
  });

  it('part of the rows: nothing adds up to the total', async () => {
    vi.spyOn(modelChartApi, 'run').mockResolvedValue(answer(2, true));
    show(widget);
    await expectTiles(['—', '—', '—', '—']);
  });

  it.each([[1, ['10', '2', '4', '3']], [2, ['30', '5', '—', '—']]])('under a dashboard period on its date column (%i rows)', async (rows, values) => {
    const run = vi.spyOn(modelChartApi, 'run').mockResolvedValue(answer(rows));
    const bound = { ...widget, bindings: [{ parameter: 'period', target: { kind: 'metaColumn' as const, column: 'ORDERED', category: 'c', caption: 'Ordered', dataType: 'DATE' } }] };
    show(bound, { time: { parameter: 'period' }, params: { period: [dateValue('2004-01-01'), dateValue('2005-01-31')] } });
    await expectTiles(values);
    expect(run.mock.calls[0][0].filters?.length).toBeGreaterThan(0);
  });
});
