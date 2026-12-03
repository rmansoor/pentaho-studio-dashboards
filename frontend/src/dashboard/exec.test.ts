import { QueryClient } from '@tanstack/react-query';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ANALYSIS, META, REPORT, TERRITORY, TERRITORY_COL, dashboard, widget } from './testFixtures';

const io = vi.hoisted(() => ({ read: vi.fn(), cube: vi.fn() }));
vi.mock('@studio/common/lib/repo', () => ({ readJsonFile: io.read }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), olapApi: { cube: io.cube } }));

const { dashboardExec } = await import('./exec');

const FILES: Record<string, unknown> = { '/a.xview': ANALYSIS, '/r.xtable': REPORT };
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
});
