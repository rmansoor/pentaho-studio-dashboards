/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { AnalysisSpec, CubeMeta, DashboardWidget, OlapFilter, ParamValue, ReportSpec } from '@studio/common/lib/types';
import { dateValue, relativeValue } from './dates';
import { anchorOf, canWindow, compareWindow, dateColumnOf, periodWindow, presetOf, resolvedParams, shiftDate, timeLevelOf, timeWindows, toDateValue, windowMeasures, windowText, withTimeBinding } from './time';

const asOf = anchorOf({ asOf: '2005-05-31' });

describe('period windows', () => {
  it('counts "to date" and "last N" periods back from the anchor', () => {
    expect(periodWindow([toDateValue('quarter')], asOf)).toEqual({ from: '2005-04-01', to: '2005-05-31' });
    expect(periodWindow([toDateValue('year')], asOf)).toEqual({ from: '2005-01-01', to: '2005-05-31' });
    expect(periodWindow([toDateValue('month')], asOf)).toEqual({ from: '2005-05-01', to: '2005-05-31' });
    expect(periodWindow([relativeValue(7, 'day', true)], asOf)).toEqual({ from: '2005-05-25', to: '2005-05-31' });
    expect(periodWindow([relativeValue(30, 'day', true)], asOf)).toEqual({ from: '2005-05-02', to: '2005-05-31' });
  });

  it('takes a custom range as written, in either order', () => {
    expect(periodWindow([dateValue('2004-03-01'), dateValue('2004-01-15')], asOf)).toEqual({ from: '2004-01-15', to: '2004-03-01' });
    expect(periodWindow([{ u: '[Time].[2004]', c: '2004' }], asOf)).toBeNull();
  });

  it('anchors on today without an as-of date', () => {
    expect(anchorOf(undefined, new Date(2026, 11, 3, 9))).toEqual(new Date(2026, 11, 3, 12));
  });
});

describe('comparison windows', () => {
  const qtd = [toDateValue('quarter')];
  const win = { from: '2005-04-01', to: '2005-05-31' };
  it('compares with the same days a year earlier', () => {
    expect(compareWindow(qtd, win, 'yearAgo')).toEqual({ from: '2004-04-01', to: '2004-05-31' });
  });
  it('compares "to date" with the previous unit to the same day, clamped to its month', () => {
    expect(compareWindow(qtd, win, 'previous')).toEqual({ from: '2005-01-01', to: '2005-02-28' });
    expect(compareWindow([toDateValue('year')], { from: '2005-01-01', to: '2005-05-31' }, 'previous')).toEqual({ from: '2004-01-01', to: '2004-05-31' });
  });
  it('compares "last N" with the N before, and a custom range with as many days just before', () => {
    expect(compareWindow([relativeValue(7, 'day', true)], { from: '2005-05-25', to: '2005-05-31' }, 'previous')).toEqual({ from: '2005-05-18', to: '2005-05-24' });
    expect(compareWindow([dateValue('2004-03-01'), dateValue('2004-03-10')], { from: '2004-03-01', to: '2004-03-10' }, 'previous')).toEqual({ from: '2004-02-20', to: '2004-02-29' });
  });
  it('clamps month ends and leap days', () => {
    expect(shiftDate(new Date(2005, 4, 31, 12), 'quarter', -1)).toEqual(new Date(2005, 1, 28, 12));
    expect(shiftDate(new Date(2004, 1, 29, 12), 'year', -1)).toEqual(new Date(2003, 1, 28, 12));
  });
});

describe('timeWindows and resolvedParams', () => {
  const time = { parameter: 'period', compare: 'yearAgo' as const, asOf: '2005-05-31' };
  it('uses quarter to date when nothing is chosen, and resolves the parameter for widgets', () => {
    const w = timeWindows(time, [])!;
    expect(w.current).toEqual({ from: '2005-04-01', to: '2005-05-31' });
    expect(w.compare).toEqual({ from: '2004-04-01', to: '2004-05-31' });
    const p = resolvedParams<Record<string, ParamValue[]>>({ period: [], other: [{ u: 'x', c: 'x' }] }, time, w.compare);
    expect(p.period.map((v) => v.u)).toEqual(['d:2004-04-01', 'd:2004-05-31']);
    expect(p.other).toEqual([{ u: 'x', c: 'x' }]);
    expect(timeWindows(undefined, [])).toBeNull();
  });
  it('knows presets and custom ranges', () => {
    expect(presetOf([toDateValue('year')])).toBe('ytd');
    expect(presetOf([relativeValue(30, 'day', true)])).toBe('30d');
    expect(presetOf([dateValue('2004-01-01'), dateValue('2004-02-01')])).toBe('custom');
    expect(presetOf([])).toBeNull();
  });
  it('reads a window as short text', () => {
    expect(windowText({ from: '2005-04-01', to: '2005-05-31' })).toMatch(/Apr.*1.*–.*May.*31.*2005/);
    expect(windowText({ from: '2004-12-01', to: '2005-01-31' })).toMatch(/2004.*–.*2005/);
  });
});

describe('time-aware widgets', () => {
  const lvl = (u: string, caption: string, dateFormat?: string) => ({ uniqueName: u, caption, depth: 1, dateFormat });
  const meta = {
    dimensions: [
      { hierarchies: [{ uniqueName: '[Time]', caption: 'Time', levels: [lvl('[Time].[Years]', 'Years', '[yyyy]'), lvl('[Time].[Quarters]', 'Quarters', "[yyyy].['QTR'q]"), lvl('[Time].[Months]', 'Months', "[yyyy].['QTR'q].[MMM]")] }] },
      { hierarchies: [{ uniqueName: '[Markets]', caption: 'Markets', levels: [lvl('[Markets].[Territory]', 'Territory')] }] },
      { hierarchies: [{ uniqueName: '[Fiscal]', caption: 'Fiscal', levels: [lvl('[Fiscal].[Years]', 'Years', '[yyyy]'), lvl('[Fiscal].[Weeks]', 'Weeks', "[yyyy].['W'ww]")] }] },
    ],
  } as unknown as CubeMeta;
  it('binds cube widgets to the finest dated level, preferring a hierarchy they show, never weeks', () => {
    expect(timeLevelOf(meta)).toEqual({ kind: 'olapLevel', level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Time › Months' });
    expect(timeLevelOf(meta, ['[Markets]'])?.level).toBe('[Time].[Months]');
    expect(timeLevelOf(meta, ['[Fiscal]'])?.level).toBe('[Fiscal].[Years]');
    expect(timeLevelOf({ dimensions: [] } as unknown as CubeMeta)).toBeNull();
  });
  it('limits measures to the window when the widget shows its time hierarchy', () => {
    const spec = {
      rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]' }],
      columns: [{ level: '[Time].[Years]', hierarchy: '[Time]' }],
      measures: [{ id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }, { id: 'm2', kind: 'calc', expression: '1', caption: 'One' }],
    } as unknown as AnalysisSpec;
    const f = { id: 'p-period', kind: 'members', mode: 'include', level: '[Time].[Months]', hierarchy: '[Time]', caption: 'M', members: [{ u: '[Time].[2005].[QTR2].[Apr]', c: 'Apr' }, { u: '[Time].[2005].[QTR2].[May]', c: 'May' }] } as OlapFilter;
    const w = windowMeasures(spec, f);
    expect(w.measures[0]).toMatchObject({ kind: 'calc', caption: 'Sales', expression: 'Aggregate(Intersect(Descendants([Time].CurrentMember, [Time].[Months]), {[Time].[2005].[QTR2].[Apr], [Time].[2005].[QTR2].[May]}), [Measures].[Sales])' });
    expect(w.measures[1]).toBe(spec.measures[1]);
    // not shown on an axis, or no member list: the slicer does the job
    expect(windowMeasures({ ...spec, columns: [] }, f)).toEqual({ ...spec, columns: [] });
    expect(windowMeasures(spec, undefined)).toBe(spec);
  });
  it('leaves measures that do not roll up (distinct counts, averages) with whole-period values, and says so', () => {
    const spec = {
      rows: [], columns: [{ level: '[Time].[Years]', hierarchy: '[Time]' }],
      measures: [{ id: 'a', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }, { id: 'b', kind: 'base', base: '[Measures].[Customers]', caption: 'Customers' }],
    } as unknown as AnalysisSpec;
    const meta = { measures: [{ uniqueName: '[Measures].[Sales]', aggregator: 'SUM' }, { uniqueName: '[Measures].[Customers]', aggregator: 'DST' }] } as unknown as CubeMeta;
    const f = { id: 'p', kind: 'members', mode: 'include', level: '[Time].[Months]', hierarchy: '[Time]', caption: 'M', members: [{ u: '[Time].[2005].[QTR2].[Apr]', c: 'Apr' }] } as OlapFilter;
    const w = windowMeasures(spec, f, canWindow(meta));
    expect(w.measures[0].kind).toBe('calc');
    expect(w.measures[1]).toMatchObject({ kind: 'base', caption: 'Customers (whole periods)' });
    expect(canWindow(undefined)('[Measures].[X]')).toBe(true);
  });
  it('never writes a malformed member, level or hierarchy name into the query', () => {
    const spec = { rows: [], columns: [{ level: '[Time].[Years]', hierarchy: '[Time]' }], measures: [{ id: 'a', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }] } as unknown as AnalysisSpec;
    const bad = (u: string) => ({ id: 'p', kind: 'members', mode: 'include', level: '[Time].[Months]', hierarchy: '[Time]', caption: 'M', members: [{ u, c: 'x' }] }) as OlapFilter;
    expect(windowMeasures(spec, bad('[Time].[2005]}) ON 0 FROM [X] --'))).toBe(spec);
    expect(windowMeasures(spec, bad('[Product].[Planes]'))).toBe(spec);
    expect(windowMeasures(spec, { ...bad('[Time].[2005]'), level: '[Time].[Months]; DROP' } as OlapFilter)).toBe(spec);
  });
  it('binds reports to their first date column', () => {
    const r = { groups: [], columns: [{ column: 'N', dataType: 'NUMERIC' }, { column: 'D', category: 'c', caption: 'Order date', dataType: 'DATE' }] } as unknown as ReportSpec;
    expect(dateColumnOf(r)).toEqual({ kind: 'metaColumn', column: 'D', category: 'c', caption: 'Order date', dataType: 'DATE' });
    expect(dateColumnOf({ groups: [], columns: [] } as unknown as ReportSpec)).toBeNull();
  });
  it('adds the period binding unless the widget already listens to the period', () => {
    const time = { parameter: 'period' };
    const target = timeLevelOf(meta);
    const w = { id: 'w', bindings: [{ parameter: 'territory', target: { kind: 'olapLevel', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'T' } }] } as unknown as DashboardWidget;
    expect(withTimeBinding(w, time, target).bindings?.map((b) => b.parameter)).toEqual(['territory', 'period']);
    const own = withTimeBinding(w, time, target);
    expect(withTimeBinding(own, time, timeLevelOf(meta, ['[Fiscal]']))).toBe(own);
    expect(withTimeBinding(w, undefined, target)).toBe(w);
    expect(withTimeBinding(w, time, null)).toBe(w);
  });
});
