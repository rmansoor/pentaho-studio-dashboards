/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it, vi } from 'vitest';
import type { CellSetJson } from '@studio/common/lib/types';
import { askDashboard, asWidgetSpec, cubeFilters, resultOf, MAX_ROWS, type AskStep } from './askDashboard';
import { META, TERRITORY, dashboard, widget } from './testFixtures';
import { arithmetic } from './AskPanel';

const m = (u: string, c: string, l = '') => ({ u, c, l, h: '', d: 0 });
const CELLS: CellSetJson = {
  columns: [[m('[Measures].[Sales]', 'Sales')]],
  rows: [[m('[Time].[2004].[QTR1]', 'QTR1')], [m('[Time].[2004].[QTR2]', 'QTR2')]],
  cells: [[[1080741.27, '1,080,741']], [[880000, '880,000']]],
};
const QUERY = { title: 'Sales by quarter', problem: null, chart: 'line' as const, rows: ['[Time].[Quarters]'], columns: [], measures: ['[Measures].[Sales]'], filters: [], latest: null, top: null };
const step = (s: Partial<AskStep>): AskStep => ({ action: 'query', queries: [], text: '', figures: [], problem: null, ...s });

describe('ask this dashboard (CWBA-157)', () => {
  it('turns a cell set into rows the server checks figures against', () => {
    const r = resultOf('q1', CELLS, () => 'Sales');
    expect(r).toEqual({ id: 'q1', columns: ['Row', 'Sales'], rows: [['QTR1', 1080741.27], ['QTR2', 880000]], truncated: false });
    const many: CellSetJson = { ...CELLS, rows: Array.from({ length: MAX_ROWS + 5 }, (_, i) => [m(`[x].[${i}]`, String(i))]), cells: Array.from({ length: MAX_ROWS + 5 }, () => [[1, '1']]) };
    const big = resultOf('q2', many, () => 'Sales');
    expect(big.rows).toHaveLength(MAX_ROWS);
    expect(big.truncated).toBe(true);
    // captions that repeat across periods carry their path, so the model can tell QTR1 2004 from QTR1 2005
    const quarters: CellSetJson = { ...CELLS, rows: [[m('[Time].[2004].[QTR1]', 'QTR1')], [m('[Time].[2005].[QTR1]', 'QTR1')]] };
    expect(resultOf('q3', quarters, () => 'Sales').rows?.map((r) => r[0])).toEqual(['2004 QTR1', '2005 QTR1']);
  });

  it('applies the filters bound to the cube, and says which', () => {
    const spec = dashboard(
      [
        widget({ id: 'a', type: 'analysis', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
        widget({ id: 'b', type: 'analysis', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
        widget({ id: 'r', type: 'report', bindings: [{ parameter: 'status', target: { kind: 'metaColumn', column: 'S', category: 'C', caption: 'Status', dataType: 'STRING' } }] }),
      ],
      [{ name: 'territory', label: 'Territory', type: 'members', defaults: [] }, { name: 'status', label: 'Status', type: 'members', defaults: [] }],
    );
    const { filters, described, bindings } = cubeFilters(spec, ['a', 'b'], { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], status: [{ u: 'Shipped', c: 'Shipped' }] });
    expect(bindings).toHaveLength(1); // one per parameter and level, and none from the report
    expect(described).toEqual(['Territory: EMEA']);
    expect(filters).toHaveLength(1);
    expect(filters[0]).toMatchObject({ level: '[Markets].[Territory]' });
  });

  it('runs each step’s queries with the dashboard’s filters, then returns the answer with what it ran', async () => {
    const applied = [{ id: 'p-territory', kind: 'members' as const, mode: 'include' as const, level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory', members: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }];
    const steps = vi.fn()
      .mockResolvedValueOnce(step({ queries: [{ id: 'q1', query: QUERY }, { id: 'q2', query: { ...QUERY, rows: ['[Time].[Weeks]'] } }] }))
      .mockResolvedValueOnce(step({ action: 'answer', text: 'Sales fell.', figures: [{ label: 'QTR1', value: '1080741.27', query: 'q1' }] }));
    const runMdx = vi.fn().mockResolvedValue(CELLS);
    const answer = await askDashboard('Why did sales dip?', META, { title: 'D', widgets: [], filters: ['Territory: EMEA'] }, applied, { step: steps, members: async () => [], runMdx });
    expect(answer.text).toBe('Sales fell.');
    expect(answer.queries.map((q) => q.id)).toEqual(['q1', 'q2']);
    expect(answer.queries[0].result.rows?.[0]).toEqual(['QTR1', 1080741.27]);
    expect(answer.queries[1].result.error).toMatch(/Weeks/); // a bad query becomes an error result the model sees
    expect(runMdx).toHaveBeenCalledTimes(1);
    expect(runMdx.mock.calls[0][0]).toContain('[Markets].[EMEA]'); // the dashboard's filter is in the query
    const second = steps.mock.calls[1][0];
    expect(second.steps[0].results.map((r: { id: string }) => r.id)).toEqual(['q1', 'q2']);
    // a query added as a widget keeps its own filters, not the dashboard's (the widget listens to those)
    expect(asWidgetSpec(answer.queries[0].spec!).filters).toEqual([]);
  });

  it('gives up after too many steps', async () => {
    let n = 0;
    const steps = vi.fn().mockImplementation(async () => step({ queries: [{ id: `q${++n}`, query: QUERY }] }));
    await expect(askDashboard('q', META, { title: '', widgets: [], filters: [] }, [], { step: steps, members: async () => [], runMdx: async () => CELLS })).rejects.toThrow(/too many steps/);
  });

  it('shows how a worked-out figure was reached', () => {
    expect(arithmetic({ label: 'Up', value: '233841.13', query: 'q1', op: 'difference', of: ['1111260.1', '877418.97'] })).toBe(`${(1111260.1).toLocaleString()} − ${(877418.97).toLocaleString()}`);
    expect(arithmetic({ label: 'Top', value: '1089048.01', query: 'q1', op: 'max', of: [], column: 'Sales' })).toBe('highest Sales');
    expect(arithmetic({ label: 'Total', value: '1', query: 'q1', op: 'value' })).toBe('');
    expect(arithmetic({ label: 'Most growth', value: '3', query: 'q1', op: 'max', of: ['3', '2'], column: null })).toBe('highest of 3, 2');
    expect(arithmetic({ label: 'Drop', value: '56.35', query: 'q1', op: 'percent_change', of: ['475326.56', '1089048.01'], direction: 'down' })).toContain('(a fall)');
  });
});
