/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec, MetaModel } from '@studio/common/lib/types';
import { startingReport } from './builder';
import { cleanFormats } from './inline';
import { migrateDashboard } from './spec';
import { MAX_RULES, RULE_COLORS, addRule, describeRule, removeRule, setFormat } from './tableSpec';

const MODEL = {
  domain: 'orders.xmi', model: 'M', name: 'Orders',
  categories: [{ id: 'c1', name: 'Orders', columns: [{ id: 'REGION', name: 'Region', dataType: 'STRING' }, { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' }] }],
} as unknown as MetaModel;
const table = startingReport(MODEL, 'Orders');
const amount = table.columns.find((c) => c.column === 'AMOUNT')!.id;

describe('table formats (CWBA-307)', () => {
  it('sets a number format and adds, describes and removes rules', () => {
    let s = setFormat(table, amount, { category: 'currency', decimals: 2, currencySymbol: '€', scale: 'K' });
    s = addRule(s, amount, { kind: 'value', op: 'LT', values: [0], style: { color: RULE_COLORS.red.text, background: RULE_COLORS.red.fill } });
    s = addRule(s, amount, { kind: 'bar', bar: { color: '#9ecae1' } });
    const col = s.columns.find((c) => c.id === amount)!;
    expect(col.format).toEqual({ category: 'currency', decimals: 2, currencySymbol: '€', scale: 'K' });
    expect(col.rules!.map(describeRule)).toEqual(['Highlight < 0', 'Data bars']);
    expect(removeRule(s, amount, col.rules![0].id).columns.find((c) => c.id === amount)!.rules).toHaveLength(1);
    let many = s;
    for (let i = 0; i < 15; i++) many = addRule(many, amount, { kind: 'scale' });
    expect(many.columns.find((c) => c.id === amount)!.rules).toHaveLength(MAX_RULES);
  });

  it('keeps stored formats only as far as they’re valid', () => {
    const bad = {
      ...table,
      columns: table.columns.map((c) =>
        c.id === amount
          ? {
              ...c,
              format: { category: 'currency', decimals: 2, currencySymbol: '<b>' },
              style: { color: 'red; background:url(https://x.example/leak)', bold: true, fontSize: 200 },
              rules: [
                { id: 'a', kind: 'value', op: 'LT', values: [0], style: { color: '#b42318' } },
                { id: 'b', kind: 'value', op: 'LT', values: [0], style: { background: 'url(https://x.example/leak)' } },
                { id: 'c', kind: 'bar', bar: { color: 'expression(alert(1))' } },
                { id: 'd', kind: 'value', op: 'DROP', values: [0] },
                { id: 'e', kind: 'scale', scale: { low: '#ffffff', high: '#9ecae1' } },
                { id: 'f', kind: 'rank', rank: { dir: 'top', n: 10, percent: true }, style: { bold: true } },
              ],
            }
          : c,
      ),
    };
    const col = cleanFormats(bad).columns.find((c) => c.id === amount)!;
    expect(col.format).toBeUndefined(); // a symbol with markup voids the format
    expect(col.style).toEqual({ bold: true }); // only the valid parts of a style
    expect(col.rules!.map((r) => r.id)).toEqual(['a', 'e', 'f']);
  });

  it('cleans formats when a dashboard loads', () => {
    const dash = {
      version: 2, kind: 'dashboard', title: 'D', theme: 'light', rowHeight: 40, parameters: [],
      pages: [{ id: 'p1', title: 'P', layouts: { lg: [{ i: 'w1', x: 0, y: 0, w: 6, h: 8 }] } }],
      widgets: [{ id: 'w1', type: 'report', title: 'T', showTitle: true, query: { kind: 'report', spec: { ...table, columns: table.columns.map((c) => (c.id === amount ? { ...c, rules: [{ id: 'x', kind: 'bar', bar: { color: 'url(x)' } }, { id: 'y', kind: 'bar', bar: { color: '#a1d99b' } }] } : c)) } } }],
    } as unknown as DashboardSpec;
    const q = migrateDashboard(dash).widgets[0].query!;
    expect(q.kind === 'report' && q.spec.columns.find((c) => c.id === amount)!.rules).toEqual([{ id: 'y', kind: 'bar', bar: { color: '#a1d99b' } }]);
  });
});

describe('table sparklines and trends (CWBA-793)', () => {
  it('keeps a column’s small chart only as a line or bars', () => {
    const cols = (sparkline: unknown) => cleanFormats({ ...table, columns: table.columns.map((c) => (c.id === amount ? { ...c, sparkline } : c)) }).columns.find((c) => c.id === amount)!.sparkline;
    expect(cols({ type: 'bar', by: 'MONTH' })).toEqual({ type: 'bar', by: 'MONTH' });
    expect(cols({ type: 'line', by: '<script>' })).toEqual({ type: 'line' });
    expect(cols({ type: 'pie' })).toBeUndefined();
  });
});
