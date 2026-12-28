/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { analysisExec } from '@studio/common/analyzer/exec';
import { newSpec } from '@studio/common/analyzer/fields';
import { newReport, queryBody, reportExec } from '@studio/common/report/reportModel';
import type {
  AnalysisSpec,
  ChartType,
  CubeMeta,
  DashboardLayoutItem,
  DashboardParameter,
  DashboardSpec,
  DashboardWidget,
  KpiConfig,
  LevelMeta,
  MetaColumn,
  MetaModel,
  ReportColumn,
  ReportSpec,
  WidgetBinding,
} from '@studio/common/lib/types';
import { uid } from '@studio/common/lib/history';
import { levelUnit } from './dates';
import { periodsPerYear } from './kpi';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Starter dashboards (CWBA-152): pick a cube or reporting model and get a first dashboard of a few widgets and
 * filters, chosen by heuristics from the source's metadata:
 * - a cube's key measures become a KPI row, its time level a trend chart, its top dimension a bar chart and a level
 *   with many members a top-10 chart;
 * - a model's numbers are summed by its main text column, its busiest text column gets a top-10 table, and the rest
 *   is a detail list (newest first when there's a date);
 * - levels and text columns with few values (up to {@link PROMPT_MAX} of them) become filters bound to every widget.
 *
 * A plan holds the analyses and reports to save and the dashboard widgets that show them; {@link applyStarter} puts
 * the widgets onto a page once the documents are saved.
 */

/** Most values a level or column may have to become a filter, and most filters. */
export const PROMPT_MAX = 30;
const MAX_PROMPTS = 3;
const KPI_COUNT = 3;

export interface StarterDoc {
  key: string;
  ext: 'xview' | 'xtable';
  spec: AnalysisSpec | ReportSpec;
}

/** A dashboard widget whose `path` is a {@link StarterDoc} key until the documents are saved. */
export interface StarterWidget {
  widget: Omit<DashboardWidget, 'id'>;
  /** Placement on the 12-column desktop grid, relative to the top of the starter's area (or of its container). */
  at: Omit<DashboardLayoutItem, 'i'>;
  /** The index in the plan's widgets of the container this widget is in (CWBA-849); placed in the page when absent. */
  in?: number;
}

export interface StarterPlan {
  title: string;
  docs: StarterDoc[];
  widgets: StarterWidget[];
  parameters: DashboardParameter[];
}

const slug = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '') || 'filter';

interface Cell {
  widget: Omit<DashboardWidget, 'id'>;
  w: number;
  h: number;
  /** A container's widgets, laid out side by side in its one tab. */
  inner?: Cell[];
}

/** Lays widgets out in rows across the 12 columns; a row is as tall as its tallest widget. */
function rows(groups: Cell[][]): StarterWidget[] {
  const out: StarterWidget[] = [];
  const held: StarterWidget[] = [];
  let y = 0;
  for (const g of groups.filter((r) => r.length)) {
    let x = 0;
    for (const { widget, w, h, inner } of g) {
      out.push({ widget, at: { x, y, w, h } });
      let ix = 0;
      for (const c of inner ?? []) {
        held.push({ widget: c.widget, at: { x: ix, y: 0, w: c.w, h: c.h }, in: out.length - 1 });
        ix += c.w;
      }
      x += w;
    }
    y += Math.max(...g.map((c) => c.h));
  }
  return [...out, ...held];
}

/**
 * The starter's filters as one filter bar across the top (CWBA-849): a card container one row high, its filters
 * side by side with their labels beside the boxes.
 */
function filterBar(prompts: Cell[]): Cell[] {
  if (!prompts.length) return [];
  const inner = prompts.map((p) => ({ ...p, widget: { ...p.widget, showTitle: false, prompt: { ...p.widget.prompt!, inline: true } }, w: Math.floor(12 / prompts.length), h: 1 }));
  return [{ widget: { type: 'container', title: t('sheet.filters'), showTitle: false, container: { style: 'card', tabs: [{ id: 'filters', title: t('sheet.filters'), layout: [] }] } }, w: 12, h: 1, inner }];
}

// ------------------------------------------------------------------ cubes

interface Lv {
  level: LevelMeta;
  hierarchy: string;
  caption: string;
}

/** The level below the All member of each hierarchy, and every level, of a cube (measures left out). */
function cubeLevels(meta: CubeMeta) {
  const tops: Lv[] = [];
  const all: Lv[] = [];
  for (const d of meta.dimensions) {
    if (d.type === 'MEASURE' || d.uniqueName === '[Measures]') continue;
    for (const h of d.hierarchies) {
      const levels = h.levels.filter((l) => !/all/i.test(l.levelType) && (l.depth > 0 || h.hasAll === false));
      const lv = levels.map((l) => ({ level: l, hierarchy: h.uniqueName, caption: l.caption }));
      if (lv.length) tops.push(lv[0]);
      all.push(...lv);
    }
  }
  return { tops, all };
}

const RANK = { month: 0, quarter: 1, year: 2, week: 3, day: 4 } as const;

/** The level a trend runs over: months, else quarters, else years; never so many points that the line is noise. */
export function trendLevel(meta: CubeMeta): Lv | null {
  const timed = cubeLevels(meta).all.filter((l) => l.level.dateFormat && levelUnit(l.level.dateFormat));
  const fit = timed.filter((l) => !l.level.cardinality || l.level.cardinality <= 120);
  const pick = (fit.length ? fit : timed).sort((a, b) => RANK[levelUnit(a.level.dateFormat!)!] - RANK[levelUnit(b.level.dateFormat!)!]);
  return pick[0] ?? null;
}

const field = (l: Lv) => ({ level: l.level.uniqueName, hierarchy: l.hierarchy, caption: l.caption });

/** Levels whose size Mondrian didn't report: the top two of every hierarchy except time. */
export const levelsToCount = (meta: CubeMeta): string[] =>
  cubeLevels(meta).all.filter((l) => !(l.level.cardinality > 0) && l.level.depth <= 2 && !l.level.dateFormat).map((l) => l.level.uniqueName);

/** How many members levels have, up to COUNT_CAP (one member list each, read as the user). */
export async function levelCounts(levels: string[], members: (level: string) => Promise<unknown[]>): Promise<Map<string, number>> {
  const out = new Map<string, number>();
  await Promise.all(
    levels.map(async (u) => {
      try {
        out.set(u, (await members(u)).length);
      } catch {
        // left out of the starter's choices
      }
    }),
  );
  return out;
}
export const COUNT_CAP = 201;

/** The measure a starter leads with: sales, revenue or an amount when there's one, else the cube's first. */
const mainFirst = <T extends { caption: string; calculated: boolean }>(ms: T[]) => {
  const plain = ms.filter((m) => !m.calculated).concat(ms.filter((m) => m.calculated));
  const lead = plain.find((m) => /sales|revenue|amount|turnover|total/i.test(m.caption));
  return lead ? [lead, ...plain.filter((m) => m !== lead)] : plain;
};

/**
 * The starter for a cube. Mondrian often doesn't know how many members a level has, so `counts` (from
 * {@link levelCounts}) fills in for the levels {@link levelsToCount} names.
 */
export function cubeStarter(meta: CubeMeta, counts: Map<string, number> = new Map()): StarterPlan {
  const { tops: rawTops, all: rawAll } = cubeLevels(meta);
  const sized = (l: Lv): Lv => ({ ...l, level: { ...l.level, cardinality: counts.get(l.level.uniqueName) ?? (l.level.cardinality > 0 ? l.level.cardinality : 0) } });
  const tops = rawTops.map(sized);
  const all = rawAll.map(sized);
  const trend = trendLevel(meta);
  const timeHier = new Set(all.filter((l) => l.level.dateFormat).map((l) => l.hierarchy));
  const dims = tops.filter((l) => !timeHier.has(l.hierarchy));
  const measures = mainFirst(meta.measures);
  const main = measures[0];
  if (!main) throw new Error(t('starter.noMeasures'));
  // breakdowns are ordered biggest first; a trend keeps time order
  const analysis = (title: string, view: ChartType, rowsOn: Lv[], extra: Partial<AnalysisSpec> = {}): AnalysisSpec => {
    const ranked = view !== 'line' && rowsOn.length > 0;
    const spec: AnalysisSpec = {
      ...newSpec(meta.catalog, meta.cube, title),
      title,
      rows: rowsOn.map(field),
      measures: [{ id: 'm1', kind: 'base', base: main.uniqueName, caption: main.caption, ...(ranked ? { sort: 'DESC' as const } : {}) }],
      view,
      ...extra,
    };
    return { ...spec, exec: analysisExec(spec, meta) };
  };
  const docs: StarterDoc[] = [];

  // the breakdowns: the top dimension with a manageable number of members, and a detailed level for a top 10
  const byDim = dims.find((l) => l.level.cardinality > 1 && l.level.cardinality <= 50) ?? dims[0];
  const detailed = all
    .filter((l) => !timeHier.has(l.hierarchy) && l.level.cardinality > 20 && l.hierarchy !== byDim?.hierarchy)
    .sort((a, b) => a.level.depth - b.level.depth)[0];
  if (trend) docs.push({ key: 'trend', ext: 'xview', spec: analysis(`${main.caption} by ${levelUnit(trend.level.dateFormat!) ?? trend.caption.toLowerCase()}`, 'line', [trend]) });
  if (byDim) docs.push({ key: 'by', ext: 'xview', spec: analysis(`${main.caption} by ${byDim.caption.toLowerCase()}`, 'bar', [byDim]) });
  if (detailed) {
    docs.push({
      key: 'top',
      ext: 'xview',
      spec: analysis(`Top 10 ${plural(detailed.caption)} by ${main.caption.toLowerCase()}`, 'bar', [detailed], {
        filters: [{ id: 'top10', kind: 'topN', ...field(detailed), mode: 'top', count: 10, measure: main.uniqueName }],
      }),
    });
  }
  if (!docs.length) docs.push({ key: 'total', ext: 'xview', spec: analysis(`${main.caption}`, 'table', []) });

  // filters: levels with few members, time first (years), at most MAX_PROMPTS, one per hierarchy
  const promptLevels: Lv[] = [];
  // the top time level (years) is small in practice even when Mondrian can't say
  const timeTop = tops.find((l) => timeHier.has(l.hierarchy) && (l.level.cardinality === 0 || (l.level.cardinality > 1 && l.level.cardinality <= PROMPT_MAX)));
  if (timeTop) promptLevels.push(timeTop);
  for (const l of dims) {
    if (promptLevels.length >= MAX_PROMPTS) break;
    if (l.level.cardinality > 1 && l.level.cardinality <= PROMPT_MAX) promptLevels.push(l);
  }
  const parameters: DashboardParameter[] = [];
  const bindings: WidgetBinding[] = [];
  const prompts = promptLevels.map((l) => {
    const name = uniqueName(slug(l.caption), parameters);
    parameters.push({ name, label: l.caption, type: 'members', defaults: [] });
    bindings.push({ parameter: name, target: { kind: 'olapLevel', level: l.level.uniqueName, hierarchy: l.hierarchy, caption: l.caption } });
    return {
      widget: {
        type: 'prompt' as const,
        title: l.caption,
        showTitle: true,
        prompt: { parameter: name, control: 'dropdown' as const, multi: true, source: { type: 'olap' as const, catalog: meta.catalog, cube: meta.cube, level: l.level.uniqueName, hierarchy: l.hierarchy } },
      },
      w: 3,
      h: 2,
    };
  });
  spread(prompts);

  // KPI tiles over the trend's analysis (its cube and filters), compared with a year earlier where that's known
  const kpiBase = docs[0].key;
  const back = trend && periodsPerYear(trend.level) ? 'yearAgo' : trend ? 'previous' : 'none';
  const kpis = measures.slice(0, KPI_COUNT).map((m) => {
    const kpi: KpiConfig = { measure: m.uniqueName, label: m.caption, compare: back, higherIsBetter: true, thresholds: { good: 0, warn: -10 } };
    if (trend) Object.assign(kpi, { compareLevel: trend.level.uniqueName, sparkline: true });
    return { widget: { type: 'kpi' as const, title: m.caption, showTitle: false, path: kpiBase, kpi, bindings }, w: 12 / Math.min(KPI_COUNT, measures.length), h: 4 };
  });
  const chart = (key: string, w: number) => {
    const d = docs.find((x) => x.key === key);
    return d ? [{ widget: { type: 'analysis' as const, title: d.spec.title, showTitle: true, path: key, bindings }, w, h: 8 }] : [];
  };
  const second = [...chart('by', 6), ...chart('top', 6)];
  if (second.length === 1) second[0].w = 12;
  return {
    title: `${meta.cube} overview`,
    docs,
    parameters,
    widgets: rows([filterBar(prompts), kpis, [...chart('trend', 12), ...chart('total', 12)], second]),
  };
}

// ------------------------------------------------------------------ reporting models

type Col = MetaColumn & { categoryId: string };

const columnsOf = (model: MetaModel): Col[] => model.categories.flatMap((c) => c.columns.map((col) => ({ ...col, categoryId: c.id })));
const isNumber = (c: MetaColumn) => /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(c.dataType);
/** Text worth grouping or filtering by: not codes, addresses, phone numbers or free text. */
const isText = (c: MetaColumn) =>
  /STRING/i.test(c.dataType) && ![c.id, c.name].some((s) => /code|postal|zip|phone|fax|address|comment|description|email|url|contact|number|(^|_)id$/i.test(s));
const isDate = (c: MetaColumn) => /DATE/i.test(c.dataType);
/** Amounts to add up: numbers that sum, not ids or codes. */
const isAmount = (c: MetaColumn) =>
  isNumber(c) &&
  (c.defaultAggregation === 'SUM' || (c.aggregations ?? []).includes('SUM')) &&
  ![c.id, c.name].some((s) => /(id|key|code|number|num|no\.?)$|year|month|qtr|quarter|price|msrp|rate|percent|pct|avg|average|credit/i.test(s.trim()));
/** Amounts in the order a starter shows them: totals, sales, revenue or amounts first. */
const amountsOf = (cols: Col[]) => {
  const all = cols.filter(isAmount);
  const lead = all.filter((c) => /total|sales|revenue|amount|turnover/i.test(c.name));
  return [...lead, ...all.filter((c) => !lead.includes(c))];
};

function reportColumn(c: Col, i: number, aggregation = 'NONE'): ReportColumn {
  return {
    id: `c${i + 1}`,
    column: c.id,
    category: c.categoryId,
    caption: c.name,
    dataType: c.dataType,
    aggregation,
    summary: aggregation === 'SUM' ? 'SUM' : 'NONE',
  };
}

/** How many distinct values a text column has, up to PROMPT_MAX + 1 (one query each, run as the user). */
export async function textCardinality(
  model: MetaModel,
  cols: Col[],
  run: (body: unknown) => Promise<{ rows: unknown[] }>,
  onProgress?: (done: number, of: number) => void,
): Promise<Map<string, number>> {
  const out = new Map<string, number>();
  let done = 0;
  onProgress?.(0, cols.length);
  await Promise.all(
    cols.map(async (c) => {
      const base = newReport(model.domain, model.model, model.name);
      const spec: ReportSpec = { ...base, columns: [reportColumn(c, 0)], options: { ...base.options, distinct: true, rowLimit: PROMPT_MAX + 1 } };
      try {
        out.set(c.id, (await run(queryBody(spec))).rows.length);
      } catch {
        // a column the user can't query is left out of the starter's filters
      }
      onProgress?.(++done, cols.length);
    }),
  );
  return out;
}

/** Names that usually make good filters and breakdowns; such columns are sized up first. */
const LIKELY = /name|type|status|line|categor|class|group|segment|region|territor|country|state|channel|brand|vendor|department/i;
/**
 * The text columns worth sizing up for a model's starter, at most TEXT_CAP of them (one distinct query each, so a wide
 * model doesn't cost a hundred queries): likely filter columns first, in model order.
 */
export const TEXT_CAP = 16;
export const textColumns = (model: MetaModel): Col[] => {
  const texts = columnsOf(model).filter(isText);
  return [...texts.filter((c) => LIKELY.test(c.name)), ...texts.filter((c) => !LIKELY.test(c.name))].slice(0, TEXT_CAP);
};

/** The starter for a reporting model, given how many values its text columns have (see {@link textCardinality}). */
export function modelStarter(model: MetaModel, cardinality: Map<string, number>): StarterPlan {
  const cols = columnsOf(model);
  const amounts = amountsOf(cols).slice(0, 3);
  const texts = cols.filter(isText);
  const date = cols.find(isDate);
  const size = (c: Col) => cardinality.get(c.id) ?? Infinity;
  // filters: the smallest list of each category first (territory, status, product line), then the rest
  const small = texts.filter((c) => size(c) > 1 && size(c) <= PROMPT_MAX).sort((a, b) => size(a) - size(b));
  const seen = new Set<string>();
  const firsts = small.filter((c) => !seen.has(c.categoryId) && seen.add(c.categoryId));
  const few = [...firsts, ...small.filter((c) => !firsts.includes(c))];
  // the top 10: names (customers, products) before other long lists
  const manyAll = texts.filter((c) => (cardinality.get(c.id) ?? 0) > PROMPT_MAX);
  const many = [...manyAll.filter((c) => /name/i.test(c.name)), ...manyAll.filter((c) => !/name/i.test(c.name))];
  const base = () => newReport(model.domain, model.model, model.name);
  const report = (title: string, columns: ReportColumn[], options: Partial<ReportSpec['options']> = {}): ReportSpec => {
    const spec: ReportSpec = { ...base(), title, columns, options: { ...base().options, ...options } };
    return { ...spec, exec: reportExec(spec) };
  };
  const docs: StarterDoc[] = [];
  const summed = (by: Col) => [reportColumn(by, 0), ...amounts.map((a, i) => ({ ...reportColumn(a, i + 1, 'SUM'), ...(i === 0 ? { sort: 'DESC' as const } : {}) }))];

  const byCol = few[0] ?? texts[0];
  if (byCol && amounts.length) docs.push({ key: 'by', ext: 'xtable', spec: report(`${amounts[0].name} by ${byCol.name.toLowerCase()}`, summed(byCol)) });
  // the second breakdown: another category's shortest list (one per category), the longest of those
  const second = firsts.filter((c) => c !== byCol).sort((a, b) => size(b) - size(a))[0] ?? few.find((c) => c !== byCol);
  if (second && amounts.length) docs.push({ key: 'by2', ext: 'xtable', spec: report(`${amounts[0].name} by ${second.name.toLowerCase()}`, summed(second)) });
  const topCol = many[0];
  if (topCol && amounts.length) docs.push({ key: 'top', ext: 'xtable', spec: report(`Top 10 ${plural(topCol.name.replace(/\s*name$/i, ''))} by ${amounts[0].name.toLowerCase()}`, summed(topCol), { rowLimit: 10, showGrandTotal: false }) });
  // the detail list: the date first (newest first), then text columns, then amounts
  const detail = [...(date ? [date] : []), ...(topCol ? [topCol] : []), ...few.slice(0, 3), ...amounts].slice(0, 8);
  if (detail.length) {
    docs.push({
      key: 'detail',
      ext: 'xtable',
      spec: report(date ? `Latest ${model.name}` : model.name, detail.map((c, i) => ({ ...reportColumn(c, i), ...(c === date ? { sort: 'DESC' as const } : {}) })), { distinct: false, rowLimit: 500 }),
    });
  }
  if (!docs.length) throw new Error(t('starter.noColumns'));

  const parameters: DashboardParameter[] = [];
  const bindings: WidgetBinding[] = [];
  const prompts = few.slice(0, MAX_PROMPTS).map((c) => {
    const name = uniqueName(slug(c.name), parameters);
    parameters.push({ name, label: c.name, type: 'members', defaults: [] });
    bindings.push({ parameter: name, target: { kind: 'metaColumn', column: c.id, category: c.categoryId, caption: c.name, dataType: c.dataType } });
    return {
      widget: {
        type: 'prompt' as const,
        title: c.name,
        showTitle: true,
        prompt: { parameter: name, control: 'dropdown' as const, multi: true, source: { type: 'meta' as const, domain: model.domain, model: model.model, column: c.id, category: c.categoryId } },
      },
      w: 3,
      h: 2,
    };
  });
  spread(prompts);
  const table = (key: string, w: number, h = 8) => {
    const d = docs.find((x) => x.key === key);
    return d ? [{ widget: { type: 'report' as const, title: d.spec.title, showTitle: true, path: key, bindings }, w, h }] : [];
  };
  const top = [...table('by', 4), ...table('by2', 4), ...table('top', 4)];
  top.forEach((t) => (t.w = 12 / top.length));
  return { title: `${model.name} overview`, docs, parameters, widgets: rows([filterBar(prompts), top, table('detail', 12, 10)]) };
}

// ------------------------------------------------------------------ onto the dashboard

/** Filters share the top row evenly, so nothing below climbs up beside them. */
function spread(row: { w: number }[]) {
  row.forEach((p) => (p.w = Math.floor(12 / row.length)));
}

function uniqueName(name: string, taken: { name: string }[], also: { name: string }[] = []) {
  let n = name;
  for (let i = 2; [...taken, ...also].some((p) => p.name === n); i++) n = `${name}_${i}`;
  return n;
}

function plural(s: string) {
  const w = s.toLowerCase();
  return /s$/.test(w) ? w : /y$/.test(w) && !/[aeiou]y$/.test(w) ? `${w.slice(0, -1)}ies` : `${w}s`;
}

/**
 * The dashboard with the starter on a page: the current page when it's empty (a new dashboard), else a new page named
 * after the starter. `paths` maps each document key to where it was saved. Parameter names already in the dashboard
 * get a suffix, so the starter's filters don't take over existing ones.
 */
/** A starter document as a widget's inline definition, or its key as a path when there's no such document. */
function inlineDoc(plan: StarterPlan, key: string): Partial<DashboardWidget> {
  const d = plan.docs.find((x) => x.key === key);
  if (!d) return { path: key };
  return { path: undefined, query: d.ext === 'xview' ? { kind: 'analysis', spec: d.spec as AnalysisSpec } : { kind: 'report', spec: d.spec as ReportSpec } };
}

export function applyStarter(spec: DashboardSpec, plan: StarterPlan, paths: Record<string, string>, pageId: string): { spec: DashboardSpec; pageId: string } {
  const rename = new Map<string, string>();
  const params: DashboardParameter[] = [];
  for (const p of plan.parameters) {
    const name = uniqueName(p.name, spec.parameters, params);
    rename.set(p.name, name);
    params.push({ ...p, name });
  }
  const widgets: DashboardWidget[] = plan.widgets.map(({ widget }) => ({
    ...widget,
    id: uid('w'),
    // a starter's documents are kept in the dashboard (CWBA-308) unless they were saved as files
    ...(widget.path ? (paths[widget.path] ? { path: paths[widget.path] } : inlineDoc(plan, widget.path)) : {}),
    ...(widget.bindings ? { bindings: widget.bindings.map((b) => ({ ...b, parameter: rename.get(b.parameter) ?? b.parameter })) } : {}),
    ...(widget.prompt ? { prompt: { ...widget.prompt, parameter: rename.get(widget.prompt.parameter) ?? widget.prompt.parameter } } : {}),
  }));
  // a widget in a container goes into the container's tab, not the page (CWBA-849); tab ids are made fresh
  plan.widgets.forEach(({ in: c }, i) => {
    if (c === undefined || !widgets[c]?.container) return;
    const box = widgets[c];
    const tab = box.container!.tabs[0];
    widgets[c] = { ...box, container: { ...box.container!, tabs: [{ ...tab, layout: [...tab.layout, { i: widgets[i].id, ...plan.widgets[i].at }] }, ...box.container!.tabs.slice(1)] } };
  });
  widgets.forEach((w, i) => {
    if (w.container) widgets[i] = { ...w, container: { ...w.container, tabs: w.container.tabs.map((x) => ({ ...x, id: uid('t') })) } };
  });
  const lg = plan.widgets.flatMap(({ at, in: c }, i) => (c === undefined ? [{ i: widgets[i].id, ...at }] : []));
  const page = spec.pages.find((p) => p.id === pageId);
  const pageUsed = !page || page.layouts.lg.length > 0 || spec.widgets.length > 0;
  const target = pageUsed ? { id: uid('p'), title: plan.title, layouts: { lg } } : { ...page, layouts: { lg } };
  return {
    spec: {
      ...spec,
      ...(spec.widgets.length ? {} : { title: spec.title === 'Untitled dashboard' || spec.title === t('defaults.untitled') ? plan.title : spec.title }),
      widgets: [...spec.widgets, ...widgets],
      parameters: [...spec.parameters, ...params],
      pages: pageUsed ? [...spec.pages, target] : spec.pages.map((p) => (p.id === target.id ? target : p)),
    },
    pageId: target.id,
  };
}
