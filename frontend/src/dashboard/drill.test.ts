/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { PivotModel } from '@studio/common/lib/pivot';
import type { AnalysisSpec, CubeMeta, ReportSpec } from '@studio/common/lib/types';
import { applyDrill, cellDetails, detailFields, drillCrumbs, nextLevel, reportAggregates, reportDetailSpec } from './drill';
import { csvCell, csvName, toCsv } from './DetailDrawer';

const meta = {
  cube: 'SteelWheelsSales',
  dimensions: [
    { uniqueName: '[Markets]', hierarchies: [{ uniqueName: '[Markets]', levels: [
      { uniqueName: '[Markets].[(All)]', caption: '(All)', depth: 0 },
      { uniqueName: '[Markets].[Territory]', caption: 'Territory', depth: 1 },
      { uniqueName: '[Markets].[Country]', caption: 'Country', depth: 2 },
      { uniqueName: '[Markets].[City]', caption: 'City', depth: 4 },
    ] }] },
  ],
} as unknown as CubeMeta;

const territory = { level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' };
const country = { level: '[Markets].[Country]', hierarchy: '[Markets]', caption: 'Country' };
const city = { level: '[Markets].[City]', hierarchy: '[Markets]', caption: 'City' };
const spec = {
  catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ ...territory, sort: 'ASC' }], columns: [{ level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years' }],
  measures: [{ id: 'm', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }],
  filters: [{ id: 'f', kind: 'members', mode: 'include', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory', members: [{ u: '[Markets].[APAC]', c: 'APAC' }, { u: '[Markets].[EMEA]', c: 'EMEA' }] }],
} as unknown as AnalysisSpec;
const emea = { from: territory, member: { u: '[Markets].[EMEA]', c: 'EMEA' }, to: country };
const france = { from: country, member: { u: '[Markets].[EMEA].[France]', c: 'France' }, to: city };

describe('drill paths', () => {
  it('finds the next level down, skipping gaps in depth, and none at the bottom', () => {
    expect(nextLevel(meta, '[Markets].[Territory]')).toEqual(country);
    expect(nextLevel(meta, '[Markets].[Country]')).toEqual(city);
    expect(nextLevel(meta, '[Markets].[City]')).toBeNull();
    expect(nextLevel(meta, '[Product].[Line]')).toBeNull();
  });

  it('replaces the clicked level by the next one and keeps only the clicked member', () => {
    const d = applyDrill(spec, [emea, france]);
    expect(d.rows).toEqual([{ ...city, sort: 'ASC' }]);
    expect(d.columns).toEqual(spec.columns);
    expect(d.filters).toEqual([
      expect.objectContaining({ id: 'drill-0', level: '[Markets].[Territory]', members: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }),
      expect.objectContaining({ id: 'drill-1', level: '[Markets].[Country]', members: [{ u: '[Markets].[EMEA].[France]', c: 'France' }] }),
    ]);
    expect(applyDrill(spec, [])).toBe(spec);
  });

  it('drops the clicked level when the next one is already shown', () => {
    const both = { ...spec, rows: [territory, country] };
    expect(applyDrill(both, [emea]).rows).toEqual([country]);
  });

  it('reads the breadcrumb from the steps', () => {
    expect(drillCrumbs([])).toEqual([]);
    expect(drillCrumbs([emea, france])).toEqual(['All Territory', 'EMEA', 'France']);
  });
});

const m = (u: string, c: string, h: string, d: number) => ({ u, c, h, d, l: '' });
const model = {
  rows: [
    { kind: 'data', headers: [{ caption: 'EMEA', member: m('[Markets].[EMEA]', 'EMEA', '[Markets]', 1) }], values: [1] },
    { kind: 'total', headers: [], values: [1] },
  ],
  columns: [
    { key: '2004', path: [{ caption: '2004', member: m('[Time].[2004]', '2004', '[Time]', 1) }], measure: { kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' } },
    { key: 'coltotal-x', path: [], measure: { kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' } },
    { key: 'calc', path: [], measure: { kind: 'calc', caption: 'Margin' } },
  ],
} as unknown as PivotModel;

describe('detailFields', () => {
  it('asks for every level below All and every stored measure', () => {
    const m = { ...meta, measures: [{ uniqueName: '[Measures].[Sales]', calculated: false }, { uniqueName: '[Measures].[Margin]', calculated: true }] } as unknown as CubeMeta;
    expect(detailFields(m)).toEqual(['[Markets].[Territory]', '[Markets].[Country]', '[Markets].[City]', '[Measures].[Sales]']);
  });
});

describe('cellDetails', () => {
  const full = { ...meta, measures: [{ uniqueName: '[Measures].[Sales]', aggregator: 'SUM' }] } as unknown as CubeMeta;
  it('takes the number, its members and a title from the cell', () => {
    const d = cellDetails(model, 0, 0, spec, full)!;
    expect(d.title).toBe('Sales · EMEA · 2004');
    expect(d.value).toBe(1);
    expect(d.plan).toMatchObject({ cube: 'SteelWheelsSales', measure: '[Measures].[Sales]' });
    expect(d.plan.parts.map((p) => p.set)).toEqual(['{[Markets].[EMEA]}', '{[Time].[2004]}']);
  });

  it('says when the rows can’t add up to the number', () => {
    expect(cellDetails(model, 0, 0, spec, full)!.note).toBeUndefined();
    const average = { ...full, measures: [{ uniqueName: '[Measures].[Sales]', aggregator: 'AVG' }] } as unknown as CubeMeta;
    expect(cellDetails(model, 0, 0, spec, average)!.note).toContain("isn't a sum");
  });

  it('offers no details for totals or calculated measures', () => {
    expect(cellDetails(model, 1, 0, spec, full)).toBeNull();
    expect(cellDetails(model, 0, 1, spec, full)).toBeNull();
    expect(cellDetails(model, 0, 2, spec, full)).toBeNull();
    expect(cellDetails(model, null, 0, spec, full)).toBeNull();
  });
});

const report = {
  domain: 'd', model: 'm',
  groups: [{ id: 'g', column: 'TERRITORY', category: 'c', caption: 'Territory', dataType: 'STRING', sort: 'ASC', showSummary: true }],
  columns: [
    { id: 'y', column: 'ORDERDATE', category: 'c', caption: 'Order date', dataType: 'DATE', aggregation: 'NONE', summary: 'NONE' },
    { id: 's', column: 'TOTAL', category: 'c', caption: 'Sales', dataType: 'NUMERIC', aggregation: 'SUM', summary: 'SUM', sort: 'DESC' },
  ],
  filters: [{ id: 'f', column: 'STATUS', category: 'c', caption: 'Status', dataType: 'STRING', op: 'EQUAL', values: ['Shipped'] }],
  options: { distinct: true, rowLimit: 40, pageSize: 20, showGrandTotal: true },
} as unknown as ReportSpec;

describe('report details', () => {
  it('knows whether a report adds lines up', () => {
    expect(reportAggregates(report)).toBe(true);
    expect(reportAggregates({ ...report, columns: [report.columns[0]] })).toBe(false);
  });

  it('lists the rows behind a line: its group and plain values as filters, every column un-aggregated', () => {
    const d = reportDetailSpec(report, ['EMEA', '2004-04-02T00:00:00', 31304], [{ id: 'p', column: 'PRODUCTLINE', category: 'c', caption: 'Line', dataType: 'STRING', op: 'IN', values: ['Planes'] }]);
    expect(d.title).toMatch(/^EMEA · \S*2004/);
    expect(d.title).not.toContain('T00');
    expect(d.loose).toBe(0);
    expect(d.spec.groups).toEqual([]);
    expect(d.spec.columns.map((c) => [c.column, c.aggregation])).toEqual([['TERRITORY', 'NONE'], ['ORDERDATE', 'NONE'], ['TOTAL', 'NONE']]);
    expect(d.spec.filters.map((f) => [f.column, f.op, f.values])).toEqual([
      ['STATUS', 'EQUAL', ['Shipped']],
      ['PRODUCTLINE', 'IN', ['Planes']],
      ['TERRITORY', 'EQUAL', ['EMEA']],
      ['ORDERDATE', 'EQUAL', ['2004-04-02']],
    ]);
    expect(d.spec.options).toMatchObject({ distinct: false, rowLimit: 500, showGrandTotal: false });
  });

  it('leaves empty values out and says so', () => {
    const d = reportDetailSpec(report, [null, '2004-04-02', 1]);
    expect(d.loose).toBe(1);
    expect(d.spec.filters.map((f) => f.column)).toEqual(['STATUS', 'ORDERDATE']);
  });
});

describe('CSV', () => {
  it('quotes cells holding commas, quotes or line breaks', () => {
    expect(csvCell('a,b')).toBe('"a,b"');
    expect(csvCell('say "hi"')).toBe('"say ""hi"""');
    expect(csvCell(null)).toBe('');
    expect(toCsv(['A', 'B'], [[1, 'x\ny']])).toBe('A,B\r\n1,"x\ny"');
    // CWBA-1463: a German viewer's spreadsheet style
    expect(toCsv(['A', 'B'], [[1234.5, 'x;y']], { delimiter: ';', decimal: ',' })).toBe('A;B\r\n1234,5;"x;y"');
  });

  it('keeps text from running as a formula in Excel or Sheets, but writes numbers as they are', () => {
    expect(csvCell('=HYPERLINK("http://x","y")')).toBe('"\'=HYPERLINK(""http://x"",""y"")"');
    expect(csvCell('+1 555')).toBe("'+1 555");
    expect(csvCell('-cmd')).toBe("'-cmd");
    expect(csvCell('@SUM(A1)')).toBe("'@SUM(A1)");
    expect(csvCell('\tx')).toBe("'\tx");
    expect(csvCell(-42.5)).toBe('-42.5');
    expect(csvCell('Paris')).toBe('Paris');
  });

  it('names the file after what was clicked', () => {
    expect(csvName('Sales · EMEA · 2004')).toBe('details-sales-emea-2004.csv');
    expect(csvName('Café Société')).toBe('details-cafe-societe.csv');
    expect(csvName('')).toBe('details.csv');
  });
});
