/**
 * One kernel input per chart type (CWBA-165), for the parity check (the same SVG from Node and from the server's
 * Rhino) and the timings in the PR. Labels hold the characters an SVG must escape, so every type is also an escaping
 * check.
 */
import type { KernelInput } from './kernel';

type Model = KernelInput['model'];
const level = (caption: string) => ({ level: `[${caption}].[${caption}]`, hierarchy: `[${caption}]`, caption });
const measure = (caption: string) => ({ id: caption, kind: 'base', caption });

/** A pivot with the given row levels, measures and rows ([captions], [values]). */
export function pivot(levels: string[], measures: string[], rows: [string[], (number | null)[]][]): Model {
  const columns = measures.map((m, i) => ({ key: `c${i}`, path: [], measure: measure(m), measureIndex: i, additive: true }));
  return {
    rowLevels: levels.map(level),
    columnLevels: [],
    columns,
    rows: rows.map(([caps, values], i) => ({
      key: `r${i}`,
      kind: 'data',
      headers: caps.map((c, j) => ({ caption: c, level: level(levels[j]!), member: { u: `[${levels[j]}].[${c}]`, c } })),
      values,
      formatted: values.map((v) => (v === null ? null : String(v))),
    })),
    stats: measures.map(() => ({ min: 0, max: 0 })),
    rowCount: rows.length,
    colCount: measures.length,
  } as unknown as Model;
}

const QUARTERS = ['Q1 <draft>', 'Q2 & Q3', 'Q4 ]]>', 'Next "Q1"'];
const byQuarter = (measures: string[]) => pivot(['Quarter'], measures, QUARTERS.map((q, i) => [[q], measures.map((_, m) => 1000 * (i + 1) + 350 * m * (i % 2 ? -1 : 1) + 500)]));
const options = { showEmpty: false, grandTotalRows: false, grandTotalCols: false, legend: 'bottom', dataLabels: true, palette: 'studio', emptyCellText: '', autoRefresh: false };

const nested = pivot(['Region', 'Country'], ['Sales'], [
  [['EMEA', 'Germany'], [4200]], [['EMEA', 'France'], [3100]], [['EMEA', 'Côte d\'Ivoire'], [800]],
  [['Americas', 'USA'], [9100]], [['Americas', 'Brazil'], [2300]], [['APAC', 'Japan'], [5200]], [['APAC', '中国'], [6100]],
]);
const grid = pivot(['Product', 'Month'], ['Units'], ['A', 'B', 'C'].flatMap((p, pi) => ['Jan', 'Feb', 'Mar', 'Apr'].map((m, mi) => [[p, m], [((pi + 1) * 37 + mi * 13) % 90]] as [string[], number[]])));
const heat = { ...grid, columnLevels: [], columns: ['Jan', 'Feb', 'Mar'].map((m, i) => ({ key: `c${i}`, path: [{ caption: m }], measure: measure('Units'), measureIndex: 0, additive: true })), rows: ['North', 'South', 'East & West'].map((r, ri) => ({ key: `r${ri}`, kind: 'data', headers: [{ caption: r, level: level('Region') }], values: [ri * 10 + 5, ri * 7 + 12, 30 - ri * 4], formatted: [] })) } as unknown as Model;
const countries = pivot(['Country'], ['Sales'], [[['Germany'], [4200]], [['USA'], [9100]], [['Brazil'], [2300]], [['Japan'], [5200]], [['UK'], [3000]]]);
const states = pivot(['State'], ['Sales'], [[['CA'], [900]], [['texas'], [700]], [['New York'], [650]], [['WA'], [300]]]);
const laender = pivot(['Land'], ['Sales'], [[['BY'], [900]], [['BE'], [400]], [['Nordrhein-Westfalen'], [1200]], [['Baden-Württemberg'], [800]]]);
const places = pivot(['City'], ['Latitude', 'Longitude', 'Sales'], [[['Berlin'], [52.52, 13.4, 300]], [['São Paulo'], [-23.55, -46.63, 500]], [['Tokyo'], [35.68, 139.69, 800]]]);

const base = { width: 520, height: 300, language: 'en', separators: { decimal: '.', group: ',' } };
const of = (view: KernelInput['view'], model: Model, extra: Partial<KernelInput> = {}): KernelInput =>
  ({ ...base, view, model, options: { ...options }, ...extra }) as KernelInput;

/** Every chart type a dashboard draws; the maps name the topology they need (the test or the server supplies it). */
export const FIXTURES: Record<string, KernelInput & { needs?: 'world' | 'us' | 'region:DE' }> = {
  column: of('column', byQuarter(['Sales', 'Cost']), { extras: { references: [{ label: 'Target <2k>', value: 2500 }], events: [{ at: 'Q2 & Q3', label: 'Launch & "beta"' }] } }),
  stackedColumn: of('stackedColumn', byQuarter(['Sales', 'Cost'])),
  pctColumn: of('pctColumn', byQuarter(['Sales', 'Cost'])),
  bar: of('bar', byQuarter(['Sales', 'Cost'])),
  stackedBar: of('stackedBar', byQuarter(['Sales', 'Cost'])),
  pctBar: of('pctBar', byQuarter(['Sales', 'Cost'])),
  combo: of('combo', byQuarter(['Sales', 'Margin'])),
  waterfall: of('waterfall', byQuarter(['Sales'])),
  line: of('line', byQuarter(['Sales', 'Cost']), { extras: { forecast: { periods: 2 } } }),
  area: of('area', byQuarter(['Sales'])),
  stackedArea: of('stackedArea', byQuarter(['Sales', 'Cost'])),
  radar: of('radar', byQuarter(['Sales', 'Cost'])),
  pie: of('pie', byQuarter(['Sales'])),
  donut: of('donut', byQuarter(['Sales'])),
  treemap: of('treemap', nested),
  sunburst: of('sunburst', nested),
  funnel: of('funnel', byQuarter(['Sales'])),
  scatter: of('scatter', byQuarter(['Sales', 'Cost'])),
  bubble: of('bubble', byQuarter(['Sales', 'Cost', 'Margin'])),
  heatmap: of('heatmap', heat),
  boxplot: of('boxplot', grid),
  geomap: { ...of('geomap', countries), needs: 'world' },
  usmap: { ...of('usmap', states), needs: 'us' },
  regionmap: { ...of('regionmap', laender, { options: { ...options, mapCountry: 'DE' } as KernelInput['options'] }), needs: 'region:DE' },
  pointmap: { ...of('pointmap', places), needs: 'world' },
  gauge: of('gauge', byQuarter(['Sales'])),
};
