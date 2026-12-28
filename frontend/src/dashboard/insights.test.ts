/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { CellSetJson } from '@studio/common/lib/types';
import { columnsAddUp, fmt, insightFacts, numbersOutside, pct, phrase, tableFromCellSet, type InsightTable } from './insights';

const one = (labels: string[], values: number[]): InsightTable => ({ labels, series: [{ name: 'Sales', values, formatted: values.map(fmt) }] });
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

describe('numbers', () => {
  it('formats the way the PDF does', () => {
    expect([fmt(1234567.4), fmt(99.456), fmt(-1500), fmt(0.5)]).toEqual(['1,234,567', '99.46', '-1,500', '0.5']);
    expect([pct(25), pct(-81.25), pct(1234.56), pct(0.04)]).toEqual(['25.0', '81.3', '1,234.6', '0.0']);
  });
});

describe('a trend', () => {
  it('reports the latest change and the peak', () => {
    const facts = insightFacts({ table: one(['Dec', 'Jan', 'Feb', 'Mar'], [1300, 1000, 1200, 900]), measure: 'Sales', unit: 'month', sum: true, adds: true });
    expect(facts).toEqual([
      { kind: 'change', latest: 'Mar', previous: 'Feb', value: '900', was: '1,200', pct: '25.0', dir: 'down' },
      { kind: 'peak', label: 'Dec', value: '1,300', ago: 3 },
    ]);
    expect(phrase(facts, 'Sales', 'month')).toBe('Sales fell 25.0% in the latest month (Mar: 900, against 1,200 in Feb). It peaked 3 months ago at 1,300 (Dec).');
    // a peak at the previous point is in the change already
    expect(insightFacts({ table: one(['Jan', 'Feb', 'Mar'], [1000, 1200, 900]), measure: 'Sales', unit: 'month', sum: true, adds: true }).map((f) => f.kind)).toEqual(['change']);
  });

  it('compares with the same period a year earlier, by position', () => {
    // 13 months: Jan of one year (500) to Jan of the next (600)
    const values = [500, ...Array(11).fill(550), 600];
    const facts = insightFacts({ table: one([...MONTHS, 'Jan'], values), measure: 'Sales', unit: 'month', sum: true, adds: true });
    expect(facts.find((f) => f.kind === 'yearAgo')).toEqual({ kind: 'yearAgo', pct: '20.0', dir: 'up' });
    expect(phrase(facts, 'Sales', 'month')).toBe('Sales rose 9.1% in the latest month (Jan: 600, against 550 in Dec), up 20.0% on a year earlier.');
  });

  it('names what drove the change when the columns add up', () => {
    const t: InsightTable = {
      labels: ['Q1', 'Q2'],
      series: [
        { name: 'Classic Cars', values: [100, 160], formatted: ['100', '160'] },
        { name: 'Ships', values: [200, 220], formatted: ['200', '220'] },
        { name: 'Trains', values: [50, 40], formatted: ['50', '40'] },
      ],
    };
    // total 350 -> 420 (+70): Classic Cars +60 of it
    const facts = insightFacts({ table: t, measure: 'Sales', unit: 'quarter', sum: true, adds: true });
    expect(facts[0]).toMatchObject({ value: '420', was: '350', pct: '20.0', dir: 'up' });
    expect(facts.find((f) => f.kind === 'driver')).toEqual({ kind: 'driver', series: 'Classic Cars', delta: '60', share: '85.7', dir: 'up' });
    expect(phrase(facts, 'Sales', 'quarter')).toContain('Classic Cars made up 85.7% of the rise (60).');
    // Trains falling more than offsets: Classic Cars' +60 exceeds a +5 total, so no share is given
    const offset = { ...t, series: [t.series[0], t.series[1], { ...t.series[2], values: [50, -25] }] };
    expect(phrase(insightFacts({ table: offset, measure: 'Sales', unit: 'quarter', sum: true, adds: true }), 'Sales', 'quarter')).toContain('Classic Cars led the rise (60).');
    // different measures side by side don't add up: only the first is described, and nothing "drives" it
    const apart = insightFacts({ table: t, measure: 'Sales', unit: 'quarter', sum: false, adds: true });
    expect(apart[0]).toMatchObject({ value: '160', was: '100' });
    expect(apart.some((f) => f.kind === 'driver')).toBe(false);
  });

  it('notices a turn after a run, and outliers apart from the peak', () => {
    expect(insightFacts({ table: one(['a', 'b', 'c', 'd', 'e'], [10, 11, 12, 13, 12]), measure: 'Sales', unit: 'week', sum: true, adds: true })).toContainEqual({ kind: 'break', dir: 'down', run: 3 });
    // Q1..Q3 of the ten: 99.25 and 102.75, so anything above 108 stands out; 310 is the peak, said already
    const values = [100, 102, 98, 101, 99, 300, 100, 310, 97, 103];
    const facts = insightFacts({ table: one(values.map((_, i) => `P${i + 1}`), values), measure: 'Sales', unit: 'day', sum: true, adds: true });
    expect(facts).toContainEqual({ kind: 'outliers', items: [{ label: 'P6', value: '300' }] });
    expect(phrase(facts, 'Sales', 'day')).toContain('It peaked 2 days ago at 310 (P8). P6 (300) stands out above the usual range.');
  });

  it('says nothing about fewer than two points', () => {
    expect(insightFacts({ table: one(['Jan'], [5]), measure: 'Sales', unit: 'month', sum: true, adds: true })).toEqual([]);
  });
});

describe('a breakdown', () => {
  it('names the leader and the last with their shares, keeping the data’s own formatting', () => {
    const t: InsightTable = { labels: ['APAC', 'EMEA', 'Japan', 'NA'], series: [{ name: 'Sales', values: [1000, 5000, 500, 3500], formatted: ['$1,000', '$5,000', '$500', '$3,500'] }] };
    const facts = insightFacts({ table: t, measure: 'Sales', unit: null, sum: true, adds: true });
    expect(phrase(facts, 'Sales', null)).toBe('EMEA leads with 50.0% of Sales ($5,000); Japan is lowest at 5.0% ($500).');
  });

  it('names no outliers on fewer than 8 bars, where the spread is mostly noise (review of #29)', () => {
    const few = insightFacts({ table: one(['a', 'b', 'c', 'd', 'e'], [10, 11, 12, 13, 90]), measure: 'Sales', unit: null, sum: true, adds: true });
    expect(few.some((f) => f.kind === 'outliers')).toBe(false);
    const many = insightFacts({ table: one(['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i'], [10, 11, 12, 13, 12, 11, 10, 95, 99]), measure: 'Sales', unit: null, sum: true, adds: true });
    expect(many).toContainEqual({ kind: 'outliers', items: [{ label: 'h', value: '95' }] });
  });

  it('gives no shares of an average or a ratio, which have no whole (CWBA-411)', () => {
    const table = one(['France', 'Spain', 'Italy'], [0.4, 0.3, 0.1]);
    expect(phrase(insightFacts({ table, measure: 'Margin', unit: null, sum: true, adds: false }), 'Margin', null)).toBe('France leads with 0.4; Italy is lowest at 0.1.');
  });

  it('says nothing about an average across several columns: none of them is the whole (CWBA-411)', () => {
    const table: InsightTable = { labels: ['2004', '2005'], series: ['EMEA', 'NA'].map((name, i) => ({ name, values: [10 + i, 20 + i], formatted: [null, null] })) };
    expect(insightFacts({ table, measure: 'Average', unit: 'year', sum: true, adds: false })).toEqual([]);
    // several measures: the first is described by itself, as before
    expect(insightFacts({ table, measure: 'Average', unit: 'year', sum: false, adds: false }).map((f) => f.kind)).toEqual(['change']);
  });

  it('leaves shares out when values go below zero', () => {
    const facts = insightFacts({ table: one(['a', 'b'], [-10, 30]), measure: 'Margin', unit: null, sum: true, adds: true });
    expect(phrase(facts, 'Margin', null)).toBe('b leads with 30.');
  });
});

describe('checking an assistant’s wording', () => {
  const facts = insightFacts({ table: one(['Q3 2004', 'Q4 2004'], [1000, 1500]), measure: 'Sales', unit: 'quarter', sum: true, adds: true });
  it('accepts numbers from the facts, written with or without separators', () => {
    expect(numbersOutside('Sales jumped 50% to 1500 in Q4 2004, from 1,000 in Q3.', facts, 'Sales')).toEqual([]);
  });
  it('rejects any other number', () => {
    expect(numbersOutside('Sales jumped 50.0% to 1,500, the best in 3 years, and should reach 2,000.', facts, 'Sales')).toEqual(['2,000']);
    expect(numbersOutside('About 48% higher.', facts, 'Sales')).toEqual(['48']);
  });
});

describe('a cube result', () => {
  const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
  const cs: CellSetJson = {
    columns: [
      [m('[Markets].[APAC]', 'APAC'), m('[Measures].[Sales]', 'Sales')],
      [m('[Markets].[EMEA]', 'EMEA'), m('[Measures].[Sales]', 'Sales')],
    ],
    rows: [[m('[Time].[2004]', '2004')], [m('[Time].[2005]', '2005')]],
    cells: [
      [[10, '10'], [20, '20']],
      [[15, '15'], [null, null]],
    ],
  };
  it('becomes labels and one column per tuple, named by its members', () => {
    expect(tableFromCellSet(cs, () => '')).toEqual({
      labels: ['2004', '2005'],
      series: [
        { name: 'APAC', values: [10, 15], formatted: ['10', '15'] },
        { name: 'EMEA', values: [20, null], formatted: ['20', null] },
      ],
    });
    expect(columnsAddUp(cs)).toBe(true);
    expect(columnsAddUp({ ...cs, columns: [[m('[Measures].[Sales]', 'Sales')], [m('[Measures].[Quantity]', 'Quantity')]] })).toBe(false);
  });
});
