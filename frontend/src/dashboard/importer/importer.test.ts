/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { interpolateTitle } from '../params';
import { split, templateCells } from './layout';
import { paramColumns, parseMql } from './mql';
import { convertXanalyzer } from './xanalyzer';
import { convertXdash, ddKey, friendlyName } from './xdash';

// Synthetic files in the shape of Dashboard Designer / Analyzer files (not Pentaho's sample content).

const XANALYZER = `<?xml version="1.0" encoding="UTF-8"?>
<reportRecord xmlns="http://www.pentaho.com">
 <report catalog="SteelWheels" cube="SteelWheelsSales" reportTypeEnum="JSON" showRowGrandTotal="true" showColumnGrandTotal="false" showEmptyCells="false" emptyCellDisplay="-">
  <measures>
   <measure formula="[Measures].[Sales]" measureTypeEnum="VALUE" sortOrderEnum="DESC" gembarOrdinal="1"/>
   <measure formula="[Measures].[Sales]" measureTypeEnum="TREND" gembarOrdinal="0">
    <displayLabels><displayLabel locale="" label="YoY %"/></displayLabels>
    <trendFacet trendTypeEnum="PCT_CHANGE" trendDirectionEnum="LAG" amount="1" trendAttributeFormula="[Time].[Years]"/>
   </measure>
   <measure measureTypeEnum="EXPRESSION" gembarOrdinal="2">
    <displayLabels><displayLabel locale="" label="Cancelled"/></displayLabels>
    <expression>([Measures].[Sales],[Order Status].[Cancelled])</expression>
   </measure>
   <measure formula="[Measures].[Quantity]" measureTypeEnum="RANK"/>
  </measures>
  <columnAttributes><attribute formula="[Time].[Years]" sortOrderEnum="ASC"/></columnAttributes>
  <rowAttributes>
   <attribute formula="[Markets].[Country]" sortOrderEnum="ASC" showSubtotal="true" gembarOrdinal="0"/>
   <attribute formula="[Product].[Product]" sortOrderEnum="DESC" gembarOrdinal="1"><link type="URL" url="http://example.com/{Product}"/></attribute>
  </rowAttributes>
  <filters>
   <filter formula="[Markets].[Territory]"><predicates>
    <predicate ordinal="1" operatorEnum="EQUAL" parameterName="parm">
     <member formula="[Markets].[EMEA]" caption="EMEA"/><member formula="[Markets].[NA]" caption="NA"/>
    </predicate></predicates></filter>
   <filter formula="[Product].[Line]"><predicates>
    <predicate ordinal="1" operatorEnum="NOT_EQUAL"><member formula="[Product].[Ships]" caption="Ships"/></predicate>
    <predicate ordinal="2" operatorEnum="CONTAIN"/></predicates></filter>
   <filter formula="[Customers].[Customer]"><topBottom count="10" type="TOP" formula="[Measures].[Sales]"/></filter>
  </filters>
  <chartOptions chartType="CUSTOM" customChartType="ccc_pie" legendPosition="RIGHT" showLegend="true"/>
  <pluginData>[{"visualizationId":"ccc_barstacked"}]</pluginData>
 </report>
</reportRecord>`;

const mqlXml = (column: string, view: string, extra = '') => `<?xml version="1.0" encoding="UTF-8"?>
<mql><domain_id>steel-wheels</domain_id><model_id>BV_ORDERS</model_id>${extra}
<selections><selection><view>${view}</view><column>${column}</column><aggregation>NONE</aggregation></selection></selections>
<constraints>${extra ? '<constraint><operator>AND</operator><condition>EQUALS([BC_C.BC_C_TERRITORY];[param:F_TERRITORY])</condition></constraint>' : ''}</constraints>
<orders><order><direction>DESC</direction><view_id>${view}</view_id><column_id>${column}</column_id></order></orders></mql>`;
const esc = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

const XDASH = `<?xml version="1.0" encoding="UTF-8"?>
<dashboard>
 <title>Sales (dashboard)</title><heading>Sales Performance</heading>
 <documentation><description>Imported for tests</description></documentation>
 <template-ref>xul/01-2-by-2.xul</template-ref><theme-ref>3-Midnight</theme-ref>
 <layout><overlay xmlns:pho="http://www.pentaho.com">
  <box id="Panel_1" pho:title="Territory Sales" flex="1"/>
  <box id="Panel_2" pho:title="Orders by Country {parm}" flex="1"/>
  <box id="Panel_3" pho:title="Average Sale" flex="1"/>
  <box id="Panel_4" pho:title="Untitled 4"/>
 </overlay></layout>
 <parameters>
  <parameter><name>111$111$[Markets].[Territory]</name><defaultValue/></parameter>
  <parameter><name>Territory12345678</name><defaultValue>NA</defaultValue></parameter>
  <parameter><name>Country12345679</name><defaultValue>Canada|USA</defaultValue></parameter>
  <parameter><name>region</name><defaultValue>NA</defaultValue></parameter>
 </parameters>
 <widgets>
  <widget><type>AnalyzerComponent</type><GUID>111</GUID><htmlObject>content-area-Panel_1</htmlObject>
   <xactionPath>/public/a/Pie.xanalyzer</xactionPath><localizedName>Territory Pie</localizedName>
   <outputParameters><parameter0><id>111__dollar_[Markets].[Territory]</id><enabled>true</enabled></parameter0>
    <parameter1><id>111__dollar_[Markets].[Country]</id><enabled>true</enabled></parameter1></outputParameters>
   <parameters/></widget>
  <widget><type>AnalyzerComponent</type><GUID>222</GUID><htmlObject>content-area-Panel_2</htmlObject>
   <xactionPath>/public/a/Orders.xanalyzer</xactionPath><localizedName>Country Orders</localizedName>
   <parameters><parameter0><const>NIL</const><var>111__dollar_[Markets].[Territory]</var><name>parm</name></parameter0>
    <parameter1><const>HTML</const><var/><name>Output Type</name></parameter1>
    <parameter2><const>NIL</const><var>Country12345679</var><name>NOPE</name></parameter2></parameters></widget>
  <widget><type>PentahoChartComponent</type><GUID>333</GUID><htmlObject>content-area-Panel_3</htmlObject>
   <mqlQuery><cols><Column><id>BC_ORDERDETAILS_TOTAL</id><name>Total</name><type>FLOAT</type></Column></cols>
    <query>${esc(mqlXml('BC_ORDERDETAILS_TOTAL', 'CAT_ORDERS').replace('<aggregation>NONE</aggregation>', '<aggregation>AVERAGE</aggregation>'))}</query></mqlQuery>
   <chartModel><legend/><dialPlot/></chartModel></widget>
  <widget><type>radioComponent</type><GUID>444</GUID><htmlObject>widgetContainer-content-pov_widget_1</htmlObject>
   <parameter>Territory12345678</parameter><title>Territory</title>
   <parameters><parameter0><const>listmql</const><var/><name>command</name></parameter0>
    <parameter1><const>${esc(mqlXml('BC_C_TERRITORY', 'BC_C'))}</const><var/><name>mql</name></parameter1></parameters></widget>
  <widget><type>selectMultiComponent</type><GUID>555</GUID><htmlObject>widgetContainer-content-pov_widget_2</htmlObject>
   <parameter>Country12345679</parameter><title>Country</title><isMultiple>true</isMultiple>
   <parameters><parameter0><const>${esc(mqlXml('BC_C_COUNTRY', 'BC_C', '<parameters><parameter defaultValue="NA" name="F_TERRITORY" type="STRING"/></parameters>'))}</const><var/><name>mql</name></parameter0>
    <parameter1><const>NA</const><var>Territory12345678</var><name>__dollar_F_TERRITORY</name></parameter1></parameters></widget>
  <widget><type>FlashComponent</type><GUID>666</GUID><htmlObject>content-area-Panel_4</htmlObject><localizedName>Old flash</localizedName></widget>
 </widgets>
</dashboard>`;

describe('layout', () => {
  it('splits a length into whole parts that add up', () => {
    expect(split(12, [1, 1, 1])).toEqual([4, 4, 4]);
    expect(split(12, [1, 1, 1, 1, 1])).toEqual([2, 3, 2, 3, 2]);
    expect(split(16, [2, 1, 1])).toEqual([8, 4, 4]);
  });

  it('places a 2-by-2 template in quadrants, and a 2-then-1 as two stacked on the left', () => {
    expect(templateCells('xul/01-2-by-2.xul', [1, 2, 3, 4], 2, 16)).toEqual([
      { panel: 1, x: 0, y: 2, w: 6, h: 8 }, { panel: 2, x: 6, y: 2, w: 6, h: 8 },
      { panel: 3, x: 0, y: 10, w: 6, h: 8 }, { panel: 4, x: 6, y: 10, w: 6, h: 8 },
    ]);
    expect(templateCells('02-2-then-1', [1, 2, 3], 0, 16)).toEqual([
      { panel: 1, x: 0, y: 0, w: 6, h: 8 }, { panel: 2, x: 0, y: 8, w: 6, h: 8 }, { panel: 3, x: 6, y: 0, w: 6, h: 16 },
    ]);
  });

  it('honours a panel’s flex, and stacks panels of an unknown template', () => {
    expect(templateCells('06-top-bot', [1, 2], 0, 16, { 1: 3 }).map((c) => c.h)).toEqual([12, 4]);
    expect(templateCells('05-1-over-2', [1, 2, 3], 0, 12, { 2: 2 }).map((c) => c.w)).toEqual([12, 8, 4]);
    expect(templateCells('custom.xul', [1, 2], 0, 16).map((c) => [c.y, c.h])).toEqual([[0, 8], [8, 8]]);
  });
});

describe('convertXanalyzer', () => {
  const r = convertXanalyzer(XANALYZER, 'Orders');

  it('keeps the cube, levels in their order, totals and options', () => {
    expect(r.spec).toMatchObject({ kind: 'analysis', title: 'Orders', catalog: 'SteelWheels', cube: 'SteelWheelsSales' });
    expect(r.spec.rows).toEqual([
      { level: '[Markets].[Country]', hierarchy: '[Markets]', caption: 'Country', showSubtotals: true },
      { level: '[Product].[Product]', hierarchy: '[Product]', caption: 'Product', sort: 'DESC' },
    ]);
    expect(r.spec.columns.map((c) => c.level)).toEqual(['[Time].[Years]']);
        // Analyzer's showRowGrandTotal is a total column; showColumnGrandTotal a total row
    expect(r.spec.options).toMatchObject({ grandTotalRows: false, grandTotalCols: true, showEmpty: false, legend: 'right' });
  });

  it('converts value, trend and calculated measures in display order, and skips the rest with a note', () => {
    expect(r.spec.measures).toEqual([
      { id: 'm1', kind: 'trend', base: '[Measures].[Sales]', caption: 'YoY %', trend: { type: 'pctChange', level: '[Time].[Years]', hierarchy: '[Time]', periods: 1 } },
      { id: 'm2', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales', sort: 'DESC' },
      { id: 'm3', kind: 'calc', caption: 'Cancelled', expression: '([Measures].[Sales],[Order Status].[Cancelled])' },
    ]);
    expect(r.notes.some((n) => /RANK/.test(n))).toBe(true);
  });

  it('keeps member filters (named by their parameter), exclusions and top N; notes what it drops', () => {
    expect(r.spec.filters).toEqual([
      { id: 'parm', kind: 'members', mode: 'include', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory', members: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[NA]', c: 'NA' }] },
      { id: 'f2', kind: 'members', mode: 'exclude', level: '[Product].[Line]', hierarchy: '[Product]', caption: 'Line', members: [{ u: '[Product].[Ships]', c: 'Ships' }] },
      { id: 't3', kind: 'topN', mode: 'top', count: 10, measure: '[Measures].[Sales]', level: '[Customers].[Customer]', hierarchy: '[Customers]', caption: 'Customer' },
    ]);
    expect(r.params.parm).toMatchObject({ level: '[Markets].[Territory]', hierarchy: '[Markets]' });
    expect(r.notes.some((n) => /CONTAIN/.test(n))).toBe(true);
    expect(r.notes.some((n) => /Links on members/.test(n))).toBe(true);
  });

  it('takes the chart type from the visualization id, and pivots stay tables', () => {
    expect(r.spec.view).toBe('stackedColumn');
    expect(convertXanalyzer(XANALYZER.replace('reportTypeEnum="JSON"', 'reportTypeEnum="PIVOT"'), 'x').spec.view).toBe('table');
    const classic = convertXanalyzer(XANALYZER.replace('reportTypeEnum="JSON"', 'reportTypeEnum="CHART"').replace('chartType="CUSTOM"', 'chartType="HORIZONTAL_BAR"'), 'x');
    expect(classic.spec.view).toBe('bar');
    const odd = convertXanalyzer(XANALYZER.replace('ccc_barstacked', 'ccc_weird'), 'x');
    expect(odd.spec.view).toBe('column');
    expect(odd.notes.some((n) => /ccc_weird/.test(n))).toBe(true);
  });

  it('rejects files that aren’t Analyzer reports', () => {
    expect(() => convertXanalyzer('<x/>', 'x')).toThrow(/Analyzer/);
    expect(() => convertXanalyzer('<x', 'x')).toThrow(/XML/);
  });
});

describe('MQL', () => {
  it('reads selections, orders, parameters and which column a parameter filters', () => {
    const m = parseMql(mqlXml('BC_C_COUNTRY', 'BC_C', '<parameters><parameter defaultValue="NA" name="F_TERRITORY" type="STRING"/></parameters>'));
    expect(m).toMatchObject({ domain: 'steel-wheels', model: 'BV_ORDERS', selections: [{ view: 'BC_C', column: 'BC_C_COUNTRY', aggregation: 'NONE' }], params: [{ name: 'F_TERRITORY', defaultValue: 'NA' }], orders: [{ column: 'BC_C_COUNTRY', direction: 'DESC' }] });
    expect(paramColumns(m)).toEqual({ F_TERRITORY: 'BC_C_TERRITORY' });
  });
});

describe('convertXdash', () => {
  const files: Record<string, string> = { '/public/a/Pie.xanalyzer': XANALYZER, '/public/a/Orders.xanalyzer': XANALYZER };
  const ctx = {
    folder: '/home/admin/Sales (imported)',
    readFile: async (p: string) => {
      if (!(p in files)) throw new Error('not found');
      return files[p];
    },
    domainFor: async (d: string, m: string) => (d === 'steel-wheels' && m === 'BV_ORDERS' ? 'steel-wheels.xmi' : null),
  };

  it('builds the dashboard: title, analyses saved next to it, a chart as a report, filters on top', async () => {
    const r = await convertXdash(XDASH, ctx);
    expect(r.dashboard).toMatchObject({ version: 2, kind: 'dashboard', title: 'Sales Performance', description: 'Imported for tests', theme: 'light' });
    expect(r.files.map((f) => f.path)).toEqual([
      '/home/admin/Sales (imported)/Territory Pie.xview',
      '/home/admin/Sales (imported)/Country Orders.xview',
      '/home/admin/Sales (imported)/Average Sale.xtable',
    ]);
    expect(JSON.parse(r.files[2].content)).toMatchObject({ kind: 'report', domain: 'steel-wheels.xmi', model: 'BV_ORDERS', columns: [{ column: 'BC_ORDERDETAILS_TOTAL', category: 'CAT_ORDERS', aggregation: 'AVERAGE', dataType: 'NUMERIC', caption: 'Total (average)' }] });
    expect(r.dashboard.widgets.map((w) => [w.id, w.type])).toEqual([['w111', 'analysis'], ['w222', 'analysis'], ['w333', 'report'], ['w444', 'prompt'], ['w555', 'prompt']]);
    const lg = Object.fromEntries(r.dashboard.pages[0].layouts.lg.map((l) => [l.i, l]));
    expect([lg.w444, lg.w555]).toEqual([{ i: 'w444', x: 0, y: 0, w: 6, h: 4 }, { i: 'w555', x: 6, y: 0, w: 6, h: 4 }]);
    expect(lg.w111).toEqual({ i: 'w111', x: 0, y: 4, w: 6, h: 8 });
    expect(lg.w333).toEqual({ i: 'w333', x: 0, y: 12, w: 6, h: 8 });
  });

  it('makes the report a .prpt once Quick reports are .prpt files (CWBA-706)', async () => {
    const r = await convertXdash(XDASH, { ...ctx, prptReports: true });
    expect(r.files.map((f) => f.path)).toEqual([
      '/home/admin/Sales (imported)/Territory Pie.xview',
      '/home/admin/Sales (imported)/Country Orders.xview',
      '/home/admin/Sales (imported)/Average Sale.prpt',
    ]);
    expect(r.dashboard.widgets.find((w) => w.id === 'w333')!.path).toBe('/home/admin/Sales (imported)/Average Sale.prpt');
    expect(JSON.parse(r.files[2].content)).toMatchObject({ kind: 'report', domain: 'steel-wheels.xmi', model: 'BV_ORDERS' });
  });

  it('gives same-named panels their own files instead of overwriting one with the other', async () => {
    const same = XDASH.replace('<localizedName>Territory Pie</localizedName>', '<localizedName>Sales</localizedName>')
      .replace('<localizedName>Country Orders</localizedName>', '<localizedName>sales</localizedName>')
      .replace('pho:title="Average Sale"', 'pho:title="Sales"');
    const r = await convertXdash(same, ctx);
    expect(r.files.map((f) => f.path)).toEqual([
      '/home/admin/Sales (imported)/Sales.xview',
      '/home/admin/Sales (imported)/sales (2).xview',
      '/home/admin/Sales (imported)/Sales.xtable',
    ]);
    const path = (id: string) => r.dashboard.widgets.find((w) => w.id === id)!.path;
    expect([path('w111'), path('w222'), path('w333')]).toEqual(r.files.map((f) => f.path));
  });

  it('turns content linking into click-to-filter, panel parameters into bindings, and {parm} in titles', async () => {
    const r = await convertXdash(XDASH, ctx);
    const pie = r.dashboard.widgets.find((w) => w.id === 'w111')!;
    const orders = r.dashboard.widgets.find((w) => w.id === 'w222')!;
    expect(pie.linkParameter).toBe('territory');
    expect(orders.bindings).toEqual([{ parameter: 'territory', target: { kind: 'olapLevel', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' } }]);
    expect(orders.title).toBe('Orders by Country {territory}');
    expect(r.notes.some((n) => /one parameter.*Territory.*not Country/.test(n))).toBe(true);
    expect(r.notes.some((n) => /no filter named “NOPE”/.test(n))).toBe(true);
  });

  it('makes metadata filters, the dependent one narrowed by its parent, with their defaults', async () => {
    const r = await convertXdash(XDASH, ctx);
    const terr = r.dashboard.widgets.find((w) => w.id === 'w444')!;
    const country = r.dashboard.widgets.find((w) => w.id === 'w555')!;
    expect(terr.prompt).toEqual({ parameter: 'territory_2', control: 'radio', multi: false, source: { type: 'meta', domain: 'steel-wheels.xmi', model: 'BV_ORDERS', column: 'BC_C_TERRITORY', category: 'BC_C' } });
    expect(country.prompt).toMatchObject({ parameter: 'country', control: 'list', multi: true });
    const params = Object.fromEntries(r.dashboard.parameters.map((p) => [p.name, p]));
    expect(params.country).toMatchObject({ label: 'Country', defaults: [{ u: 'Canada', c: 'Canada' }, { u: 'USA', c: 'USA' }], dependsOn: ['territory_2'] });
    expect(params.territory_2.defaults).toEqual([{ u: 'NA', c: 'NA' }]);
  });

  it('reports what doesn’t carry over: unknown panels, unused parameters, the theme, the dial', async () => {
    const r = await convertXdash(XDASH, ctx);
    expect(r.notes.some((n) => /FlashComponent panels aren’t supported/.test(n))).toBe(true);
    expect(r.notes.some((n) => /“region” \(default NA\) isn’t used/.test(n))).toBe(true);
    expect(r.notes.some((n) => /3-Midnight theme/.test(n))).toBe(true);
    expect(r.notes.some((n) => /dial chart is shown as a table/.test(n))).toBe(true);
    expect(r.dashboard.parameters.map((p) => p.name)).not.toContain('region');
  });

  it('skips a panel whose report is missing, or whose model isn’t on this server', async () => {
    const r = await convertXdash(XDASH, { ...ctx, readFile: async () => { throw new Error('gone'); }, domainFor: async () => null });
    expect(r.dashboard.widgets).toEqual([]);
    expect(r.notes.filter((n) => /couldn’t read the Analyzer report|isn’t on this server/.test(n))).toHaveLength(5);
  });

  it('rejects other files', async () => {
    await expect(convertXdash('<report/>', ctx)).rejects.toThrow(/Dashboard Designer/);
  });

  it('names parameters readably and uniquely', () => {
    expect(ddKey('94236$94236$[Markets].[Territory]')).toBe('94236$[Markets].[Territory]');
    expect(ddKey('94236__dollar_[Markets].[Territory]')).toBe('94236$[Markets].[Territory]');
    expect(friendlyName('94236$[Markets].[State Province]')).toEqual({ name: 'state_province', label: 'State Province' });
    expect(friendlyName('Product Line1299170441565')).toEqual({ name: 'product_line', label: 'Product Line' });
  });
});

describe('interpolateTitle', () => {
  it('fills {name} with the value, drops it when empty, and leaves unknown names alone', () => {
    expect(interpolateTitle('Orders by Country {territory}', { territory: [{ u: 'a', c: 'EMEA' }] })).toBe('Orders by Country EMEA');
    expect(interpolateTitle('Orders by Country {territory}', { territory: [] })).toBe('Orders by Country');
    expect(interpolateTitle('Sales {nope}', {})).toBe('Sales {nope}');
  });
});
