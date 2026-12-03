import { describe, expect, it } from 'vitest';
import type { DashboardSpec, DashboardWidget, WidgetBinding } from '@studio/common/lib/types';
import { sameValue } from './cascade';
import { dateValue } from './dates';
import { bindingWarnings, clickValue, keyMemberName, keyOf, memberValue, olapFiltersFor, reportFiltersFor } from './params';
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
