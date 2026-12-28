/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { buildPivot } from '@studio/common/lib/pivot';
import type { CellSetJson, DashboardLayoutItem, MetaModel } from '@studio/common/lib/types';
import { startingReport } from './builder';
import { drawingSpec, reshape, tableToChart } from './modelChart';
import { chartSummary, isDrawn, nudge, placeText } from './a11y';

/* CWBA-167: what a screen reader hears about a chart, and widgets moved and resized with the keyboard. */

const MODEL = {
  domain: 'orders.xmi', model: 'M', name: 'Orders',
  categories: [{ id: 'c1', name: 'Orders', columns: [{ id: 'REGION', name: 'Region', dataType: 'STRING' }, { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' }] }],
} as unknown as MetaModel;
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });

describe('chart summaries (CWBA-167)', () => {
  it('describes a drawn chart from its data, and nothing for tables and tiles', () => {
    const c = { ...tableToChart(startingReport(MODEL, 'Orders')), view: 'column' as const };
    const cs: CellSetJson = { columns: [[m('m:AMOUNT:SUM', 'Amount')]], rows: [[m('REGION=EMEA', 'EMEA')], [m('REGION=NA', 'NA')], [m('REGION=APAC', 'APAC')]], cells: [[[10, '10']], [[25, '25']], [[4, '4']]] };
    const model = buildPivot(drawingSpec(c), reshape(c, cs), () => 0);
    expect(chartSummary('column', 'Sales by region', model)).toBe('Column: Sales by region. 3 values of Amount. Highest: NA, 25. Lowest: APAC, 4.');
    expect(chartSummary('line', 'Sales by region', model)).toContain('From EMEA, 10, to APAC, 4.');
    expect(chartSummary('table', 'Sales', model)).toBeNull();
    expect(chartSummary('kpi', 'Sales', model)).toBeNull();
    expect(chartSummary('column', 'Sales', null)).toBeNull();
    expect([isDrawn('pie'), isDrawn('table'), isDrawn(undefined)]).toEqual([true, false, false]);
  });
});

describe('keyboard arranging (CWBA-167)', () => {
  const items: DashboardLayoutItem[] = [
    { i: 'a', x: 0, y: 0, w: 6, h: 4 },
    { i: 'b', x: 6, y: 0, w: 6, h: 4 },
    { i: 'c', x: 0, y: 4, w: 12, h: 3 },
  ];
  const at = (l: DashboardLayoutItem[] | null, id: string) => l?.find((x) => x.i === id);

  it('moves one column or row at a time, inside the grid', () => {
    expect(at(nudge(items, 'a', 'ArrowRight', false, 12), 'a')).toMatchObject({ x: 1, y: 0 });
    expect(nudge(items, 'a', 'ArrowLeft', false, 12)).toBeNull();
    expect(nudge(items, 'b', 'ArrowRight', false, 12)).toBeNull();
    expect(nudge(items, 'a', 'ArrowUp', false, 12)).toBeNull();
  });

  it('changes places with the widget it touches when moved up or down', () => {
    const down = nudge(items, 'a', 'ArrowDown', false, 12)!;
    expect(at(down, 'a')).toMatchObject({ y: 3 });
    expect(at(down, 'c')).toMatchObject({ y: 0 });
    const up = nudge(items, 'c', 'ArrowUp', false, 12)!;
    expect(at(up, 'c')).toMatchObject({ y: 0 });
    expect(at(up, 'a')).toMatchObject({ y: 3 });
  });

  it('resizes with Shift, keeping the smallest size and the grid width', () => {
    expect(at(nudge(items, 'a', 'ArrowDown', true, 12), 'a')).toMatchObject({ w: 6, h: 5 });
    expect(at(nudge(items, 'a', 'ArrowLeft', true, 12), 'a')).toMatchObject({ w: 5 });
    expect(nudge(items, 'b', 'ArrowRight', true, 12)).toBeNull();
    expect(nudge([{ i: 's', x: 0, y: 0, w: 2, h: 2 }], 's', 'ArrowUp', true, 12)).toBeNull();
    expect(placeText('Sales', { i: 'a', x: 2, y: 4, w: 6, h: 5 }, false)).toBe('Sales moved to column 3, row 5.');
    expect(placeText('Sales', { i: 'a', x: 2, y: 4, w: 6, h: 5 }, true)).toBe('Sales is now 6 columns wide and 5 rows high.');
  });
});
