/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { buildPivot } from '@studio/common/lib/pivot';
import type { CellSetJson, MetaModel, ModelChartSpec } from '@studio/common/lib/types';
import { startingReport } from './builder';
import { inlineOk } from './inline';
import { addChartField, chartProblem, chartToTable, drawingSpec, reshape, setEncoding, tableToChart } from './modelChart';
import { fieldsOf } from './tableSpec';

const MODEL = {
  domain: 'orders.xmi', model: 'M', name: 'Orders',
  categories: [{ id: 'c1', name: 'Orders', columns: [
    { id: 'REGION', name: 'Region', dataType: 'STRING' },
    { id: 'STATUS', name: 'Status', dataType: 'STRING' },
    { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' },
  ] }],
} as unknown as MetaModel;
const F = fieldsOf(MODEL);
const f = (id: string) => F.find((x) => x.id === id)!;
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });

describe('charts on a model (CWBA-305)', () => {
  it('turns a table into a chart and back, keeping the fields', () => {
    const t = startingReport(MODEL, 'Orders');
    const c = tableToChart(t);
    expect(c.dimensions.map((d) => d.column)).toEqual(['REGION', 'STATUS']);
    expect(c.measures.map((x) => [x.column, x.agg])).toEqual([['AMOUNT', 'SUM']]);
    expect(c.encoding).toEqual({ x: 'REGION', color: 'STATUS' });
    expect(c.source).toMatchObject({ domain: 'orders.xmi', model: 'M' });
    const back = chartToTable(c);
    expect(back.columns.map((x) => [x.column, x.aggregation])).toEqual([['REGION', 'NONE'], ['STATUS', 'NONE'], ['AMOUNT', 'SUM']]);
    // a table with no numbers counts rows
    const names = { ...t, columns: t.columns.filter((x) => x.column !== 'AMOUNT') };
    expect(tableToChart(names).measures).toMatchObject([{ column: 'REGION', agg: 'COUNT' }]);
  });

  it('puts clicked fields where a chart needs them', () => {
    let c: ModelChartSpec = { ...tableToChart(startingReport(MODEL, 'O')), dimensions: [], measures: [], encoding: {} };
    expect(chartProblem(c)).toMatch(/measure/);
    c = addChartField(c, f('AMOUNT'));
    c = addChartField(c, f('REGION'));
    c = addChartField(c, f('STATUS'));
    expect(c.encoding).toEqual({ x: 'REGION', color: 'STATUS' });
    expect(c.measures.map((x) => x.column)).toEqual(['AMOUNT']);
    expect(chartProblem(c)).toBeNull();
    c = setEncoding(c, 'color', null);
    expect(c.dimensions.map((d) => d.column)).toEqual(['REGION']);
    c = setEncoding(c, 'x', f('STATUS'));
    expect(c.encoding.x).toBe('STATUS');
    expect(c.dimensions.map((d) => d.column)).toEqual(['STATUS']);
  });

  it('draws a second dimension as the series', () => {
    const c = tableToChart(startingReport(MODEL, 'O'));
    // the server's answer: every dimension on the rows
    const cs: CellSetJson = {
      columns: [[m('m:AMOUNT:SUM', 'Amount')]],
      rows: [[m('REGION=EMEA', 'EMEA'), m('STATUS=Shipped', 'Shipped')], [m('REGION=EMEA', 'EMEA'), m('STATUS=Open', 'Open')], [m('REGION=NA', 'NA'), m('STATUS=Shipped', 'Shipped')]],
      cells: [[[10, '10']], [[5, '5']], [[7, '7']]],
    };
    const r = reshape(c, cs);
    expect(r.rows.map((t) => t[0].c)).toEqual(['EMEA', 'NA']);
    expect(r.columns.map((t) => t[0].c)).toEqual(['Shipped', 'Open']);
    expect(r.cells).toEqual([[[10, '10'], [5, '5']], [[7, '7'], [null, null]]]);
    const pivot = buildPivot(drawingSpec(c), r, () => 0);
    expect(pivot.rows.map((row) => row.values)).toEqual([[10, 5], [7, null]]);
    expect(pivot.columns.map((col) => col.path.map((p) => p.caption))).toEqual([['Shipped'], ['Open']]);
  });

  it('checks a stored chart on load', () => {
    const c = tableToChart(startingReport(MODEL, 'O'));
    expect(inlineOk({ kind: 'chart', spec: c })).toBe(true);
    expect(inlineOk({ kind: 'chart', spec: { ...c, measures: [] } })).toBe(false);
    expect(inlineOk({ kind: 'chart', spec: { ...c, source: { domain: '', model: 'M' } } })).toBe(false);
    expect(inlineOk({ kind: 'chart', spec: { ...c, kind: 'analysis' } })).toBe(false);
    expect(inlineOk({ kind: 'chart', spec: { ...c, dimensions: [...c.dimensions, ...c.dimensions] } })).toBe(false);
  });
});
