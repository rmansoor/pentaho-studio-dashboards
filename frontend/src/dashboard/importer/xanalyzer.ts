/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { AnalysisSpec, ChartType, LevelField, MeasureField, OlapFilter, ParamValue, TrendType } from '@studio/common/lib/types';
import { all, attr, kid, kids, parseXml, splitLevel, text } from './xml';
import { dashboardTexts as t } from '../../i18n/dashboard';

/**
 * Analyzer report (.xanalyzer) → Studio analysis (.xview) (CWBA-144). Carries the cube, row and column levels,
 * measures (values, year-over-year style trends, calculated expressions), member and top/bottom filters, totals and
 * the chart type. Each filter that a dashboard can drive keeps its Analyzer parameter name, so the dashboard importer
 * can bind it. Anything that doesn't carry over is listed in `notes`.
 */
export interface ConvertedAnalysis {
  spec: AnalysisSpec;
  /** Analyzer parameter name → the level its filter is on (what a dashboard binding targets). */
  params: Record<string, { level: string; hierarchy: string; caption: string; members: ParamValue[] }>;
  notes: string[];
}

/** Analyzer's visualization ids (JSON reports) and classic chart types (CHART reports) → Studio views. */
const VIZ: Record<string, ChartType> = {
  ccc_bar: 'column', ccc_barstacked: 'stackedColumn', ccc_barnormalized: 'pctColumn',
  ccc_horzbar: 'bar', ccc_horzbarstacked: 'stackedBar', ccc_horzbarnormalized: 'pctBar',
  ccc_line: 'line', ccc_area: 'stackedArea', ccc_barline: 'combo', ccc_pie: 'pie', ccc_donut: 'donut',
  ccc_scatter: 'scatter', ccc_bubble: 'bubble', ccc_heatgrid: 'heatmap', ccc_treemap: 'treemap', ccc_sunburst: 'sunburst',
  ccc_waterfall: 'waterfall', ccc_boxplot: 'boxplot', ccc_funnel: 'funnel', open_layers: 'geomap', geomap: 'geomap',
  VERTICAL_BAR: 'column', VERTICAL_BAR_STACKED: 'stackedColumn', VERTICAL_BAR_100: 'pctColumn',
  HORIZONTAL_BAR: 'bar', HORIZONTAL_BAR_STACKED: 'stackedBar', HORIZONTAL_BAR_100: 'pctBar',
  LINE: 'line', AREA: 'stackedArea', PIE: 'pie', MULTIPLE_PIE: 'pie', SCATTER: 'scatter', BUBBLE: 'bubble',
  HEATGRID: 'heatmap', VERTICAL_BAR_LINE: 'combo',
};

const TRENDS: Record<string, TrendType> = {
  PCT_CHANGE: 'pctChange', AMOUNT_CHANGE: 'delta', PREVIOUS: 'prev',
};

function label(el: Element): string | null {
  const l = all(el, 'displayLabel')[0];
  return l ? attr(l, 'label') : null;
}

const levelField = (level: string, sort?: string | null, subtotal?: boolean): LevelField => {
  const { hierarchy, caption } = splitLevel(level);
  return { level, hierarchy, caption, ...(sort === 'DESC' ? { sort: 'DESC' as const } : {}), ...(subtotal ? { showSubtotals: true } : {}) };
};

export function convertXanalyzer(xml: string, title: string): ConvertedAnalysis {
  const doc = parseXml(xml);
  const report = all(doc, 'report')[0];
  if (!report) throw new Error(t('importer.notAnalyzer'));
  const notes: string[] = [];
  const catalog = attr(report, 'catalog') ?? '';
  const cube = attr(report, 'cube') ?? '';
  const measureCaption = (formula: string) => splitLevel(formula).caption;

  // measures, in the order Analyzer shows them (gembarOrdinal when present)
  const ms = kids(kid(report, 'measures'), 'measure')
    .map((m, i) => ({ m, order: Number(attr(m, 'gembarOrdinal') ?? i) }))
    .sort((a, b) => a.order - b.order)
    .map(({ m }) => m);
  const measures: MeasureField[] = [];
  ms.forEach((m, i) => {
    const id = `m${i + 1}`;
    const formula = attr(m, 'formula') ?? '';
    const type = attr(m, 'measureTypeEnum') ?? 'VALUE';
    const sortEnum = attr(m, 'sortOrderEnum');
    const sort = sortEnum === 'ASC' ? 'ASC' as const : sortEnum === 'DESC' ? 'DESC' as const : undefined;
    const caption = label(m) ?? (formula ? measureCaption(formula) : `Measure ${i + 1}`);
    if (type === 'VALUE') {
      measures.push({ id, kind: 'base', base: formula, caption, ...(sort ? { sort } : {}) });
    } else if (type === 'TREND') {
      const t = kid(m, 'trendFacet');
      const tt = t ? TRENDS[attr(t, 'trendTypeEnum') ?? ''] : undefined;
      const lvl = t ? attr(t, 'trendAttributeFormula') : null;
      if (tt && lvl) {
        measures.push({ id, kind: 'trend', base: formula, caption, trend: { type: tt, level: lvl, hierarchy: splitLevel(lvl).hierarchy, periods: Number(attr(t!, 'amount') ?? 1) } });
      } else {
        measures.push({ id, kind: 'base', base: formula, caption });
        notes.push(`“${caption}”: the trend type ${t ? attr(t, 'trendTypeEnum') : '(none)'} isn’t supported; shown as the plain measure.`);
      }
    } else if (type === 'EXPRESSION') {
      const expression = text(m, 'expression');
      if (expression) measures.push({ id, kind: 'calc', caption: label(m) ?? `Calculated ${i + 1}`, expression });
      else notes.push(t('importer.calcSkipped'));
    } else {
      notes.push(`“${caption}”: measure type ${type} isn’t supported and was skipped.`);
    }
  });

  const attrs = (group: string) =>
    kids(kid(report, group), 'attribute')
      .map((a, i) => ({ a, order: Number(attr(a, 'gembarOrdinal') ?? i) }))
      .sort((x, y) => x.order - y.order)
      .map(({ a }) => levelField(attr(a, 'formula') ?? '', attr(a, 'sortOrderEnum'), attr(a, 'showSubtotal') === 'true'));
  const rows = attrs('rowAttributes');
  const columns = attrs('columnAttributes');
  if (all(report, 'link').length) notes.push(t('importer.links'));

  // filters
  const filters: OlapFilter[] = [];
  const params: ConvertedAnalysis['params'] = {};
  kids(kid(report, 'filters'), 'filter').forEach((f, fi) => {
    const level = attr(f, 'formula') ?? '';
    const { hierarchy, caption } = splitLevel(level);
    const base = { level, hierarchy, caption };
    for (const p of kids(kid(f, 'predicates'), 'predicate')) {
      const op = attr(p, 'operatorEnum') ?? '';
      const members: ParamValue[] = kids(p, 'member').map((m) => ({ u: attr(m, 'formula') ?? '', c: attr(m, 'caption') ?? '' }));
      const name = attr(p, 'parameterName');
      if (op === 'EQUAL' || op === 'NOT_EQUAL') {
        const id = name || `f${fi + 1}`;
        filters.push({ ...base, id, kind: 'members', mode: op === 'EQUAL' ? 'include' : 'exclude', members });
        if (name) params[name] = { level, hierarchy, caption, members };
      } else {
        notes.push(t('importer.filterSkipped', { caption, op }));
      }
    }
    const tb = kid(f, 'topBottom');
    if (tb) {
      filters.push({ ...base, id: `t${fi + 1}`, kind: 'topN', mode: attr(tb, 'type') === 'BOTTOM' ? 'bottom' : 'top', count: Number(attr(tb, 'count') ?? 10), measure: attr(tb, 'formula') ?? '' });
    }
  });

  // view
  const type = attr(report, 'reportTypeEnum') ?? 'PIVOT';
  const chart = all(report, 'chartOptions')[0];
  let view: ChartType = 'table';
  if (type === 'JSON') {
    let viz = chart ? attr(chart, 'customChartType') : null;
    try {
      viz = (JSON.parse(text(report, 'pluginData') || '[]') as { visualizationId?: string }[])[0]?.visualizationId ?? viz;
    } catch {
      /* keep chartOptions' type */
    }
    view = (viz && VIZ[viz]) || 'column';
    if (!viz || !VIZ[viz]) notes.push(t('importer.chartType', { type: viz ?? t('importer.noChartType') }));
  } else if (type === 'CHART') {
    const ct = chart ? attr(chart, 'chartType') : null;
    view = (ct && VIZ[ct]) || 'column';
    if (!ct || !VIZ[ct]) notes.push(t('importer.chartType', { type: ct ?? t('importer.noChartType') }));
  }
  const legend = chart ? (attr(chart, 'showLegend') === 'false' ? 'none' : (attr(chart, 'legendPosition') ?? 'TOP').toLowerCase()) : 'top';

  const spec: AnalysisSpec = {
    version: 1,
    kind: 'analysis',
    title,
    catalog,
    cube,
    rows,
    columns,
    measures,
    filters,
    view,
    options: {
      showEmpty: attr(report, 'showEmptyCells') === 'true',
      // Analyzer's "column grand total" totals each column, as a row at the bottom: Studio's total row (and vice versa)
      grandTotalRows: attr(report, 'showColumnGrandTotal') === 'true',
      grandTotalCols: attr(report, 'showRowGrandTotal') === 'true',
      legend: (['top', 'right', 'bottom', 'none'].includes(legend) ? legend : 'top') as AnalysisSpec['options']['legend'],
      dataLabels: false,
      palette: 'studio',
      emptyCellText: attr(report, 'emptyCellDisplay') ?? '-',
      autoRefresh: true,
    },
  };
  if (!measures.length) notes.push(t('importer.noMeasures'));
  return { spec, params, notes };
}
