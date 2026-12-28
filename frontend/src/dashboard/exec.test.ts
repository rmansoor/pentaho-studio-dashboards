/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient } from '@tanstack/react-query';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ANALYSIS, META, REPORT, TERRITORY, TERRITORY_COL, dashboard, widget } from './testFixtures';

const io = vi.hoisted(() => ({ read: vi.fn(), cube: vi.fn() }));
vi.mock('@studio/common/lib/repo', () => ({ readJsonFile: io.read }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), olapApi: { cube: io.cube } }));

const { dashboardExec, textHash, withInsightUnits } = await import('./exec');

const WHATIF = { ...ANALYSIS, measures: [...ANALYSIS.measures, { id: 'proj', kind: 'calc' as const, caption: 'Projected sales', expression: '[Measures].[Sales] * (1 + Param("price", 0) / 100)' }] };
const FILES: Record<string, unknown> = { '/a.xview': ANALYSIS, '/r.xtable': REPORT, '/w.xview': WHATIF };
beforeEach(() => {
  vi.clearAllMocks();
  io.read.mockImplementation(async (p: string) => {
    if (!(p in FILES)) throw new Error('not found');
    return FILES[p];
  });
  io.cube.mockResolvedValue(META);
});

const territory = [{ name: 'territory', label: 'Territory', type: 'members' as const, defaults: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }];

describe('dashboardExec (snapshots the server runs scheduled dashboards with)', () => {
  it('snapshots a bound analysis with the parameter as an overridable member set', async () => {
    const spec = dashboard([widget({ id: 'a', type: 'analysis', path: '/a.xview', bindings: [{ parameter: 'territory', target: TERRITORY }] })], territory);
    const { widgets } = await dashboardExec(spec, new QueryClient());
    const snap = widgets.a as { mdx: string; params: { name: string; label: string; values: unknown[]; allowAll?: boolean }[]; totalsMdx: string | null };
    expect(snap.mdx).toContain('[Markets].[EMEA]');
    expect(snap.totalsMdx).toBeTruthy();
    expect(snap.params).toEqual([{ name: 'territory', label: 'Territory', level: '[Markets].[Territory]', hierarchy: '[Markets]', values: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], allowAll: true }]);
  });

  it('says which query the analysis held, the way Java hashes a text (CWBA-446)', async () => {
    expect(textHash('abc')).toBe(96354);
    expect(textHash('SELECT {[Märkte].[日本 😀]} ON COLUMNS')).toBe(932021445); // the same text and number are in SavedAnalysisWidgetTest
    const bound = { type: 'analysis' as const, bindings: [{ parameter: 'territory', target: TERRITORY }] };
    io.read.mockResolvedValue({ ...ANALYSIS, exec: { mdx: 'abc' } });
    const { widgets } = await dashboardExec(dashboard([widget({ id: 'a', path: '/a.xview', ...bound }), widget({ id: 'c', query: { kind: 'analysis', spec: ANALYSIS }, ...bound })], territory), new QueryClient());
    expect((widgets.a as { from?: number }).from).toBe(96354);
    expect(widgets.c).not.toHaveProperty('from');
  });

  it('always snapshots a cube chart built in the dashboard, and never one on a model (CWBA-308)', async () => {
    const spec = dashboard([
      widget({ id: 'c', type: 'analysis', query: { kind: 'analysis', spec: ANALYSIS } }),
      widget({ id: 't', type: 'report', query: { kind: 'report', spec: REPORT } }),
    ]);
    const { widgets } = await dashboardExec(spec, new QueryClient());
    expect((widgets.c as { mdx: string }).mdx).toContain('SELECT');
    expect(widgets.t).toBeUndefined(); // tables and model charts are built on the server
    expect(io.read).not.toHaveBeenCalled(); // nothing to read: the definition is in the dashboard
  });

  it('snapshots a bound report with the parameter as an IN filter', async () => {
    const spec = dashboard([widget({ id: 'r', type: 'report', path: '/r.xtable', bindings: [{ parameter: 'territory', target: TERRITORY_COL }] })], territory);
    const snap = (await dashboardExec(spec, new QueryClient())).widgets.r as { query: { filters: unknown[] }; params: { name: string }[] };
    expect(snap.query.filters).toEqual([{ column: 'BC_CUSTOMER_W_TER_TERRITORY', op: 'IN', values: ['EMEA'], combine: 'AND', param: 'territory' }]);
    expect(snap.params.map((p) => p.name)).toEqual(['territory']);
  });

  it('always snapshots a configured KPI tile (its query is derived), even unbound', async () => {
    const spec = dashboard([widget({ id: 'k', type: 'kpi', path: '/a.xview', kpi: { measure: '[Measures].[Sales]', compareLevel: '[Time].[Months]', compare: 'yearAgo', sparkline: true } })]);
    const snap = (await dashboardExec(spec, new QueryClient())).widgets.k as { mdx: string };
    expect(snap.mdx).toContain('Lag(12)');
    expect(snap.mdx).toContain('[Time].[Months].Members');
  });

  it('skips a KPI tile whose settings can’t run, and an old-style KPI widget that isn’t bound', async () => {
    const spec = dashboard([
      widget({ id: 'bad', type: 'kpi', path: '/a.xview', kpi: { measure: '[Measures].[Sales]', compare: 'target' } }),
      widget({ id: 'old', type: 'kpi', path: '/a.xview' }),
    ]);
    expect((await dashboardExec(spec, new QueryClient())).widgets).toEqual({});
  });

  it('skips unbound widgets, text widgets, widgets without a file, and date or number parameters', async () => {
    const spec = dashboard(
      [
        widget({ id: 'free', type: 'analysis', path: '/a.xview' }),
        widget({ id: 'txt', type: 'text', text: 'hi', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
        widget({ id: 'nofile', type: 'analysis', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
        widget({ id: 'dated', type: 'analysis', path: '/a.xview', bindings: [{ parameter: 'when', target: TERRITORY }] }),
      ],
      [...territory, { name: 'when', label: 'When', type: 'dateRange', defaults: [] }],
    );
    expect((await dashboardExec(spec, new QueryClient())).widgets).toEqual({});
    expect(io.read).not.toHaveBeenCalled();
  });

  it('skips a binding of the other kind (a report column on an analysis, a cube level on a report)', async () => {
    const spec = dashboard(
      [
        widget({ id: 'a', type: 'analysis', path: '/a.xview', bindings: [{ parameter: 'territory', target: TERRITORY_COL }] }),
        widget({ id: 'r', type: 'report', path: '/r.xtable', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
      ],
      territory,
    );
    expect((await dashboardExec(spec, new QueryClient())).widgets).toEqual({});
  });

  it('skips a widget whose file can’t be read and still snapshots the others; reads each file once', async () => {
    const bind = [{ parameter: 'territory', target: TERRITORY }];
    const spec = dashboard(
      [
        widget({ id: 'gone', type: 'analysis', path: '/missing.xview', bindings: bind }),
        widget({ id: 'a1', type: 'analysis', path: '/a.xview', bindings: bind }),
        widget({ id: 'a2', type: 'analysis', path: '/a.xview', bindings: bind }),
      ],
      territory,
    );
    const { widgets } = await dashboardExec(spec, new QueryClient());
    expect(Object.keys(widgets)).toEqual(['a1', 'a2']);
    expect(io.read.mock.calls.filter(([p]) => p === '/a.xview')).toHaveLength(1);
    expect(io.cube).toHaveBeenCalledTimes(1);
  });

  it('uses the parameter name when it has no label, and no values when it has no defaults', async () => {
    const spec = dashboard([widget({ id: 'a', type: 'analysis', path: '/a.xview', bindings: [{ parameter: 'loose', target: TERRITORY }] })]);
    const snap = (await dashboardExec(spec, new QueryClient())).widgets.a as { params: { label: string; values: unknown[] }[] };
    expect(snap.params[0]).toMatchObject({ label: 'loose', values: [] });
  });

  describe('the dashboard period (CWBA-196)', () => {
    const period = [{ name: 'period', label: 'Period', type: 'dateRange' as const, defaults: [{ u: 'td:quarter', c: 'Quarter to date' }] }];
    const timed = (widgets: Parameters<typeof dashboard>[0]) => ({ ...dashboard(widgets, period), time: { parameter: 'period', compare: 'yearAgo' as const, asOf: '2005-05-31' } });
    const BY_YEAR = { ...ANALYSIS, columns: [{ level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years' }] };
    const DATED = { ...REPORT, columns: [{ id: 'd', column: 'BC_ORDERS_ORDERDATE', category: 'o', caption: 'Order date', dataType: 'DATE', aggregation: 'NONE', summary: 'NONE' }, ...REPORT.columns] } as typeof REPORT;

    it('marks a cube widget for the server: the finest dated level, filled in when the schedule runs', async () => {
      const snap = (await dashboardExec(timed([widget({ id: 'a', type: 'analysis', path: '/a.xview' })]), new QueryClient())).widgets.a as { mdx: string; params: { name: string; values: unknown[] }[]; period: unknown };
      expect(snap.period).toEqual({ param: 'period', kind: 'olap', level: '[Time].[Months]', hierarchy: '[Time]', dateFormat: "[yyyy].['QTR'q].[MMM]", onRows: false });
      expect(snap.mdx).toContain('/*@p:period*/');
      expect(snap.params.find((p) => p.name === 'period')?.values).toEqual([]);
    });

    it('limits measures to the window, through the same marker, when the widget shows its time hierarchy', async () => {
      FILES['/y.xview'] = BY_YEAR;
      const snap = (await dashboardExec(timed([widget({ id: 'y', type: 'analysis', path: '/y.xview' })]), new QueryClient())).widgets.y as { mdx: string };
      expect(snap.mdx).toContain('Aggregate(Intersect(Descendants([Time].CurrentMember, [Time].[Months]), /*@p:period*/{[Time].[Months].Members}/*@/p*/), [Measures].[Sales])');
    });

    it('snapshots a KPI tile with its settings under the period', async () => {
      const spec = timed([widget({ id: 'k', type: 'kpi', path: '/a.xview', kpi: { measure: '[Measures].[Sales]', compareLevel: '[Time].[Months]', compare: 'yearAgo', sparkline: true } })]);
      const snap = (await dashboardExec(spec, new QueryClient())).widgets.k as { mdx: string; period: { kpi: { compareLevel?: string; compare: string; sparkline: boolean } } };
      expect(snap.period.kpi).toMatchObject({ compare: 'none', sparkline: false });
      expect(snap.period.kpi.compareLevel).toBeUndefined();
      expect(snap.mdx).not.toContain('Lag(12)');
    });

    it('marks a report on its first date column, and leaves a report without one alone', async () => {
      FILES['/d.xtable'] = DATED;
      const spec = timed([widget({ id: 'd', type: 'report', path: '/d.xtable' }), widget({ id: 'r', type: 'report', path: '/r.xtable' })]);
      const { widgets } = await dashboardExec(spec, new QueryClient());
      const snap = widgets.d as { query: { filters: { column: string; param?: string }[] }; period: unknown };
      expect(snap.period).toEqual({ param: 'period', kind: 'report', column: 'BC_ORDERS_ORDERDATE' });
      expect(snap.query.filters).toEqual([expect.objectContaining({ column: 'BC_ORDERS_ORDERDATE', param: 'period' })]);
      expect(widgets.r).toBeUndefined();
    });
  });

  it('snapshots what-if formulas with a marker holding the default, and the slider\'s bounds (CWBA-148)', async () => {
    const price = [{ name: 'price', label: 'Price change %', type: 'scenario' as const, defaults: [{ u: 'n:5', c: '+5' }] }];
    const slider = widget({ id: 's', type: 'prompt', prompt: { parameter: 'price', control: 'scenario', multi: false, source: { type: 'static', values: [] }, range: { min: -20, max: 20, step: 1 } } });
    const spec = dashboard([slider, widget({ id: 'w', type: 'analysis', path: '/w.xview' }), widget({ id: 'plain', type: 'analysis', path: '/a.xview' })], price);
    const { widgets } = await dashboardExec(spec, new QueryClient());
    const snap = widgets.w as { mdx: string; params: { name: string }[] };
    expect(snap.mdx).toContain('[Measures].[Sales] * (1 + /*@p:price*/5/*@/p*/ / 100)');
    expect(snap.params).toEqual([{ name: 'price', label: 'Price change %', type: 'number', values: [{ u: 'n:5', c: '5' }], min: -20, max: 20 }]);
    // an analysis that doesn't use it needs no snapshot
    expect(widgets.plain).toBeUndefined();
  });
});

describe('withInsightUnits (CWBA-153: the period an insight widget’s rows run over, for the PDF)', () => {
  it('records months for a trend and null for a breakdown, and leaves other widgets alone', async () => {
    const TREND = { ...ANALYSIS, rows: [{ level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Months' }] };
    FILES['/t.xview'] = TREND;
    const spec = dashboard([
      widget({ id: 't', type: 'analysis', path: '/t.xview', insight: { show: true } }),
      widget({ id: 'a', type: 'analysis', path: '/a.xview', insight: { show: true, unit: 'year' } }),
      widget({ id: 'off', type: 'analysis', path: '/t.xview', insight: { show: false } }),
      widget({ id: 'gone', type: 'analysis', path: '/missing.xview', insight: { show: true, unit: 'month' } }),
      widget({ id: 'r', type: 'report', path: '/r.xtable', insight: { show: true } }),
    ]);
    const next = await withInsightUnits(spec, new QueryClient());
    const unit = (id: string) => next.widgets.find((w) => w.id === id)?.insight;
    expect(unit('t')).toEqual({ show: true, unit: 'month' });
    expect(unit('a')).toEqual({ show: true, unit: null });
    expect(unit('off')).toEqual({ show: false });
    // a document that can't be read keeps what it had; reports have no insights
    expect(unit('gone')).toEqual({ show: true, unit: 'month' });
    expect(unit('r')).toEqual({ show: true });
    // an analysis setting that turns out to be a report isn't changed
    FILES['/x.xview'] = REPORT;
    const odd = await withInsightUnits(dashboard([widget({ id: 'x', type: 'analysis', path: '/x.xview', insight: { show: true } })]), new QueryClient());
    expect(odd.widgets[0].insight).toEqual({ show: true });
  });
});
