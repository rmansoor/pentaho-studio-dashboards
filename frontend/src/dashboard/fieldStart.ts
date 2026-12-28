/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { levelIndex, newSpec, toLevelField, toMeasureField } from '@studio/common/analyzer/fields';
import type { AnalysisSpec, ChartType, CubeMeta, InlineQuery, MetaModel, ModelChartSpec } from '@studio/common/lib/types';
import { CHART_POINTS } from './modelChart';
import { fieldsOf, isNumeric } from './tableSpec';
import { currentLanguage } from '@studio/common/lib/i18n';
import { buildersTexts as t } from '../i18n/builders';

/**
 * Chart suggestions and starting a widget from one field (CWBA-306). Suggestions come from the fields a chart already
 * has, as Tableau's "Show Me" does: a date and a measure suggest a line, a category and a measure a bar, two measures a
 * scatter, one measure on its own a KPI tile. Nothing is queried to decide.
 */

export interface ChartShape {
  /** The chart's dimensions in order (x first), and whether each is a date. */
  dims: { date: boolean }[];
  measures: number;
}

/** Chart types that fit the fields, best first (at most four). */
export function suggestViews(s: ChartShape): ChartType[] {
  if (s.measures === 0) return [];
  if (s.dims.length === 0) return s.measures >= 2 ? ['scatter', 'kpi', 'column'] : ['kpi', 'gauge'];
  const [first, second] = s.dims;
  if (s.measures >= 2 && s.dims.length === 1 && !first.date) return ['scatter', 'combo', 'column', 'bar'];
  if (first.date) return second ? ['stackedArea', 'line', 'stackedColumn'] : ['line', 'area', 'column'];
  if (second) return ['stackedColumn', 'heatmap', 'stackedBar', 'column'];
  return ['column', 'bar', 'pie', 'treemap'];
}

/** A cube chart's shape: its row then column levels, dated when the level has a date format or a time dimension. */
export function cubeShape(spec: AnalysisSpec, meta: CubeMeta | undefined): ChartShape {
  const idx = meta ? levelIndex(meta) : new Map();
  const dated = (level: string) => {
    const l = idx.get(level);
    return !!l && (!!l.level.dateFormat || /time/i.test(l.dimType ?? ''));
  };
  return { dims: [...spec.rows, ...spec.columns].map((l) => ({ date: dated(l.level) })), measures: spec.measures.length };
}

/** A model chart's shape: x, then colour, then any other dimension. */
export function modelShape(c: ModelChartSpec): ChartShape {
  const order = [c.encoding.x, c.encoding.color, ...c.dimensions.map((d) => d.column)].filter((x, i, a): x is string => !!x && a.indexOf(x) === i);
  const dims = order.map((col) => c.dimensions.find((d) => d.column === col)).filter((d): d is ModelChartSpec['dimensions'][number] => !!d);
  return { dims: dims.map((d) => ({ date: /DATE|TIME/i.test(d.dataType) })), measures: c.measures.length };
}

/** A field dragged from the Fields panel: a cube level or measure, or a model column. */
export type DraggedField =
  | { kind: 'level'; catalog: string; cube: string; level: string }
  | { kind: 'measure'; catalog: string; cube: string; measure: string }
  | { kind: 'column'; domain: string; model: string; column: string; dataset?: { id: string; name: string } };

export const FIELD_MIME = 'application/x-studio-field';

/**
 * The widget a dropped field starts, read with the source as the user sees it: a level gives the main measure by that
 * level; a measure on its own a KPI tile; a model column a chart of the first number by it (or a count of rows); a
 * number column the sum by the model's first text column. The view is the first suggestion.
 */
export function startFromField(f: DraggedField, read: { cube?: CubeMeta; model?: MetaModel }): { query: InlineQuery; title: string } {
  if (f.kind === 'level' || f.kind === 'measure') {
    const meta = read.cube;
    if (!meta) throw new Error(t('errors.cubeUnreadable'));
    const main = meta.measures.find((m) => !m.calculated) ?? meta.measures[0];
    const base = newSpec(meta.catalog, meta.cube, '');
    if (f.kind === 'measure') {
      const m = meta.measures.find((x) => x.uniqueName === f.measure);
      if (!m) throw new Error(t('errors.noMeasure'));
      const spec: AnalysisSpec = { ...base, title: m.caption, measures: [toMeasureField(m)], view: 'kpi' };
      return { query: { kind: 'analysis', spec }, title: m.caption };
    }
    const at = levelIndex(meta).get(f.level);
    if (!at || !main) throw new Error(t('errors.noLevel'));
    const title = `${main.caption} by ${at.level.caption.toLowerCase()}`;
    const draft: AnalysisSpec = { ...base, title, rows: [toLevelField(at.level, at.hierarchy)], measures: [toMeasureField(main)] };
    const view = suggestViews(cubeShape(draft, meta))[0] ?? 'column';
    return { query: { kind: 'analysis', spec: { ...draft, view } }, title };
  }
  const model = read.model;
  if (!model) throw new Error(t('errors.modelUnreadable'));
  const fields = fieldsOf(model);
  const col = fields.find((x) => x.id === f.column);
  if (!col) throw new Error(t('errors.noColumn'));
  const dim = (x: typeof col) => ({ column: x.id, category: x.categoryId, caption: x.name, dataType: x.dataType });
  let dimensions: ModelChartSpec['dimensions'];
  let measures: ModelChartSpec['measures'];
  if (isNumeric(col.dataType)) {
    const by = fields.find((x) => !isNumeric(x.dataType));
    dimensions = by ? [dim(by)] : [];
    measures = [{ ...dim(col), agg: 'SUM' }];
  } else {
    const num = fields.find((x) => isNumeric(x.dataType));
    dimensions = [dim(col)];
    measures = [num ? { ...dim(num), agg: 'SUM' } : { ...dim(col), caption: t('start.countOf', { name: col.name }), agg: 'COUNT' }];
  }
  // English lower-cases the dimension ("Amount by ordered"); other languages keep its caption as it is
  const title = dimensions.length ? t('start.by', { measure: measures[0].caption, dimension: currentLanguage() === 'en' ? dimensions[0].caption.toLowerCase() : dimensions[0].caption }) : measures[0].caption;
  const chart: ModelChartSpec = {
    version: 1,
    kind: 'modelChart',
    title,
    source: { domain: model.domain, model: model.model, modelName: model.name },
    dimensions,
    measures,
    filters: [],
    limit: CHART_POINTS,
    view: 'column',
    encoding: { x: dimensions[0]?.column, color: null },
    options: { legend: 'top', dataLabels: false, palette: 'studio' },
  };
  const view = suggestViews({ dims: dimensions.map((d) => ({ date: /DATE|TIME/i.test(d.dataType) })), measures: measures.length })[0] ?? 'column';
  return { query: { kind: 'chart', spec: { ...chart, view }, ...(f.dataset ? { dataset: f.dataset } : {}) }, title };
}

/** Reads a dragged field from a drop event, or null when the drop isn't one. */
export function readDragged(e: Event): DraggedField | null {
  const dt = (e as DragEvent).dataTransfer;
  const raw = dt?.getData(FIELD_MIME);
  if (!raw) return null;
  try {
    const f = JSON.parse(raw) as DraggedField;
    return f && typeof f === 'object' && ['level', 'measure', 'column'].includes(f.kind) ? f : null;
  } catch {
    return null;
  }
}
