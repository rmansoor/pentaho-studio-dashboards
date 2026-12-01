import { describe, expect, it } from 'vitest';
import { buildMdx } from '@studio/common/lib/mdx';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import type { AnalysisSpec, CubeMeta, KpiConfig } from '@studio/common/lib/types';
import { kpiProblem, kpiResult, kpiSpec, kpiStatus, periodsPerYear, rowsFromCellSet, timeLevels, type KpiRow } from './kpi';

const META: CubeMeta = {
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

const FILE: AnalysisSpec = {
  version: 1, kind: 'analysis', title: 'Sales by territory', catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' }], columns: [],
  measures: [{ id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }],
  filters: [{ id: 'f1', kind: 'members', mode: 'include', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory', members: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }],
  view: 'column',
  options: { showEmpty: false, grandTotalRows: true, grandTotalCols: false } as AnalysisSpec['options'],
};

const YOY: KpiConfig = { measure: '[Measures].[Sales]', compareLevel: '[Time].[Months]', compare: 'yearAgo', sparkline: true, thresholds: { good: 0, warn: -5 } };

describe('kpiSpec', () => {
  it('runs the measure over the last 12 months with data, with the same month a year earlier beside it, keeping the file’s filters', () => {
    const s = kpiSpec(FILE, META, YOY);
    expect(s.rows).toEqual([{ level: '[Time].[Months]', hierarchy: '[Time]', caption: 'Time › Months' }]);
    expect(s.measures[1]).toMatchObject({ kind: 'trend', trend: { type: 'prev', level: '[Time].[Months]', hierarchy: '[Time]', periods: 12 } });
    expect(s.filters.map((f) => f.kind)).toEqual(['members', 'lastN']);
    const mdx = buildMdx(s, META.cube, depthLookup(META)).mdx;
    expect(mdx).toContain('[Time].CurrentMember.Lag(12)');
    expect(mdx).toContain('Tail(Filter(');
    expect(mdx).toContain(', 12)');
    expect(mdx).toContain('[Markets].[EMEA]');
  });

  it('compares with the previous period, and without a time level shows the total', () => {
    expect(kpiSpec(FILE, META, { ...YOY, compare: 'previous', sparkline: false }).measures[1].trend?.periods).toBe(1);
    const total = kpiSpec(FILE, META, { measure: '[Measures].[Quantity]', compare: 'target', target: 1000 });
    expect(total.rows).toEqual([]);
    expect(total.measures).toHaveLength(1);
    expect(total.filters).toHaveLength(1);
  });

  it('knows how many periods make a year, and lists time levels first', () => {
    expect([1, 2, 3].map((i) => periodsPerYear(META.dimensions[1].hierarchies[0].levels[i]))).toEqual([1, 4, 12]);
    expect(timeLevels(META).map((t) => t.level.name)).toEqual(['Years', 'Quarters', 'Months', 'Territory']);
  });

  it('explains configurations that can’t run', () => {
    expect(kpiProblem({ measure: '' }, META)).toMatch(/measure/);
    expect(kpiProblem({ measure: '[Measures].[Sales]', compare: 'yearAgo' }, META)).toMatch(/time level/);
    expect(kpiProblem({ measure: '[Measures].[Sales]', compareLevel: '[Markets].[Territory]', compare: 'yearAgo' }, META)).toMatch(/year, quarter, month or day/);
    expect(kpiProblem({ measure: '[Measures].[Sales]', compare: 'target' }, META)).toMatch(/target/);
    expect(kpiProblem(YOY, META)).toBeNull();
  });
});

describe('kpiResult', () => {
  const rows: KpiRow[] = [
    { label: 'Mar', value: 80, formatted: '80', compare: 60, compareFormatted: '60' },
    { label: 'Apr', value: 90, formatted: '90', compare: 100, compareFormatted: '100' },
    { label: 'May', value: 110, formatted: '110', compare: 100, compareFormatted: '100' },
  ];

  it('shows the latest period, the change versus a year earlier, its status and the sparkline', () => {
    expect(kpiResult(rows, YOY)).toEqual({
      value: 110, formatted: '110', period: 'May',
      compare: { value: 100, formatted: '100', label: 'a year earlier' },
      delta: 10, deltaPct: 10, status: 'good', spark: [80, 90, 110],
    });
  });

  it('compares with a target and flips colours when lower is better', () => {
    const r = kpiResult(rows, { measure: 'm', compareLevel: '[Time].[Months]', compare: 'target', target: 100, thresholds: { good: 0, warn: -5 }, higherIsBetter: false });
    expect(r).toMatchObject({ compare: { value: 100, label: 'target' }, deltaPct: 10, status: 'bad', spark: [] });
  });

  it('has no comparison when the earlier period has no data, and no status without thresholds', () => {
    const r = kpiResult([{ label: 'Jan', value: 5, formatted: '5', compare: null, compareFormatted: '' }], { ...YOY, thresholds: undefined });
    expect(r).toMatchObject({ value: 5, compare: null, delta: null, status: null });
  });

  it('grades the change: green, amber, red', () => {
    const k = { measure: 'm', thresholds: { good: 5, warn: -5 } };
    expect([10, 0, -10].map((p) => kpiStatus(p, k))).toEqual(['good', 'warn', 'bad']);
    expect(kpiStatus(null, k)).toBeNull();
  });

  it('reads rows from a cell set, and a single cell when there is no time level', () => {
    expect(rowsFromCellSet({ columns: [], rows: [[{ u: '[Time].[2005].[QTR2].[May]', c: 'May' } as never]], cells: [[[110, '110'], [100, '100']]] })).toEqual([{ label: 'May', value: 110, formatted: '110', compare: 100, compareFormatted: '100' }]);
    expect(rowsFromCellSet({ columns: [], rows: [], cells: [[[42, '42']]] })).toEqual([{ label: '', value: 42, formatted: '42', compare: null, compareFormatted: '' }]);
  });
});
