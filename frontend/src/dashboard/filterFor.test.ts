/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { CubeMeta, MetaModel } from '@studio/common/lib/types';
import { addFilterFor, bindToExisting, filterCandidates, paramNameFor, reachableWidgets, type WidgetSource } from './filterFor';
import { dashboard, widget } from './testFixtures';

const lvl = (uniqueName: string, caption: string, depth: number) => ({ uniqueName, name: caption, caption, depth, levelType: 'Regular', cardinality: 4 });
const CUBE: CubeMeta = {
  catalog: 'SteelWheels', cube: 'SteelWheelsSales', caption: 'SteelWheelsSales',
  measures: [],
  dimensions: [
    { uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', type: 'StandardDimension', hierarchies: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', hasAll: true, levels: [lvl('[Markets].[(All)]', '(All)', 0), lvl('[Markets].[Territory]', 'Territory', 1), lvl('[Markets].[Country]', 'Country', 2)] }] },
    { uniqueName: '[Measures]', name: 'Measures', caption: 'Measures', type: 'MeasuresDimension', hierarchies: [{ uniqueName: '[Measures]', name: 'Measures', caption: 'Measures', hasAll: false, levels: [lvl('[Measures].[MeasuresLevel]', 'MeasuresLevel', 0)] }] },
  ],
} as CubeMeta;
const col = (id: string, name: string, dataType: string) => ({ id, category: 'C', name, dataType, defaultAggregation: 'NONE', aggregations: [] });
const MODEL = { domain: 'orders.xmi', model: 'BV_ORDERS', name: 'Orders', categories: [{ id: 'C', name: 'Customers', columns: [col('TER', 'territory', 'STRING'), col('ODATE', 'Order Date', 'DATE'), col('AMT', 'Amount', 'NUMERIC')] }] } as unknown as MetaModel;

const spec = dashboard([
  widget({ id: 'a', type: 'analysis', title: 'Sales by month', path: '/a.xview' }),
  widget({ id: 'r', type: 'report', title: 'Orders', path: '/r.xtable' }),
  widget({ id: 'k', type: 'kpi', title: 'KPI', path: '/k.xview', bindings: [{ parameter: 'country', target: { kind: 'olapLevel', level: '[Markets].[Country]', hierarchy: '[Markets]', caption: 'Markets › Country' } }] }),
]);
const sources: WidgetSource[] = [
  { kind: 'olap', widgetId: 'a', catalog: 'SteelWheels', cube: 'SteelWheelsSales', meta: CUBE },
  { kind: 'meta', widgetId: 'r', domain: 'orders.xmi', model: 'BV_ORDERS', meta: MODEL },
  { kind: 'olap', widgetId: 'k', catalog: 'SteelWheels', cube: 'SteelWheelsSales', meta: CUBE },
];

describe('Add a filter for… (CWBA-203)', () => {
  it('lists each level and column once, without (All) or measures, marking what is already filtered', () => {
    const cs = filterCandidates(spec, sources);
    expect(cs.map((c) => c.path)).toEqual(['Markets › Territory', 'Markets › Country', 'Customers › territory', 'Customers › Order Date', 'Customers › Amount']);
    expect(cs.find((c) => c.caption === 'Country')?.existing).toEqual(['country']);
    expect(cs.find((c) => c.caption === 'Order Date')).toMatchObject({ control: 'dateRange', multi: false });
    expect(cs.find((c) => c.caption === 'Amount')).toMatchObject({ control: 'number' });
    expect(cs[0]).toMatchObject({ control: 'dropdown', multi: true, group: 'SteelWheelsSales' });
  });

  it('reaches every widget with that level, and a report column with the same name', () => {
    const territory = filterCandidates(spec, sources)[0];
    expect(reachableWidgets(territory, sources).map((r) => [r.widgetId, r.how, r.target.caption])).toEqual([
      ['a', 'same', 'Markets › Territory'],
      ['r', 'caption', 'Customers › territory'],
      ['k', 'same', 'Markets › Territory'],
    ]);
    const date = filterCandidates(spec, sources).find((c) => c.caption === 'Order Date')!;
    expect(reachableWidgets(date, sources).map((r) => r.widgetId)).toEqual(['r']);
  });

  it('names the parameter from the caption, uniquely', () => {
    expect(paramNameFor(spec, 'Product Line')).toBe('product_line');
    expect(paramNameFor({ ...spec, parameters: [{ name: 'country', label: 'c', type: 'members', defaults: [] }] }, 'Country')).toBe('country_2');
    expect(paramNameFor(spec, '2004 sales')).toBe('f_2004_sales');
    expect(paramNameFor(spec, '***')).toBe('filter');
  });

  it('adds the parameter, a filter control at the top and the listeners in one step', () => {
    const page = { id: 'p1', title: 'P', layouts: { lg: [{ i: 'a', x: 0, y: 0, w: 12, h: 8 }, { i: 'r', x: 0, y: 8, w: 6, h: 8 }, { i: 'k', x: 6, y: 8, w: 6, h: 8 }] } };
    const s0 = { ...spec, pages: [page] };
    const territory = filterCandidates(s0, sources)[0];
    const { spec: s1, parameter, widget: f } = addFilterFor(s0, territory, reachableWidgets(territory, sources), 'p1');
    expect(parameter).toBe('territory');
    expect(s1.parameters.at(-1)).toEqual({ name: 'territory', label: 'Territory', type: 'members', defaults: [] });
    expect(f).toMatchObject({ type: 'prompt', title: 'Territory', prompt: { parameter: 'territory', control: 'dropdown', multi: true, source: { type: 'olap', level: '[Markets].[Territory]' } } });
    const lg = s1.pages[0].layouts.lg;
    expect(lg.find((it) => it.i === f.id)).toMatchObject({ x: 0, y: 0, w: 4, h: 2 });
    expect(lg.find((it) => it.i === 'a')?.y).toBe(2);
    expect(s1.widgets.find((w) => w.id === 'r')?.bindings).toEqual([{ parameter: 'territory', target: expect.objectContaining({ kind: 'metaColumn', column: 'TER' }) }]);
    // a second filter goes beside the first
    const country = filterCandidates(s1, sources).find((c) => c.caption === 'Country')!;
    const { spec: s2, widget: g } = addFilterFor(s1, country, [], 'p1');
    expect(s2.pages[0].layouts.lg.find((it) => it.i === g.id)).toMatchObject({ x: 4, y: 0 });
    expect(s2.pages[0].layouts.lg.find((it) => it.i === 'a')?.y).toBe(2);
  });

  it('connects widgets to the existing filter instead of adding a second one (CWBA-204)', () => {
    const territory = filterCandidates(spec, sources)[0];
    const reach = reachableWidgets(territory, sources);
    const { spec: s1 } = addFilterFor({ ...spec, pages: [{ id: 'p1', title: 'P', layouts: { lg: [] } }] }, territory, reach.slice(0, 1), 'p1');
    const again = filterCandidates(s1, sources)[0];
    expect(again.existing).toEqual(['territory']);
    const s2 = bindToExisting(s1, 'territory', reach);
    expect(s2.parameters.map((p) => p.name)).toEqual(['territory']);
    expect(s2.widgets.filter((w) => w.type === 'prompt')).toHaveLength(1);
    expect(s2.widgets.filter((w) => (w.bindings ?? []).some((b) => b.parameter === 'territory')).map((w) => w.id)).toEqual(['a', 'r', 'k']);
    // a widget already listening is left alone (no duplicate binding)
    expect(s2.widgets.find((w) => w.id === 'a')?.bindings).toHaveLength(1);
  });
});
