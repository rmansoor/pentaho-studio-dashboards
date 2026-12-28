/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import { buildMdx } from '@studio/common/lib/mdx';
import type { AnalysisSpec, CellSetJson, CubeMeta, DashboardSpec, DashboardWidget, OlapFilter, OlapMember } from '@studio/common/lib/types';
import { toAnalysis, type OlapAnswer } from './assistant';
import { buildersTexts as t } from '../i18n/builders';
import { tableFromCellSet } from './insights';
import { olapFiltersFor, valueText, type ParamState } from './params';

/**
 * Ask this dashboard (CWBA-157), the browser's side. The server proposes steps; this runs each step's queries as the
 * user, with the dashboard's current filters applied, and sends the results back until the answer comes. Each query
 * is kept with its analysis, MDX and result, so the answer can show what it ran and add any query as a widget.
 */

export interface AskQuery {
  id: string;
  query: OlapAnswer;
}
export interface AskResult {
  id: string;
  columns?: string[];
  rows?: (string | number | null)[][];
  truncated?: boolean;
  error?: string;
}
/** A figure an answer cites: a value its query returned, or worked out from such values by op (the server redoes it). */
export interface AskFigure {
  label: string;
  value: string;
  query: string;
  op?: 'value' | 'difference' | 'sum' | 'ratio' | 'percent' | 'percent_change' | 'share' | 'total' | 'max' | 'min';
  of?: string[];
  column?: string | null;
  /** A fall given as a positive amount (difference, percent_change). */
  direction?: 'none' | 'up' | 'down';
}
export interface AskStep {
  action: 'query' | 'answer';
  queries: AskQuery[];
  text: string;
  figures: AskFigure[];
  problem: string | null;
}
/** A query the answer ran, as the panel shows it. */
export interface RanQuery {
  id: string;
  title: string;
  spec?: AnalysisSpec;
  mdx?: string;
  result: AskResult;
}
export interface Answer {
  text: string;
  figures: AskStep['figures'];
  problem: string | null;
  queries: RanQuery[];
}

export interface AskContext {
  title: string;
  widgets: string[];
  filters: string[];
}

export interface AskDeps {
  step: (body: { question: string; context: AskContext; steps: { queries: AskQuery[]; results: AskResult[] }[] }) => Promise<AskStep>;
  members: (level: string) => Promise<OlapMember[]>;
  runMdx: (mdx: string) => Promise<CellSetJson>;
  onStep?: (what: string) => void;
}

export const MAX_ROWS = 50;
export const MAX_COLUMNS = 12;
const MAX_CELL = 80;

/** The widgets that read this cube, and the filters bound to it: what "the dashboard's current filters" means for a query. */
export function cubeFilters(spec: DashboardSpec, widgetIds: string[], params: ParamState): { filters: OlapFilter[]; described: string[]; bindings: NonNullable<DashboardWidget['bindings']> } {
  const ws = spec.widgets.filter((w) => widgetIds.includes(w.id));
  const seen = new Set<string>();
  const bindings = ws.flatMap((w) => w.bindings ?? []).filter((b) => b.target.kind === 'olapLevel' && !seen.has(`${b.parameter}|${(b.target as { level: string }).level}`) && seen.add(`${b.parameter}|${(b.target as { level: string }).level}`));
  const synthetic = { id: 'ask', type: 'analysis', title: '', showTitle: false, bindings } as DashboardWidget;
  const filters = olapFiltersFor(synthetic, params);
  const label = (name: string) => spec.parameters.find((p) => p.name === name)?.label || name;
  const described = [...new Set(bindings.map((b) => b.parameter))].filter((n) => params[n]?.length).map((n) => `${label(n)}: ${valueText(params[n])}`);
  return { filters, described, bindings };
}

/** A query the answer ran, as a saved analysis: without the dashboard's filters (a widget listens to them instead). */
export const asWidgetSpec = (spec: AnalysisSpec): AnalysisSpec => ({ ...spec, filters: spec.filters.filter((f) => !f.id.startsWith('ask-')) });

/** A member's path below its hierarchy ("2004 QTR1" for [Time].[2004].[QTR1]): a label that tells repeated captions apart. */
const pathOf = (u: string) => (u.match(/\[(?:[^\]]|\]\])*\]/g) ?? []).slice(1).map((p) => p.slice(1, -1).replace(/\]\]/g, ']')).join(' ');

/** A cell set as the server takes it: row labels then one column per value series, at most 50 rows and 12 columns. Row labels that repeat (Jan of each year) carry their path. */
export function resultOf(id: string, cs: CellSetJson, measureCaption: (u: string) => string): AskResult {
  const t = tableFromCellSet(cs, measureCaption);
  const series = t.series.slice(0, MAX_COLUMNS - 1);
  const clip = (s: string) => (s.length > MAX_CELL ? s.slice(0, MAX_CELL) : s);
  const columns = [clip(cs.rows.length ? 'Row' : ''), ...series.map((s) => clip(s.name || 'Value'))];
  const labels = new Set(t.labels).size < t.labels.length ? cs.rows.map((r) => r.map((m) => pathOf(m.u) || m.c).join(' · ')) : t.labels;
  const rows = labels.slice(0, MAX_ROWS).map((label, i) => [clip(label), ...series.map((s) => s.values[i])]);
  return { id, columns, rows: rows.length ? rows : [['', ...series.map((s) => s.values[0] ?? null)]], truncated: t.labels.length > MAX_ROWS || t.series.length > series.length };
}

const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

/** Asks the question, running each step's queries, until the answer. */
export async function askDashboard(question: string, meta: CubeMeta, context: AskContext, applied: OlapFilter[], deps: AskDeps): Promise<Answer> {
  const steps: { queries: AskQuery[]; results: AskResult[] }[] = [];
  const ran: RanQuery[] = [];
  const measureCaption = (u: string) => meta.measures.find((m) => m.uniqueName === u)?.caption ?? u;
  for (let i = 0; i <= 4; i++) {
    deps.onStep?.(i ? t('ask.readingResults') : t('ask.thinking'));
    const step = await deps.step({ question, context, steps });
    if (step.action === 'answer') return { text: step.text, figures: step.figures, problem: step.problem, queries: ran };
    const results: AskResult[] = [];
    for (const q of step.queries) {
      deps.onStep?.(t('ask.runningQuery', { title: q.query.title || q.id }));
      try {
        const own = await toAnalysis(q.query, meta, deps.members);
        // the dashboard's filters apply to every query, beside the query's own
        const spec: AnalysisSpec = { ...own, filters: [...own.filters, ...applied.map((f) => ({ ...f, id: `ask-${f.id}` }))] };
        const mdx = buildMdx(spec, meta.cube, depthLookup(meta), meta).mdx;
        const result = resultOf(q.id, await deps.runMdx(mdx), measureCaption);
        results.push(result);
        ran.push({ id: q.id, title: q.query.title || q.id, spec, mdx, result });
      } catch (e) {
        const result = { id: q.id, error: message(e).slice(0, 300) };
        results.push(result);
        ran.push({ id: q.id, title: q.query.title || q.id, result });
      }
    }
    steps.push({ queries: step.queries, results });
  }
  throw new Error(t('ask.tooManySteps'));
}
