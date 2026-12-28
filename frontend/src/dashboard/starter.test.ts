/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { AnalysisSpec, CubeMeta, MetaModel, ReportSpec } from '@studio/common/lib/types';
import { buildMdx } from '@studio/common/lib/mdx';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import { META, dashboard, widget } from './testFixtures';
import { newDashboard } from './spec';
import { isFilterBar } from './responsive';
import { PROMPT_MAX, TEXT_CAP, applyStarter, levelCounts, levelsToCount, cubeStarter, modelStarter, textCardinality, textColumns, trendLevel } from './starter';

const level = (h: string, name: string, depth: number, cardinality: number) => ({ uniqueName: `[${h}].[${name}]`, name, caption: name, depth, levelType: 'Regular', cardinality });
const dim = (h: string, levels: ReturnType<typeof level>[]) => ({
  uniqueName: `[${h}]`, name: h, caption: h, type: 'OTHER',
  hierarchies: [{ uniqueName: `[${h}]`, name: h, caption: h, hasAll: true, levels: [level(h, '(All)', 0, 1), ...levels] }],
});

/** SteelWheelsSales as Mondrian describes it: markets, customers, products, time and order status. */
const STEEL: CubeMeta = {
  ...META,
  dimensions: [
    dim('Markets', [level('Markets', 'Territory', 1, 4), level('Markets', 'Country', 2, 22), level('Markets', 'City', 4, 73)]),
    dim('Customers', [level('Customers', 'Customer', 1, 122)]),
    dim('Product', [level('Product', 'Line', 1, 7), level('Product', 'Vendor', 2, 13), level('Product', 'Product', 3, 110)]),
    META.dimensions[1],
    dim('Order Status', [level('Order Status', 'Type', 1, 6)]),
  ],
};

describe('a cube starter', () => {
  const plan = cubeStarter(STEEL);
  const doc = (key: string) => plan.docs.find((d) => d.key === key)!.spec as AnalysisSpec;

  it('has a KPI row, a monthly trend, the top dimension and a top 10, with filters for the small levels', () => {
    expect(plan.title).toBe('SteelWheelsSales overview');
    expect(trendLevel(STEEL)?.level.name).toBe('Months');
    expect(doc('trend')).toMatchObject({ view: 'line', rows: [{ level: '[Time].[Months]' }], measures: [{ base: '[Measures].[Sales]' }] });
    expect(doc('by')).toMatchObject({ view: 'bar', rows: [{ level: '[Markets].[Territory]' }], measures: [{ sort: 'DESC' }] });
    expect(doc('trend').measures[0].sort).toBeUndefined();
    expect(doc('top')).toMatchObject({ title: 'Top 10 customers by sales', rows: [{ level: '[Customers].[Customer]' }], filters: [{ kind: 'topN', count: 10, measure: '[Measures].[Sales]' }] });
    expect(plan.widgets.map((w) => w.widget.type)).toEqual(['container', 'kpi', 'kpi', 'analysis', 'analysis', 'analysis', 'prompt', 'prompt', 'prompt']);
    // years, then the first small dimensions; customers have too many members for a dropdown
    expect(plan.parameters.map((p) => p.label)).toEqual(['Years', 'Territory', 'Line']);
    expect(plan.widgets.filter((w) => w.widget.type === 'kpi').map((w) => w.widget.kpi)).toEqual([
      expect.objectContaining({ measure: '[Measures].[Sales]', compareLevel: '[Time].[Months]', compare: 'yearAgo', sparkline: true }),
      expect.objectContaining({ measure: '[Measures].[Quantity]' }),
    ]);
  });

  it('binds every data widget to every filter, and saves each analysis with its query', () => {
    for (const w of plan.widgets.filter((x) => x.widget.type !== 'prompt' && x.widget.type !== 'container')) expect(w.widget.bindings?.map((b) => b.parameter)).toEqual(plan.parameters.map((p) => p.name));
    for (const d of plan.docs) expect((d.spec as AnalysisSpec).exec).toBeTruthy();
    // filtering the trend by year (same hierarchy as its rows) still makes one valid query
    const filtered: AnalysisSpec = { ...doc('trend'), filters: [{ id: 'p', kind: 'members', mode: 'include', level: '[Time].[Years]', hierarchy: '[Time]', caption: 'Years', members: [{ u: '[Time].[2004]', c: '2004' }] }] };
    expect(buildMdx(filtered, STEEL.cube, depthLookup(STEEL)).mdx).toContain('[Time].[2004]');
  });

  it('lays the widgets out in rows across the 12 columns without overlaps', () => {
    const cells = new Set<string>();
    for (const { at } of plan.widgets.filter((w) => w.in === undefined)) {
      expect(at.x + at.w).toBeLessThanOrEqual(12);
      for (let x = at.x; x < at.x + at.w; x++) for (let y = at.y; y < at.y + at.h; y++) {
        expect(cells.has(`${x},${y}`)).toBe(false);
        cells.add(`${x},${y}`);
      }
    }
  });

  it('puts its filters in one filter bar across the top, one row high, labels beside the boxes (CWBA-849)', () => {
    const bar = plan.widgets[0];
    expect(bar.widget).toMatchObject({ type: 'container', showTitle: false, container: { style: 'card' } });
    expect(bar.at).toEqual({ x: 0, y: 0, w: 12, h: 1 });
    const inBar = plan.widgets.filter((w) => w.in === 0);
    expect(inBar.map((w) => w.widget.title)).toEqual(['Years', 'Territory', 'Line']);
    expect(inBar.map((w) => w.at)).toEqual([{ x: 0, y: 0, w: 4, h: 1 }, { x: 4, y: 0, w: 4, h: 1 }, { x: 8, y: 0, w: 4, h: 1 }]);
    for (const w of inBar) expect(w.widget.prompt).toMatchObject({ inline: true, control: 'dropdown', multi: true });
    // the KPI row starts right under the bar
    expect(Math.min(...plan.widgets.filter((w) => w.widget.type === 'kpi').map((w) => w.at.y))).toBe(1);
  });

  it('counts members where Mondrian doesn’t know, and leads with sales even when quantity comes first', async () => {
    const unknown = -2147483648;
    const real: CubeMeta = {
      ...STEEL,
      measures: [...STEEL.measures].reverse(),
      dimensions: STEEL.dimensions.map((d) => ({ ...d, hierarchies: d.hierarchies.map((h) => ({ ...h, levels: h.levels.map((l) => (l.name === 'Territory' || l.name === 'Months' ? l : { ...l, cardinality: unknown })) })) })),
    };
    const asked = levelsToCount(real);
    expect(asked).toEqual(['[Markets].[Country]', '[Customers].[Customer]', '[Product].[Line]', '[Product].[Vendor]', '[Order Status].[Type]']);
    const sizes: Record<string, number> = { '[Markets].[Country]': 22, '[Customers].[Customer]': 122, '[Product].[Line]': 7, '[Product].[Vendor]': 13, '[Order Status].[Type]': 6 };
    const counts = await levelCounts(asked, async (u) => Array(sizes[u]).fill(0));
    const plan = cubeStarter(real, counts);
    expect(plan.parameters.map((p) => p.label)).toEqual(['Years', 'Territory', 'Line']);
    expect(plan.docs.map((d) => d.spec.title)).toEqual(['Sales by month', 'Sales by territory', 'Top 10 customers by sales']);
    expect(plan.widgets.filter((w) => w.widget.type === 'prompt').map((w) => w.at.w)).toEqual([4, 4, 4]);
  });

  it('copes with a cube without time or with one small dimension', () => {
    const flat = cubeStarter({ ...STEEL, dimensions: [STEEL.dimensions[0]] });
    expect(flat.docs.map((d) => d.key)).toEqual(['by']);
    expect(flat.widgets.find((w) => w.widget.type === 'kpi')?.widget.kpi).toMatchObject({ compare: 'none' });
    expect(() => cubeStarter({ ...STEEL, measures: [] })).toThrow(/no measures/);
  });
});

/** steel-wheels' Orders model (BV_ORDERS), as the server describes it. */
const col = (id: string, name: string, dataType: string, defaultAggregation = 'NONE', aggregations: string[] = []) => ({ id, category: 'C', name, dataType, defaultAggregation, aggregations });
const SUMS = ['SUM', 'AVERAGE', 'MINIMUM', 'MAXIMUM'];
const ORDERS: MetaModel = {
  domain: 'steel-wheels.xmi',
  model: 'BV_ORDERS',
  name: 'Orders',
  categories: [
    { id: 'CUST', name: 'Customer', columns: [col('TERRITORY', 'Territory', 'STRING'), col('CREDITLIMIT', 'Credit Limit', 'NUMERIC'), col('COUNTRY', 'Country', 'STRING'), col('POSTALCODE', 'Postalcode', 'STRING'), col('STATE', 'State', 'STRING'), col('CITY', 'City', 'STRING'), col('PHONE', 'Phone', 'STRING'), col('CUSTOMERNAME', 'Customer Name', 'STRING'), col('CUSTOMERNUMBER', 'Customer Number', 'NUMERIC')] },
    { id: 'ORD', name: 'Orders', columns: [col('ORDERNUMBER', 'Order Number', 'NUMERIC', 'NONE', ['COUNT', 'COUNT_DISTINCT']), col('ORDERDATE', 'Order Date', 'DATE'), col('STATUS', 'Status', 'STRING'), col('COMMENTS', 'Comments', 'STRING'), col('QUANTITYORDERED', 'Quantity Ordered', 'NUMERIC', 'SUM', SUMS), col('PRICEEACH', 'Price Sold', 'NUMERIC', 'SUM', SUMS), col('TOTAL', 'Total', 'NUMERIC', 'SUM', SUMS)] },
    { id: 'PROD', name: 'Products', columns: [col('PRODUCTCODE', 'Product Code', 'STRING'), col('PRODUCTNAME', 'Product Name', 'STRING'), col('PRODUCTLINE', 'Product Line', 'STRING'), col('PRODUCTSCALE', 'Product Scale', 'STRING'), col('PRODUCTVENDOR', 'Product Vendor', 'STRING'), col('BUYPRICE', 'Buy Price', 'NUMERIC', 'SUM', SUMS)] },
  ],
};
const MANY = PROMPT_MAX + 1;
const COUNTS = new Map([['TERRITORY', 5], ['COUNTRY', 27], ['STATE', 17], ['CITY', MANY], ['CUSTOMERNAME', MANY], ['STATUS', 6], ['PRODUCTNAME', MANY], ['PRODUCTLINE', 7], ['PRODUCTSCALE', 8], ['PRODUCTVENDOR', 13]]);

describe('a reporting model starter', () => {
  const plan = modelStarter(ORDERS, COUNTS);
  const doc = (key: string) => plan.docs.find((d) => d.key === key)!.spec as ReportSpec;

  it('sums the totals (not prices or order numbers) by territory and product line, with top customers and the latest orders', () => {
    expect(doc('by').columns.map((c) => [c.column, c.aggregation])).toEqual([['TERRITORY', 'NONE'], ['TOTAL', 'SUM'], ['QUANTITYORDERED', 'SUM']]);
    expect(doc('by').columns[1].sort).toBe('DESC');
    expect(doc('by2').title).toBe('Total by product line');
    expect(doc('top')).toMatchObject({ title: 'Top 10 customers by total', options: { rowLimit: 10 } });
    expect(doc('detail').columns.map((c) => c.column)).toEqual(['ORDERDATE', 'CUSTOMERNAME', 'TERRITORY', 'STATUS', 'PRODUCTLINE', 'TOTAL', 'QUANTITYORDERED']);
    expect(doc('detail').columns[0]).toMatchObject({ column: 'ORDERDATE', sort: 'DESC' });
    expect(doc('detail').options.distinct).toBe(false);
    for (const d of plan.docs) expect((d.spec as ReportSpec).exec).toBeTruthy();
  });

  it('turns the shortest list of each category into a filter bound to every table', () => {
    expect(plan.parameters.map((p) => p.label)).toEqual(['Territory', 'Status', 'Product Line']);
    const prompt = plan.widgets.find((w) => w.widget.type === 'prompt')!.widget.prompt!;
    expect(prompt.source).toEqual({ type: 'meta', domain: ORDERS.domain, model: 'BV_ORDERS', column: 'TERRITORY', category: 'CUST' });
    for (const w of plan.widgets.filter((x) => x.widget.type === 'report')) {
      expect(w.widget.bindings?.map((b) => b.target)).toContainEqual({ kind: 'metaColumn', column: 'TERRITORY', category: 'CUST', caption: 'Territory', dataType: 'STRING' });
    }
  });

  it('counts values with one distinct query per text column, skipping columns it can’t read', async () => {
    const asked: unknown[] = [];
    const progress: number[][] = [];
    const counts = await textCardinality(ORDERS, textColumns(ORDERS), async (body) => {
      asked.push(body);
      if (JSON.stringify(body).includes('COUNTRY')) throw new Error('no access');
      return { rows: JSON.stringify(body).includes('TERRITORY') ? [[1], [2], [3], [4]] : [] };
    }, (done, of) => progress.push([done, of]));
    // codes, phone numbers and free text aren't asked about
    expect(asked).toHaveLength(10);
    expect(progress.at(-1)).toEqual([10, 10]);
    expect(asked[0]).toMatchObject({ distinct: true });
    expect(counts.get('TERRITORY')).toBe(4);
    expect(counts.has('COUNTRY')).toBe(false);
  });
});

describe('putting a starter on the dashboard', () => {
  const plan = cubeStarter(STEEL);
  const paths = Object.fromEntries(plan.docs.map((d) => [d.key, `/home/admin/${d.key}.xview`]));

  it('fills an empty dashboard’s page and names it', () => {
    const empty = newDashboard();
    const { spec, pageId } = applyStarter(empty, plan, paths, empty.pages[0].id);
    expect(pageId).toBe(empty.pages[0].id);
    expect(spec.title).toBe('SteelWheelsSales overview');
    expect(spec.pages[0].layouts.lg).toHaveLength(plan.widgets.filter((w) => w.in === undefined).length);
    expect(spec.widgets.find((w) => w.type === 'kpi')?.path).toBe('/home/admin/trend.xview');
  });

  it('places the bar on the page and its filters in the bar, which draws as a filter bar (CWBA-849)', () => {
    const empty = newDashboard();
    const { spec } = applyStarter(empty, plan, paths, empty.pages[0].id);
    const byId = new Map(spec.widgets.map((w) => [w.id, w]));
    const bar = spec.widgets.find((w) => w.type === 'container')!;
    const prompts = spec.widgets.filter((w) => w.type === 'prompt');
    expect(bar.container!.tabs[0].layout.map((it) => it.i)).toEqual(prompts.map((w) => w.id));
    expect(spec.pages[0].layouts.lg.map((it) => it.i)).not.toContain(prompts[0].id);
    expect(spec.pages[0].layouts.lg.find((it) => it.i === bar.id)).toMatchObject({ y: 0, h: 1, w: 12 });
    expect(isFilterBar(bar, byId)).toBe(true);
    expect(bar.container!.tabs[0].id).not.toBe('filters');
  });

  it('adds a page to a dashboard that has widgets, keeping its title and its filters', () => {
    const before = { ...dashboard([widget({ id: 'a', type: 'text' })], [{ name: 'years', label: 'Mine', type: 'members', defaults: [] }]), title: 'Mine' };
    const { spec, pageId } = applyStarter(before, plan, paths, before.pages[0].id);
    expect(spec.title).toBe('Mine');
    expect(spec.pages).toHaveLength(2);
    expect(spec.pages[1]).toMatchObject({ id: pageId, title: 'SteelWheelsSales overview' });
    expect(spec.parameters.map((p) => p.name)).toEqual(['years', 'years_2', 'territory', 'line']);
    const yearsPrompt = spec.widgets.find((w) => w.prompt?.source.type === 'olap' && w.title === 'Years')!;
    expect(yearsPrompt.prompt?.parameter).toBe('years_2');
    expect(spec.widgets.find((w) => w.type === 'analysis')?.bindings?.[0].parameter).toBe('years_2');
  });
});

describe('a wide reporting model (review of #28)', () => {
  it('sizes up at most TEXT_CAP text columns, likely filter columns first', () => {
    const wide: MetaModel = { ...ORDERS, categories: [{ id: 'W', name: 'Wide', columns: [
      ...Array.from({ length: 40 }, (_, i) => col(`NOTE_${i}`, `Note ${i}`, 'STRING')),
      col('REGION', 'Region', 'STRING'), col('PRODUCTLINE', 'Product Line', 'STRING'),
    ] }] };
    const picked = textColumns(wide);
    expect(picked).toHaveLength(TEXT_CAP);
    expect(picked.slice(0, 2).map((c) => c.id)).toEqual(['REGION', 'PRODUCTLINE']);
  });
});
