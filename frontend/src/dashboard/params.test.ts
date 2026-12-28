/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec, DashboardWidget, WidgetBinding } from '@studio/common/lib/types';
import { sameValue } from './cascade';
import { dateValue } from './dates';
import { bindingWarnings, boundParams, clickValue, dateBoundLevels, ensureParam, initialParams, interpolate, keyMemberName, keyOf, memberValue, olapFiltersFor, reportFiltersFor, setParamType, valueText } from './params';
import { readUrlParams, writeUrlParams } from './urlState';

const YEARS = { kind: 'olapLevel' as const, level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Time › Years' };
const MONTHS = { kind: 'olapLevel' as const, level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Time › Months' };
const CUSTOMER = { kind: 'olapLevel' as const, level: '[Customers].[Customer]', hierarchy: '[Customers]', caption: 'Customers › Customer' };
const YEAR_ID = { kind: 'metaColumn' as const, column: 'BC_ORDERS_YEAR_ID', category: 'c', caption: 'Orders › Year', dataType: 'NUMERIC' };
const CUSTNO = { kind: 'metaColumn' as const, column: 'BC_CUSTOMER_CUSTOMERNUMBER', category: 'c', caption: 'Customer › Number', dataType: 'NUMERIC' };
const CUSTNAME = { kind: 'metaColumn' as const, column: 'BC_CUSTOMER_CUSTOMERNAME', category: 'c', caption: 'Customer › Name', dataType: 'STRING' };

const widget = (...bindings: WidgetBinding[]): DashboardWidget => ({ id: 'w', type: 'analysis', title: 'W', showTitle: true, bindings });

describe('clickValue (what a report cell publishes)', () => {
  it('publishes a number as its value, captioned as the cell shows it', () => {
    expect(clickValue({ dataType: 'NUMERIC', format: { category: 'number', decimals: 0 } }, 2004)).toEqual({ u: 'n:2004', c: '2,004' });
    expect(clickValue({ dataType: 'NUMERIC' }, 12.5)?.u).toBe('n:12.5');
  });

  it('publishes a date as its day, whatever time the server sent', () => {
    const v = clickValue({ dataType: 'DATE' }, '2004-01-09T00:00:00');
    expect(v?.u).toBe('d:2004-01-09');
  });

  it('publishes text as itself, and nothing for an empty cell', () => {
    expect(clickValue({ dataType: 'STRING' }, 'Euro+ Shopping Channel')).toEqual({ u: 'Euro+ Shopping Channel', c: 'Euro+ Shopping Channel' });
    expect(clickValue({ dataType: 'STRING' }, null)).toBeNull();
    expect(clickValue({ dataType: 'STRING' }, '')).toBeNull();
  });
});

describe('member keys', () => {
  it('a clicked member carries its key when the server sends one', () => {
    expect(memberValue({ u: '[Time].[2004]', c: '2004', key: '2004' })).toEqual({ u: '[Time].[2004]', c: '2004', key: '2004' });
    expect(memberValue({ u: '[Time].[2004]', c: '2004' })).toEqual({ u: '[Time].[2004]', c: '2004' });
  });

  it('builds and reads key-form member names, escaping brackets', () => {
    expect(keyMemberName('[Time].[Years]', '2004')).toBe('[Time].[Years].&[2004]');
    expect(keyMemberName('[Product].[Line]', 'A]B')).toBe('[Product].[Line].&[A]]B]');
    expect(keyOf('[Product].[Line].&[A]]B]')).toBe('A]B');
    expect(keyOf('[Time].[2004]')).toBeNull();
  });
});

describe('olapFiltersFor (report values reaching a cube level)', () => {
  it('a clicked number filters by its plain digits, not the report’s "2,004"', () => {
    const [f] = olapFiltersFor(widget({ parameter: 'y', target: YEARS }), { y: [{ u: 'n:2004', c: '2,004' }] });
    expect(f).toMatchObject({ kind: 'captions', level: '[Time].[Years]', captions: ['2004'] });
  });

  it('or as the member key when the binding matches by key', () => {
    const [f] = olapFiltersFor(widget({ parameter: 'y', target: YEARS, match: 'key' }), { y: [{ u: 'n:2004', c: '2,004' }] });
    expect(f).toMatchObject({ kind: 'members', members: [{ u: '[Time].[Years].&[2004]', c: '2004' }] });
  });

  it('a number range still picks no members', () => {
    expect(olapFiltersFor(widget({ parameter: 'y', target: YEARS }), { y: [{ u: 'n:2003', c: '' }, { u: 'n:2005', c: '' }] })).toEqual([]);
  });

  it('a clicked date filters the period it falls in on a time level', () => {
    const [f] = olapFiltersFor(widget({ parameter: 'd', target: MONTHS }), { d: [dateValue('2004-01-09')] }, () => ({ dateFormat: "[yyyy].['QTR'q].[MMM]" }));
    expect(JSON.stringify(f)).toContain('[Time].[2004].[QTR1].[Jan]');
  });

  it('report text matches by caption, or by key when asked', () => {
    expect(olapFiltersFor(widget({ parameter: 'c', target: CUSTOMER }), { c: [{ u: '141', c: '141' }] })[0]).toMatchObject({ kind: 'captions', captions: ['141'] });
    expect(olapFiltersFor(widget({ parameter: 'c', target: CUSTOMER, match: 'key' }), { c: [{ u: '141', c: '141' }] })[0])
      .toMatchObject({ kind: 'members', members: [{ u: '[Customers].[Customer].&[141]' }] });
  });

  it('another hierarchy’s member matches by its key when asked, else by caption', () => {
    const other = { u: '[Customer2].[Euro+]', c: 'Euro+ Shopping Channel', key: '141' };
    expect(olapFiltersFor(widget({ parameter: 'c', target: CUSTOMER, match: 'key' }), { c: [other] })[0])
      .toMatchObject({ kind: 'members', members: [{ u: '[Customers].[Customer].&[141]', c: 'Euro+ Shopping Channel' }] });
    expect(olapFiltersFor(widget({ parameter: 'c', target: CUSTOMER }), { c: [other] })[0]).toMatchObject({ kind: 'captions', captions: ['Euro+ Shopping Channel'] });
  });

  it('members of the bound hierarchy still match by unique name', () => {
    const v = { u: '[Time].[2004]', c: '2004', key: '2004' };
    expect(olapFiltersFor(widget({ parameter: 'y', target: YEARS, match: 'key' }), { y: [v] })[0]).toMatchObject({ kind: 'members', members: [v] });
  });
});

describe('reportFiltersFor (cube members reaching a report column)', () => {
  it('matches by caption by default', () => {
    expect(reportFiltersFor(widget({ parameter: 'c', target: CUSTNAME }), { c: [{ u: '[Customers].[X]', c: 'Euro+ Shopping Channel', key: '141' }] })[0])
      .toMatchObject({ op: 'IN', values: ['Euro+ Shopping Channel'] });
  });

  it('matches by member key when the binding says so', () => {
    expect(reportFiltersFor(widget({ parameter: 'c', target: CUSTNO, match: 'key' }), { c: [{ u: '[Customers].[X]', c: 'Euro+ Shopping Channel', key: '141' }] })[0])
      .toMatchObject({ op: 'IN', values: ['141'] });
    // a key-form name (from a shared link that lost the key) still gives the key
    expect(reportFiltersFor(widget({ parameter: 'y', target: YEAR_ID, match: 'key' }), { y: [{ u: '[Time].[Years].&[2004]', c: '2004' }] })[0])
      .toMatchObject({ values: ['2004'] });
  });

  it('falls back to captions when a member has no key', () => {
    expect(reportFiltersFor(widget({ parameter: 'c', target: CUSTNO, match: 'key' }), { c: [{ u: '[Customers].[X]', c: 'Euro+' }] })[0]).toMatchObject({ values: ['Euro+'] });
  });

  it('a clicked number from another report filters by value (EQUAL), not by its formatted text', () => {
    expect(reportFiltersFor(widget({ parameter: 'y', target: YEAR_ID }), { y: [{ u: 'n:2004', c: '2,004' }] })[0]).toMatchObject({ op: 'EQUAL', values: ['2004'] });
  });
});

describe('bindingWarnings', () => {
  const report: DashboardWidget = { id: 'r', type: 'report', title: 'Orders', showTitle: true, linkParameter: 'c' };
  const spec = (w: DashboardWidget): DashboardSpec => ({ version: 2, kind: 'dashboard', title: 'D', pages: [], widgets: [report, w], parameters: [] } as unknown as DashboardSpec);

  it('warns when a cube level gets report values without key matching', () => {
    const w = widget({ parameter: 'c', target: CUSTOMER });
    const ws = bindingWarnings(spec(w), w);
    expect(ws).toHaveLength(1);
    expect(ws[0].text).toMatch(/report values from "Orders".*by caption/);
  });

  it('is quiet when matching by key, or when the sources are the same kind', () => {
    const keyed = widget({ parameter: 'c', target: CUSTOMER, match: 'key' });
    expect(bindingWarnings(spec(keyed), keyed)).toEqual([]);
    const col = { ...widget({ parameter: 'c', target: CUSTNAME }), type: 'report' as const };
    expect(bindingWarnings(spec(col), col)).toEqual([]);
  });
});

describe('typed values and keys elsewhere', () => {
  it('two clicked numbers are the same value when their values are equal, however they were formatted', () => {
    expect(sameValue({ u: 'n:2004', c: '2,004' }, { u: 'n:2004', c: '2004' })).toBe(true);
    expect(sameValue({ u: 'n:2004', c: 'x' }, { u: 'n:2005', c: 'x' })).toBe(false);
  });

  it('a shared link keeps a member’s key, and still reads links without one', () => {
    const hash = writeUrlParams('', { c: [{ u: '[Customers].[Euro+]', c: 'Euro+ Shopping Channel', key: '141' }] }, { c: [] });
    expect(readUrlParams(hash, ['c'])).toEqual({ c: [{ u: '[Customers].[Euro+]', c: 'Euro+ Shopping Channel', key: '141' }] });
    expect(readUrlParams('#f.c=' + encodeURIComponent('[Customers].[Euro+]||Euro+ Shopping Channel'), ['c'])).toEqual({ c: [{ u: '[Customers].[Euro+]', c: 'Euro+ Shopping Channel' }] });
  });
});

describe('parameter helpers', () => {
  const spec = (parameters: DashboardSpec['parameters']) => ({ version: 2, kind: 'dashboard', title: 'D', pages: [], widgets: [], parameters } as unknown as DashboardSpec);
  const territory = { name: 'territory', label: 'Territory', type: 'members' as const, defaults: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] };

  it('starts each parameter at its defaults (or nothing)', () => {
    expect(initialParams(spec([territory, { name: 'line', label: 'Line', type: 'members', defaults: undefined as never }]))).toEqual({ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], line: [] });
  });

  it('adds a parameter once, and never a nameless one', () => {
    const s = spec([territory]);
    expect(ensureParam(s, 'territory')).toBe(s);
    expect(ensureParam(s, '')).toBe(s);
    expect(ensureParam(s, 'line').parameters[1]).toEqual({ name: 'line', label: 'line', type: 'members', defaults: [] });
  });

  it('changes a parameter’s type and drops defaults that no longer fit; leaves the rest alone', () => {
    const s = spec([territory]);
    expect(setParamType(s, 'territory', 'members')).toBe(s);
    expect(setParamType(s, 'nope', 'date')).toBe(s);
    expect(setParamType(s, 'territory', 'dateRange').parameters[0]).toMatchObject({ type: 'dateRange', defaults: [] });
  });

  it('fills {name} in text with the values, "All" when nothing is chosen', () => {
    expect(interpolate('Sales in {territory} for {line}', { territory: [{ u: 'a', c: 'EMEA' }, { u: 'b', c: 'NA' }], line: [] })).toBe('Sales in EMEA, NA for All');
  });

  it('reads ranges as text: both ends, open ends, and a relative period by its name', () => {
    const d = (iso: string) => dateValue(iso);
    expect(valueText([d('2004-01-01'), d('2004-12-31')])).toMatch(/ – /);
    expect(valueText([{ u: 'd:', c: '' }, d('2004-12-31')])).toMatch(/^until /);
    expect(valueText([d('2004-01-01'), { u: 'd:', c: '' }])).toMatch(/^from /);
    expect(valueText([{ u: 'n:1', c: '1' }, { u: 'n:9', c: '9' }])).toBe('1 – 9');
    expect(valueText([{ u: 'rel:3:month:1', c: 'Last 3 months' }, { u: 'rel:3:month:1', c: 'x' }])).toBe('Last 3 months, x');
  });

  it('lists the parameters a widget listens to, and the time levels date values filter', () => {
    const w = widget({ parameter: 'when', target: MONTHS }, { parameter: 'y', target: YEARS }, { parameter: 'c', target: CUSTNAME });
    expect(boundParams(w)).toEqual(['when', 'y', 'c']);
    expect(dateBoundLevels(w, { when: [dateValue('2004-01-09')], y: [{ u: 'n:2004', c: '' }] })).toEqual(['[Time].[Months]']);
    expect(boundParams({ ...w, bindings: undefined })).toEqual([]);
  });

  it('skips bindings with no value, and reads the level without a time-level lookup', () => {
    const w = widget({ parameter: 'when', target: MONTHS }, { parameter: 'y', target: YEARS });
    expect(olapFiltersFor(w, { y: [] })).toEqual([]);
    expect(reportFiltersFor(widget({ parameter: 'c', target: CUSTNAME }), {})).toEqual([]);
    // a date without a date format on the level can't pick periods
    expect(olapFiltersFor(widget({ parameter: 'when', target: MONTHS }), { when: [dateValue('2004-01-09')] })).toEqual([]);
  });

  it('a date range reaching a report column becomes BETWEEN', () => {
    const DATE_COL = { kind: 'metaColumn' as const, column: 'BC_ORDERS_ORDERDATE', category: 'c', caption: 'Order date', dataType: 'DATE' };
    expect(reportFiltersFor(widget({ parameter: 'when', target: DATE_COL }), { when: [dateValue('2004-01-01'), dateValue('2004-03-31')] })[0])
      .toMatchObject({ column: 'BC_ORDERS_ORDERDATE', op: 'BETWEEN', values: ['2004-01-01', '2004-03-31'] });
  });
});

describe('edge cases', () => {
  it('a report value falls back to its raw text when the formatter gives nothing, and a date column with odd text stays text', () => {
    expect(clickValue({ dataType: 'BOOLEAN' }, true)?.u).toBe('true');
    expect(clickValue({ dataType: 'DATE' }, 'soon')).toMatchObject({ u: 'soon' });
  });

  it('by key, a member without a key (from another hierarchy) sends every value back to caption matching', () => {
    const vals = [{ u: '[Customer2].[A]', c: 'A', key: '1' }, { u: '[Customer2].[B]', c: 'B' }];
    expect(olapFiltersFor(widget({ parameter: 'c', target: CUSTOMER, match: 'key' }), { c: vals })[0]).toMatchObject({ kind: 'captions', captions: ['A', 'B'] });
  });

  it('a plain report value goes to a key-matched report column as itself', () => {
    expect(reportFiltersFor(widget({ parameter: 'c', target: CUSTNO, match: 'key' }), { c: [{ u: '141', c: '141' }] })[0]).toMatchObject({ values: ['141'] });
  });

  it('an open-ended range on both sides filters nothing; a widget without bindings gets no filters', () => {
    const DATE_COL = { kind: 'metaColumn' as const, column: 'D', category: 'c', caption: 'D', dataType: 'DATE' };
    expect(reportFiltersFor(widget({ parameter: 'when', target: DATE_COL }), { when: [{ u: 'd:', c: '' }, { u: 'd:', c: '' }] })).toEqual([]);
    const bare = { ...widget(), bindings: undefined };
    expect(olapFiltersFor(bare, {})).toEqual([]);
    expect(reportFiltersFor(bare, {})).toEqual([]);
    expect(dateBoundLevels(bare, {})).toEqual([]);
    expect(dateBoundLevels(widget({ parameter: 'when', target: CUSTNAME }, { parameter: 'x', target: MONTHS }), { when: [dateValue('2004-01-09')] })).toEqual([]);
  });

  it('warns a report column bound to a parameter that cube clicks or cube filters set, naming untitled widgets by type', () => {
    const chart: DashboardWidget = { id: 'a', type: 'kpi', title: '', showTitle: true, linkParameter: 'c' };
    const cubeFilter: DashboardWidget = { id: 'f', type: 'prompt', title: 'Pick', showTitle: true, prompt: { parameter: 'd', control: 'list', multi: true, source: { type: 'olap', catalog: 'c', cube: 'c', level: 'l', hierarchy: 'h' } } } as DashboardWidget;
    const list: DashboardWidget = { id: 's', type: 'prompt', title: 'Fixed', showTitle: true, prompt: { parameter: 'e', control: 'list', multi: true, source: { type: 'static', values: ['x'] } } } as DashboardWidget;
    const modelFilter: DashboardWidget = { id: 'm', type: 'prompt', title: 'Model', showTitle: true, prompt: { parameter: 'g', control: 'list', multi: true, source: { type: 'meta', domain: 'd', model: 'm', column: 'c', category: 'c' } } } as DashboardWidget;
    const rep: DashboardWidget = { id: 'r', type: 'report', title: 'R', showTitle: true, bindings: [
      { parameter: 'c', target: CUSTNAME }, { parameter: 'd', target: CUSTNAME }, { parameter: 'e', target: CUSTNAME }, { parameter: 'g', target: CUSTNAME },
    ] };
    const spec = { version: 2, kind: 'dashboard', title: 'D', pages: [], widgets: [chart, cubeFilter, list, modelFilter, rep], parameters: [] } as unknown as DashboardSpec;
    const ws = bindingWarnings(spec, rep);
    expect(ws.map((w) => w.index)).toEqual([0, 1]);
    expect(ws[0].text).toMatch(/cube members from "kpi"/);
    expect(ws[1].text).toMatch(/cube members from "Pick"/);
    expect(bindingWarnings(spec, { ...rep, bindings: undefined })).toEqual([]);
  });

  it('changing one parameter’s type leaves the others as they are', () => {
    const s = { version: 2, kind: 'dashboard', title: 'D', pages: [], widgets: [], parameters: [
      { name: 'a', label: 'a', type: 'members', defaults: [{ u: 'x', c: 'x' }] }, { name: 'b', label: 'b', type: 'members', defaults: [{ u: 'y', c: 'y' }] },
    ] } as unknown as DashboardSpec;
    expect(setParamType(s, 'a', 'date').parameters[1]).toEqual(s.parameters[1]);
  });
});
