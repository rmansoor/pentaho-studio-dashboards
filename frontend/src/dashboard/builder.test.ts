/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec, MetaModel } from '@studio/common/lib/types';
import { ApiError } from '@studio/common/lib/api';
import { choiceName, hasData, inlineOk, isNoAccess, noAccessText, pickerSections, startingQuery, startingReport, widgetTypeOf, START_COLUMNS, TABLE_ROWS, type DatasetItem } from './builder';
import { migrateDashboard } from './spec';
import { META } from './testFixtures';

const ds = (id: string, extra: Partial<DatasetItem> = {}): DatasetItem => ({ id, name: id, published: { domainId: `${id}.xmi`, catalogName: id }, ...extra });
const MODELS = [
  { domain: 'sales.xmi', model: 'MODEL_1', name: 'Sales' },
  { domain: 'hr.xmi', model: 'MODEL_1', name: 'HR' },
  { domain: 'steel.xmi', model: 'BV', name: 'Steel orders' },
];
const CUBES = [{ catalog: 'sales', cube: 'sales' }, { catalog: 'SteelWheels', cube: 'SteelWheelsSales' }];
const DATASETS = [
  ds('sales', { certification: { by: 'admin', at: '2026-12-01' } }),
  ds('hr', { warning: { kind: 'REFRESH_FAILED', message: 'timeout' } }),
  ds('draft', { published: null }),
];
const base = { datasets: DATASETS, models: MODELS, cubes: CUBES, used: [], onlyCertified: false, search: '' };

describe('dashboard builder: data picker (CWBA-299)', () => {
  it('lists certified datasets first, others badged, unpublished ones apart', () => {
    const s = pickerSections(base);
    expect(s.certified.map(choiceName)).toEqual(['sales']);
    expect(s.others.map(choiceName)).toEqual(['hr']);
    expect(s.unpublished.map((d) => d.id)).toEqual(['draft']);
    // a dataset resolves to its model and cube
    const sales = s.certified[0];
    expect(sales.kind === 'dataset' && sales.model?.domain).toBe('sales.xmi');
    expect(sales.kind === 'dataset' && sales.cube?.catalog).toBe('sales');
  });

  it('keeps a dataset’s model and cube out of All data, so the same data isn’t offered twice', () => {
    const s = pickerSections(base);
    expect(s.models.map(choiceName)).toEqual(['Steel orders']);
    expect(s.cubes.map(choiceName)).toEqual(['SteelWheelsSales']);
  });

  it('hides uncertified datasets (and their data) when the administrator says so', () => {
    const s = pickerSections({ ...base, onlyCertified: true });
    expect(s.certified.map(choiceName)).toEqual(['sales']);
    expect(s.others).toEqual([]);
    expect(s.unpublished).toEqual([]);
    expect(s.models.map(choiceName)).toEqual(['Steel orders']); // HR's model stays hidden with its dataset
  });

  it('lists only what the user can read: nothing appears that the lists didn’t return', () => {
    const s = pickerSections({ ...base, datasets: [], models: [], cubes: [] });
    expect([...s.certified, ...s.others, ...s.models, ...s.cubes, ...s.used]).toEqual([]);
  });

  it('shows the dashboard’s own sources first, and searches names', () => {
    const s = pickerSections({ ...base, used: [{ kind: 'meta', domain: 'sales.xmi', model: 'MODEL_1' }, { kind: 'olap', catalog: 'SteelWheels', cube: 'SteelWheelsSales' }] });
    expect(s.used.map(choiceName)).toEqual(['sales', 'SteelWheelsSales']);
    expect(pickerSections({ ...base, search: 'STEEL' }).models.map(choiceName)).toEqual(['Steel orders']);
    expect(pickerSections({ ...base, search: 'steel' }).certified).toEqual([]);
  });
});

const MODEL: MetaModel = {
  domain: 'sales.xmi',
  model: 'MODEL_1',
  name: 'Sales',
  categories: [
    { id: 'c1', name: 'Orders', columns: [
      { id: 'AMOUNT', category: 'c1', name: 'Amount', dataType: 'NUMERIC', defaultAggregation: 'SUM' },
      { id: 'REGION', category: 'c1', name: 'Region', dataType: 'STRING', defaultAggregation: 'NONE' },
      { id: 'PRODUCT', category: 'c1', name: 'Product', dataType: 'STRING', defaultAggregation: 'NONE' },
      { id: 'QTY', category: 'c1', name: 'Quantity', dataType: 'NUMERIC', defaultAggregation: 'SUM' },
      { id: 'COST', category: 'c1', name: 'Cost', dataType: 'NUMERIC', defaultAggregation: 'SUM' },
    ] },
  ],
} as unknown as MetaModel;

describe('dashboard builder: the widget it starts (CWBA-299)', () => {
  it('starts a table on a model: text first, two numbers summed, the table cap asked for', () => {
    const r = startingReport(MODEL, 'Sales');
    expect(r.columns.map((c) => c.column)).toEqual(['REGION', 'PRODUCT', 'AMOUNT', 'QTY']);
    expect(r.columns.length).toBeLessThanOrEqual(START_COLUMNS);
    expect(r.columns.find((c) => c.column === 'AMOUNT')?.summary).toBe('SUM');
    expect(r.options.rowLimit).toBe(TABLE_ROWS);
    expect(r).toMatchObject({ kind: 'report', domain: 'sales.xmi', model: 'MODEL_1', title: 'Sales' });
  });

  it('starts a table for a dataset with a model, and a chart for a cube; the dataset is remembered', () => {
    const s = pickerSections(base);
    const q = startingQuery(s.certified[0], { model: MODEL });
    expect(q.kind).toBe('report');
    expect(q.dataset).toEqual({ id: 'sales', name: 'sales' });
    expect(widgetTypeOf(q)).toBe('report');
    const c = startingQuery({ kind: 'cube', cube: { catalog: META.catalog, cube: META.cube } }, { cube: META });
    expect(c.kind).toBe('analysis');
    expect(c.kind === 'analysis' && c.spec.measures.length).toBeGreaterThan(0);
    expect(widgetTypeOf(c)).toBe('analysis');
    expect(() => startingQuery(s.certified[0], {})).toThrow(/couldn’t be read/);
  });

  it('counts a widget with an inline definition as having data', () => {
    expect(hasData({})).toBe(false);
    expect(hasData({ path: '/x.xview' })).toBe(true);
    expect(hasData({ query: { kind: 'report', spec: startingReport(MODEL, 'S') } })).toBe(true);
  });

  it('reads access refusals as "no access"', () => {
    expect(isNoAccess(new Error('Request failed (403)'))).toBe(true);
    expect(isNoAccess(new Error('Not authorized to read this model'))).toBe(true);
    expect(isNoAccess(new Error('Unknown model MODEL_1'))).toBe(true); // what reporting answers suzy for a model she can't read
    expect(isNoAccess(new Error('OlapServiceImpl.ERROR_0003 - !OlapServiceImpl.ERROR_0003_INSUFFICIENT_PERMISSION!'))).toBe(true);
    expect(isNoAccess(new Error('Timeout'))).toBe(false);
  });

  it('shows the server\'s sentence for data that can\'t be opened, in any language (CWBA-472)', () => {
    const refused = new ApiError(403, 'Diese Daten können nicht geöffnet werden.');
    expect(isNoAccess(refused)).toBe(true);
    expect(noAccessText(refused)).toBe('Diese Daten können nicht geöffnet werden.');
    expect(noAccessText(new Error('Unknown model MODEL_1'))).toBe('You don’t have access to this data.');
    expect(isNoAccess(new ApiError(500, 'Timeout'))).toBe(false);
  });
});

describe('dashboard builder: stored definitions (CWBA-299)', () => {
  const report = { kind: 'report', spec: startingReport(MODEL, 'Sales') };
  const dash = (w: Record<string, unknown>) =>
    ({ version: 2, kind: 'dashboard', title: 'D', theme: 'light', rowHeight: 40, parameters: [], pages: [{ id: 'p1', title: 'P', layouts: { lg: [{ i: 'w1', x: 0, y: 0, w: 6, h: 8 }] } }], widgets: [{ id: 'w1', type: 'report', title: 'T', showTitle: true, ...w }] }) as unknown as DashboardSpec;

  it('round-trips an inline definition through save and load', () => {
    const loaded = migrateDashboard(JSON.parse(JSON.stringify(dash({ query: report }))));
    expect(loaded.widgets[0].query).toEqual(report);
  });

  it('drops a malformed definition, or one beside a file, and leaves other dashboards alone', () => {
    expect(migrateDashboard(dash({ query: { kind: 'report', spec: { kind: 'report' } } })).widgets[0].query).toBeUndefined();
    expect(migrateDashboard(dash({ query: { kind: 'sql', spec: { sql: 'select 1' } } })).widgets[0].query).toBeUndefined();
    expect(migrateDashboard(dash({ path: '/a.xtable', query: report })).widgets[0]).toMatchObject({ path: '/a.xtable' });
    expect(migrateDashboard(dash({ path: '/a.xtable', query: report })).widgets[0].query).toBeUndefined();
    expect(migrateDashboard(dash({ path: '/a.xtable' })).widgets[0]).toEqual({ id: 'w1', type: 'report', title: 'T', showTitle: true, path: '/a.xtable' });
    // a report that names its own SQL or OLAP source isn't an inline table (no raw queries from a dashboard file)
    expect(inlineOk({ kind: 'report', spec: { ...report.spec, source: { kind: 'sql', connection: 'x', sql: 'select 1' } } })).toBe(false);
  });
});

describe('starter widgets kept in the dashboard (CWBA-308)', () => {
  it('puts each starter document in its widget when nothing was saved as a file', async () => {
    const { cubeStarter, applyStarter } = await import('./starter');
    const plan = cubeStarter(META);
    const base = migrateDashboard({ version: 2, kind: 'dashboard', title: 'D', theme: 'light', rowHeight: 40, parameters: [], pages: [{ id: 'p1', title: 'P', layouts: { lg: [] } }], widgets: [] });
    const { spec } = applyStarter(base, plan, {}, 'p1');
    const data = spec.widgets.filter((w) => w.type === 'analysis' || w.type === 'kpi');
    expect(data.length).toBeGreaterThan(0);
    expect(data.every((w) => !w.path && w.query?.kind === 'analysis')).toBe(true);
    // with saved paths (older flow) the widgets point at the files
    const paths = Object.fromEntries(plan.docs.map((d) => [d.key, `/home/x/${d.key}.xview`]));
    expect(applyStarter(base, plan, paths, 'p1').spec.widgets.filter((w) => w.type === 'analysis').every((w) => w.path?.startsWith('/home/x/') && !w.query)).toBe(true);
  });
});
