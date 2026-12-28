/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { MAX_SELECTED, memberPeriod, selectionValue, toggleValue } from './select';
import { dateValue, numberValue } from './dates';

const QTR = "[yyyy].['QTR'q]";
const MONTH = "[yyyy].['QTR'q].[MMM]";
const q = (y: number, n: number) => ({ u: `[Time].[${y}].[QTR${n}]`, c: `QTR${n}`, l: '[Time].[Quarters]', h: '[Time]' });
const formats: Record<string, string> = { '[Time].[Quarters]': QTR, '[Time].[Months]': MONTH, '[Time].[Years]': '[yyyy]' };
const fmtOf = (l: string) => formats[l];

describe('memberPeriod', () => {
  it('reads the dates a time member covers from its level format', () => {
    expect(memberPeriod(q(2004, 2), QTR)).toEqual({ from: '2004-04-01', to: '2004-06-30' });
    expect(memberPeriod({ u: '[Time].[2004]', h: '[Time]' }, '[yyyy]')).toEqual({ from: '2004-01-01', to: '2004-12-31' });
    expect(memberPeriod({ u: '[Time].[2005].[QTR1].[Feb]', h: '[Time]' }, MONTH)).toEqual({ from: '2005-02-01', to: '2005-02-28' });
  });

  it('gives null for names that do not follow the format', () => {
    expect(memberPeriod({ u: '[Time].[All Years]', h: '[Time]' }, '[yyyy]')).toBeNull();
    expect(memberPeriod({ u: '[Markets].[EMEA]', h: '[Time]' }, '[yyyy]')).toBeNull();
    expect(memberPeriod(q(2004, 2), "[yyyy].['QTR'q].[ww]")).toBeNull();
  });
});

describe('selectionValue', () => {
  it('turns a brushed run of quarters into a date range (2004 Q2–Q4)', () => {
    expect(selectionValue([q(2004, 2), q(2004, 3), q(2004, 4)], fmtOf)).toEqual([dateValue('2004-04-01'), dateValue('2004-12-31')]);
    // order of the points doesn't matter, and a run may cross a year
    expect(selectionValue([q(2005, 1), q(2004, 4)], fmtOf)).toEqual([dateValue('2004-10-01'), dateValue('2005-03-31')]);
  });

  it('keeps separate periods, other levels and non-time members as members', () => {
    const gap = selectionValue([q(2004, 1), q(2004, 3)], fmtOf);
    expect(gap!.map((v) => v.u)).toEqual(['[Time].[2004].[QTR1]', '[Time].[2004].[QTR3]']);
    const lines = [
      { u: '[Product].[Classic Cars]', c: 'Classic Cars', l: '[Product].[Line]', h: '[Product]', key: 'Classic Cars' },
      { u: '[Product].[Planes]', c: 'Planes', l: '[Product].[Line]', h: '[Product]' },
    ];
    expect(selectionValue(lines, fmtOf)).toEqual([{ u: '[Product].[Classic Cars]', c: 'Classic Cars', key: 'Classic Cars' }, { u: '[Product].[Planes]', c: 'Planes' }]);
  });

  it('clears the filter when nothing is selected', () => {
    expect(selectionValue([], fmtOf)).toEqual([]);
  });
});

describe('toggleValue', () => {
  const a = { u: '[Product].[Planes]', c: 'Planes' };
  const b = { u: '[Product].[Ships]', c: 'Ships' };
  it('adds a shift-clicked member, and takes it out when clicked again', () => {
    expect(toggleValue([a], b)).toEqual([a, b]);
    expect(toggleValue([a, b], a)).toEqual([b]);
    expect(toggleValue([], a)).toEqual([a]);
  });
  it('replaces a range or a number, which a member cannot be added to', () => {
    expect(toggleValue([dateValue('2004-04-01'), dateValue('2004-12-31')], a)).toEqual([a]);
    expect(toggleValue([numberValue(3)], a)).toEqual([a]);
  });
});

describe('selection size', () => {
  const many = (n: number) => Array.from({ length: n }, (_, i) => ({ u: `[Customers].[C${i}]`, c: `C${i}`, l: '[Customers].[Customer]', h: '[Customers]' }));
  it('refuses a brush over more than MAX_SELECTED members, but not a run of periods', () => {
    expect(selectionValue(many(MAX_SELECTED), () => undefined)).toHaveLength(MAX_SELECTED);
    expect(selectionValue(many(MAX_SELECTED + 1), () => undefined)).toBeNull();
    const months = Array.from({ length: 240 }, (_, i) => {
      const y = 2000 + Math.floor(i / 12);
      const mon = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'][i % 12];
      return { u: `[Time].[${y}].[QTR${Math.floor((i % 12) / 3) + 1}].[${mon}]`, c: mon, l: '[Time].[Months]', h: '[Time]' };
    });
    expect(selectionValue(months, () => "[yyyy].['QTR'q].[MMM]")).toHaveLength(2);
  });
  it('stops adding shift-clicked members at MAX_SELECTED', () => {
    const full = many(MAX_SELECTED).map((m) => ({ u: m.u, c: m.c }));
    expect(toggleValue(full, { u: '[Customers].[New]', c: 'New' })).toBe(full);
    expect(toggleValue(full, full[0])).toHaveLength(MAX_SELECTED - 1);
  });
});
