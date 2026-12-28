/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { AnalysisSpec, CubeMeta, DashboardSpec, DashboardWidget, ReportSpec } from '@studio/common/lib/types';

/** A small SteelWheelsSales cube: Sales and Quantity, Markets › Territory, Time › Years/Quarters/Months. */
export const META: CubeMeta = {
  catalog: 'SteelWheels',
  cube: 'SteelWheelsSales',
  caption: 'SteelWheelsSales',
  measures: [
    { uniqueName: '[Measures].[Sales]', name: 'Sales', caption: 'Sales', aggregator: 'sum', calculated: false },
    { uniqueName: '[Measures].[Quantity]', name: 'Quantity', caption: 'Quantity', aggregator: 'sum', calculated: false },
  ],
  dimensions: [
    { uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', type: 'OTHER', hierarchies: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', hasAll: true, levels: [
      { uniqueName: '[Markets].[(All)]', name: '(All)', caption: '(All)', depth: 0, levelType: 'Regular', cardinality: 1 },
      { uniqueName: '[Markets].[Territory]', name: 'Territory', caption: 'Territory', depth: 1, levelType: 'Regular', cardinality: 4 },
    ] }] },
    { uniqueName: '[Time]', name: 'Time', caption: 'Time', type: 'TIME', hierarchies: [{ uniqueName: '[Time]', name: 'Time', caption: 'Time', hasAll: true, levels: [
      { uniqueName: '[Time].[(All)]', name: '(All)', caption: '(All)', depth: 0, levelType: 'Regular', cardinality: 1 },
      { uniqueName: '[Time].[Years]', name: 'Years', caption: 'Years', depth: 1, levelType: 'TimeYears', cardinality: 3, dateFormat: '[yyyy]' },
      { uniqueName: '[Time].[Quarters]', name: 'Quarters', caption: 'Quarters', depth: 2, levelType: 'TimeQuarters', cardinality: 12, dateFormat: "[yyyy].['QTR'q]" },
      { uniqueName: '[Time].[Months]', name: 'Months', caption: 'Months', depth: 3, levelType: 'TimeMonths', cardinality: 36, dateFormat: "[yyyy].['QTR'q].[MMM]" },
    ] }] },
  ],
};

/** Sales by territory. */
export const ANALYSIS: AnalysisSpec = {
  version: 1, kind: 'analysis', title: 'Sales by territory', catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' }], columns: [],
  measures: [{ id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }],
  filters: [],
  view: 'column',
  options: { showEmpty: false, grandTotalRows: true, grandTotalCols: false } as AnalysisSpec['options'],
};

/** Orders by territory and country, from the steel-wheels model. */
export const REPORT: ReportSpec = {
  version: 1, kind: 'report', title: 'Orders', domain: 'steel-wheels.xmi', model: 'BV_ORDERS',
  columns: [
    { id: 'c1', column: 'BC_PRODUCTS_PRODUCTLINE', category: 'c', caption: 'Product line', dataType: 'STRING', aggregation: 'NONE', summary: 'NONE' },
    { id: 'c3', column: 'BC_ORDERDETAILS_TOTAL', category: 'c', caption: 'Sales', dataType: 'NUMERIC', aggregation: 'SUM', summary: 'SUM' },
  ],
  groups: [],
  filters: [],
  options: { distinct: false, rowLimit: 1000 } as ReportSpec['options'],
} as ReportSpec;

export const TERRITORY = { kind: 'olapLevel' as const, level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Markets › Territory' };
export const TERRITORY_COL = { kind: 'metaColumn' as const, column: 'BC_CUSTOMER_W_TER_TERRITORY', category: 'BC_CUSTOMER_W_TER_', caption: 'Territory', dataType: 'STRING' };

export const widget = (w: Partial<DashboardWidget> & Pick<DashboardWidget, 'id' | 'type'>): DashboardWidget => ({ title: w.id, showTitle: true, ...w });

export const dashboard = (widgets: DashboardWidget[], parameters: DashboardSpec['parameters'] = []): DashboardSpec =>
  ({ version: 2, kind: 'dashboard', title: 'Test', rowHeight: 40, pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [] } }], widgets, parameters }) as unknown as DashboardSpec;
