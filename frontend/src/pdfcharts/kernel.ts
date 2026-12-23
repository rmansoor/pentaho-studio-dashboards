/**
 * The chart kernel for dashboard PDFs (CWBA-165): the browser's own chart code, run on the server by Rhino.
 *
 * The server sends what a widget shows (its pivot model, chart type, options and extras) as JSON; the kernel builds
 * the ECharts option with the same functions the browser uses (buildChart, withExtras) and has ECharts render it to
 * an SVG string with its server-side renderer. No DOM, no network, no timers: maps are registered from the topology
 * the server passes in. The server runs each render in a fresh scope, so nothing registered here outlives it.
 */
import './env';
import * as echarts from 'echarts';
import { installIntl, setSeparators, type Separators } from './intl';

installIntl(globalThis as unknown as Record<string, unknown>);
import { buildChart, seriesColors, sumsOnly } from '@studio/common/lib/chart';
import { withExtras, type ChartExtras } from '@studio/common/lib/chartExtras';
import { registerRegionMap, registerUsStatesMap, registerWorldMap, type ToFeatures } from '@studio/common/lib/geo';
import { setLanguage } from '@studio/common/lib/i18n';
import { feature } from 'topojson-client';
import type { PivotModel } from '@studio/common/lib/pivot';
import type { AnalysisOptions, ChartType } from '@studio/common/lib/types';

export interface KernelInput {
  view: ChartType;
  model: PivotModel;
  options: AnalysisOptions;
  extras?: ChartExtras;
  width: number;
  height: number;
  /** BCP 47 language for the chart's own texts (legend "Forecast", "Total"...). */
  language?: string;
  /** The locale's number separators (Rhino has no Intl). */
  separators?: Separators;
  /** The map a map chart is drawn on: the topology the browser loads for it, read by the server from the plugin. */
  map?: { kind: 'world' | 'us' | 'region'; country?: string; topology: unknown };
}

/** The ECharts option the browser would draw for this input (also used by the parity test). */
export function optionFor(input: KernelInput): echarts.EChartsCoreOption {
  setSeparators(input.separators);
  if (input.language) setLanguage(input.language);
  const built = buildChart(input.model, input.view, input.options, false);
  const option = input.extras ? withExtras(built.option, input.view, input.extras, seriesColors(input.options)) : built.option;
  // a PDF is a picture of one moment: no animation, tooltips, toolbox or a treemap's breadcrumb trail
  const series = (Array.isArray(option.series) ? option.series : option.series ? [option.series] : []).map((s) =>
    (s as { type?: string }).type === 'treemap' ? { ...s, breadcrumb: { show: false } } : s,
  );
  return { ...(option as object), series, animation: false, tooltip: undefined, toolbox: undefined } as echarts.EChartsCoreOption;
}

/**
 * Why the browser would show a message instead of this chart (a 100% chart or waterfall of values that can't be
 * added up, CWBA-417); null when it draws it.
 */
export function problem(input: KernelInput): string | null {
  const seen = new Set<number>();
  const measures = input.model.columns
    .filter((c) => !c.key.startsWith('coltotal-') && !seen.has(c.measureIndex) && seen.add(c.measureIndex))
    .map((c) => ({ name: c.measure.caption, adds: c.additive !== false }));
  return sumsOnly(input.view, measures);
}

/** Renders the input (a JSON string) to an SVG string; an empty string when the browser wouldn't draw it either. */
export function render(inputJson: string): string {
  const input = JSON.parse(inputJson) as KernelInput;
  if (problem(input)) return '';
  const map = input.map;
  if (map?.kind === 'world') registerWorldMap(map.topology, feature as ToFeatures);
  else if (map?.kind === 'us') registerUsStatesMap(map.topology, feature as ToFeatures);
  else if (map?.kind === 'region' && map.country) registerRegionMap(map.country, map.topology, feature as ToFeatures);
  const chart = echarts.init(null, null, { renderer: 'svg', ssr: true, width: input.width, height: input.height });
  try {
    chart.setOption(optionFor(input));
    return chart.renderToSVGString();
  } finally {
    chart.dispose();
  }
}

/** The ECharts version bundled, which the server logs and the build checks against the browser's. */
export const echartsVersion: string = echarts.version;
