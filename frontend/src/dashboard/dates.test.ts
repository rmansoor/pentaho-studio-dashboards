/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardWidget } from '@studio/common/lib/types';
import { OPEN_DATE, dateValue, levelUnit, normalizeRange, rangeProblem, numberValue, olapDateFilter, paramTypeFor, periodsBetween, rangeFilter, relativeRange, relativeValue, resolveValues } from './dates';
import { olapFiltersFor, reportFiltersFor, valueText } from './params';

// Monday 30 Nov 2026, midday
const NOW = new Date(2026, 10, 30, 12);

describe('relative periods', () => {
  it('covers whole periods up to today, or the ones before the current period', () => {
    expect(relativeRange({ count: 3, unit: 'month', includeCurrent: true }, NOW)).toEqual({ from: '2026-09-01', to: '2026-11-30' });
    expect(relativeRange({ count: 3, unit: 'month', includeCurrent: false }, NOW)).toEqual({ from: '2026-08-01', to: '2026-10-31' });
    expect(relativeRange({ count: 1, unit: 'quarter', includeCurrent: true }, NOW)).toEqual({ from: '2026-10-01', to: '2026-12-31' });
    expect(relativeRange({ count: 1, unit: 'year', includeCurrent: false }, NOW)).toEqual({ from: '2025-01-01', to: '2025-12-31' });
    // weeks start on Monday: 30 Nov 2026 is one, so this week runs to 6 Dec
    expect(relativeRange({ count: 2, unit: 'week', includeCurrent: true }, NOW)).toEqual({ from: '2026-11-23', to: '2026-12-06' });
    expect(relativeRange({ count: 7, unit: 'day', includeCurrent: true }, NOW)).toEqual({ from: '2026-11-24', to: '2026-11-30' });
  });

  it('labels and round-trips through the parameter value', () => {
    const v = relativeValue(3, 'month', true);
    expect(v).toEqual({ u: 'rel:3:month:1', c: 'Last 3 months' });
    expect(relativeValue(1, 'year', false).c).toBe('Previous 1 year');
    expect(resolveValues([v], NOW)).toEqual({ kind: 'dates', from: '2026-09-01', to: '2026-11-30', relative: { count: 3, unit: 'month', includeCurrent: true } });
  });
});

describe('resolveValues and rangeFilter', () => {
  it('leaves ordinary members alone', () => {
    expect(resolveValues([{ u: '[Markets].[EMEA]', c: 'EMEA' }])).toBeNull();
    expect(resolveValues([])).toBeNull();
  });

  it('turns dates and numbers into BETWEEN, EQUAL or one-sided filters, in order', () => {
    expect(rangeFilter(resolveValues([dateValue('2026-03-31'), dateValue('2026-01-01')])!)).toEqual({ op: 'BETWEEN', values: ['2026-01-01', '2026-03-31'] });
    expect(rangeFilter(resolveValues([dateValue('2026-05-05')])!)).toEqual({ op: 'EQUAL', values: ['2026-05-05'] });
    expect(rangeFilter(resolveValues([numberValue(500), numberValue(20)])!)).toEqual({ op: 'BETWEEN', values: ['20', '500'] });
    expect(rangeFilter({ kind: 'numbers', from: 10, to: null })).toEqual({ op: 'GTE', values: ['10'] });
    expect(rangeFilter({ kind: 'dates', from: null, to: '2026-01-01' })).toEqual({ op: 'LTE', values: ['2026-01-01'] });
  });
});

describe('time levels', () => {
  it('reads the period of a level from its date format, ignoring quoted text', () => {
    expect(levelUnit("[yyyy].['QTR'q].[MMM]")).toBe('month');
    expect(levelUnit("[yyyy].['QTR'q]")).toBe('quarter');
    expect(levelUnit('[yyyy]')).toBe('year');
    expect(levelUnit('[yyyy].[MM].[dd]')).toBe('day');
    expect(levelUnit("['Date']")).toBeNull();
  });

  it('counts whole periods between two dates', () => {
    expect(periodsBetween('2026-01-15', '2026-03-02', 'month')).toBe(3);
    expect(periodsBetween('2025-11-01', '2026-02-01', 'quarter')).toBe(2);
    expect(periodsBetween('2024-06-01', '2026-01-01', 'year')).toBe(3);
    expect(periodsBetween('2026-11-24', '2026-11-30', 'day')).toBe(7);
  });

  it('lists the members of every period in the range, so periods past the data are skipped rather than fatal', () => {
    const t = { level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Time › Months' };
    expect(olapDateFilter(t, 'period', [dateValue('2004-11-10'), dateValue('2005-01-20')], "[yyyy].['QTR'q].[MMM]")).toEqual({
      id: 'p-period', kind: 'members', mode: 'include', level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Time › Months',
      members: [
        { u: '[Time].[2004].[QTR4].[Nov]', c: '[2004].[QTR4].[Nov]' },
        { u: '[Time].[2004].[QTR4].[Dec]', c: '[2004].[QTR4].[Dec]' },
        { u: '[Time].[2005].[QTR1].[Jan]', c: '[2005].[QTR1].[Jan]' },
      ],
    });
    const years = olapDateFilter({ ...t, level: '[Time].[Years]' }, 'period', [relativeValue(3, 'year', false)], '[yyyy]', NOW);
    expect(years?.kind === 'members' && years.members.map((m) => m.u)).toEqual(['[Time].[2023]', '[Time].[2024]', '[Time].[2025]']);
    expect(olapDateFilter(t, 'period', [dateValue('2004-01-10')], undefined)).toBeNull();
    expect(olapDateFilter(t, 'period', [numberValue(4)], '[yyyy]')).toBeNull();
  });

  it('falls back to an anchored run for very long ranges', () => {
    const t = { level: '[Time].[Days]', hierarchy: '[Time]', caption: 'Days' };
    expect(olapDateFilter(t, 'p', [dateValue('2000-01-01'), dateValue('2004-12-31')], '[yyyy].[MM].[dd]')).toMatchObject({ kind: 'relativeDate', count: 1827, asOf: '2004-12-31' });
  });
});

describe('widget filters from date and number parameters', () => {
  const w: DashboardWidget = {
    id: 'w', type: 'report', title: 'w', showTitle: true,
    bindings: [
      { parameter: 'when', target: { kind: 'metaColumn', column: 'ORDERDATE', category: 'o', caption: 'Order date', dataType: 'DATE' } },
      { parameter: 'qty', target: { kind: 'metaColumn', column: 'QTY', category: 'o', caption: 'Quantity', dataType: 'NUMERIC' } },
      { parameter: 'line', target: { kind: 'metaColumn', column: 'LINE', category: 'o', caption: 'Line', dataType: 'STRING' } },
      { parameter: 'when', target: { kind: 'olapLevel', level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years' } },
      { parameter: 'qty', target: { kind: 'olapLevel', level: '[Product].[Line]', hierarchy: '[Product]', caption: 'Line' } },
    ],
  };
  const params = { when: [dateValue('2004-01-01'), dateValue('2004-12-31')], qty: [numberValue(10), numberValue(40)], line: [{ u: 'Ships', c: 'Ships' }] };

  it('report columns get range filters; member lists stay IN', () => {
    expect(reportFiltersFor(w, params).map((f) => [f.column, f.op, f.values])).toEqual([
      ['ORDERDATE', 'BETWEEN', ['2004-01-01', '2004-12-31']],
      ['QTY', 'BETWEEN', ['10', '40']],
      ['LINE', 'IN', ['Ships']],
    ]);
  });

  it('time levels get a relative-date filter; numbers never become member filters', () => {
    const f = olapFiltersFor(w, params, (l) => (l === '[Time].[Years]' ? { dateFormat: '[yyyy]' } : {}));
    expect(f).toHaveLength(1);
    expect(f[0]).toMatchObject({ kind: 'members', level: '[Time].[Years]', members: [{ u: '[Time].[2004]', c: '[2004]' }] });
  });

  it('shows ranges as from – to in chips and text', () => {
    expect(valueText(params.when)).toBe(`${params.when[0].c} – ${params.when[1].c}`);
    expect(valueText([relativeValue(3, 'month', true)])).toBe('Last 3 months');
    expect(valueText(params.line)).toBe('Ships');
  });

  it('maps controls to parameter types', () => {
    expect(['date', 'dateRange', 'relative', 'number', 'dropdown', 'text'].map((c) => paramTypeFor(c as never))).toEqual(['date', 'dateRange', 'dateRange', 'number', 'members', 'text']);
  });
});

describe('review fixes', () => {
  it('treats a half-filled date range as open-ended, not one day', () => {
    expect(rangeFilter(resolveValues([dateValue('2004-03-01'), OPEN_DATE])!)).toEqual({ op: 'GTE', values: ['2004-03-01'] });
    expect(rangeFilter(resolveValues([OPEN_DATE, dateValue('2004-03-31')])!)).toEqual({ op: 'LTE', values: ['2004-03-31'] });
    expect(valueText([dateValue('2004-03-01'), OPEN_DATE])).toBe(`from ${dateValue('2004-03-01').c}`);
    expect(valueText([OPEN_DATE, dateValue('2004-03-31')])).toBe(`until ${dateValue('2004-03-31').c}`);
  });

  it('runs an open-ended range on a time level to today', () => {
    const t = { level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years' };
    const f = olapDateFilter(t, 'p', [dateValue('2024-06-01'), OPEN_DATE], '[yyyy]', NOW);
    expect(f?.kind === 'members' && f.members.map((m) => m.u)).toEqual(['[Time].[2024]', '[Time].[2025]', '[Time].[2026]']);
  });

  it('makes number-range settings safe and says what is wrong', () => {
    expect(normalizeRange({ min: 50, max: 10, step: 0 })).toEqual({ min: 10, max: 50, step: 1 });
    expect(normalizeRange({ min: 5, max: 5 })).toEqual({ min: 5, max: 6, step: 1 });
    expect(normalizeRange(undefined)).toEqual({ min: 0, max: 100, step: 1 });
    expect(rangeProblem({ min: 50, max: 10 })).toMatch(/below the highest/);
    expect(rangeProblem({ min: 0, max: 10, step: 0 })).toMatch(/above zero/);
    expect(rangeProblem({ max: 10 })).toMatch(/both/);
    expect(rangeProblem({ min: 0, max: 10, step: 2 })).toBeNull();
  });
});
