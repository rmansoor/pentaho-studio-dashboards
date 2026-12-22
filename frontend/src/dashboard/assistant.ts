import { analysisExec } from '@studio/common/analyzer/exec';
import { newSpec } from '@studio/common/analyzer/fields';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import { ApiError, getJson, pluginApi, postJson, send } from '@studio/common/lib/api';
import { buildMdx } from '@studio/common/lib/mdx';
import { newReport, queryBody, reportExec } from '@studio/common/report/reportModel';
import { buildersTexts as t } from '../i18n/builders';
import type { AnalysisSpec, ChartType, CubeMeta, MetaModel, MetaOp, OlapFilter, OlapMember, ReportSpec } from '@studio/common/lib/types';

/**
 * The natural-language widget builder (CWBA-151). The server asks a language model, with the source's metadata only,
 * for a small widget description held to a schema of the source's own names; here that description becomes an
 * analysis or report, which is run as the user to check it. A failing query goes back to the model once with its
 * error, then the error is shown.
 */

export interface AssistantStatus {
  /** Users can ask for widgets. */
  enabled: boolean;
  /** Insights may be worded by the assistant (CWBA-153): sends aggregated values, so it has its own switch. */
  insights?: boolean;
  /** Administrators only: that switch as set. */
  insightsSendData?: boolean;
  /** Viewers may ask dashboards questions (CWBA-157). */
  ask?: boolean;
  /** Administrators: the switch behind `ask` (it sends query results to the service). */
  askSendsData?: boolean;
  /** Administrators only: the switch, the service and model, whether the service's key (and each service's) is saved. */
  on?: boolean;
  provider?: Provider;
  model?: string;
  hasKey?: boolean;
  keys?: Record<Provider, boolean>;
}

/** The language-model services the assistant can use. */
export type Provider = 'anthropic' | 'openai';
export const PROVIDERS: Record<Provider, { label: string; defaultModel: string }> = {
  anthropic: { label: 'Anthropic (Claude)', defaultModel: 'claude-opus-5-5' },
  // OpenAI has no default here: the administrator names the model their account uses.
  openai: { label: 'OpenAI', defaultModel: '' },
};

/** The models a key can use (CWBA-207), while they load and when they can't be had. */
export interface ModelList {
  models?: string[];
  loading?: boolean;
  error?: string;
}

const base = () => `${pluginApi('dashboard')}/assistant`;

export const assistantApi = {
  status: () => getJson<AssistantStatus>(`${base()}/status`),
  async save(settings: { enabled: boolean; provider: Provider; model: string; insightsSendData: boolean; askSendsData?: boolean; apiKey?: string; clearKey?: boolean }): Promise<AssistantStatus> {
    const res = await send('PUT', `${base()}/settings`, { body: JSON.stringify(settings), headers: { 'Content-Type': 'application/json', Accept: 'application/json' } });
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(res.status, (json as { error?: string }).error ?? `${res.status} ${res.statusText}`);
    return json as AssistantStatus;
  },
  /** Administrators: the models the entered key, or else the saved one, can use. */
  models: async (provider: Provider, apiKey: string) =>
    (await postJson<{ models: string[] }>(`${base()}/models`, { provider, ...(apiKey ? { apiKey } : {}) })).models,
  /** The server describes `source` itself, as the user: the browser never says what the model sees. */
  widget: (body: { request: string; source: SourceRef; previous?: unknown; error?: string }, signal?: AbortSignal) =>
    postJson<{ answer: Answer }>(`${base()}/widget`, body, signal),
  /**
   * Narrative insights (CWBA-153): the computed facts worded by the model. The server checks they are facts, rebuilds
   * the template from them and checks the wording's numbers; `worded: false` means the template came back.
   */
  insight: (body: { measure: string; unit: string | null; facts: unknown[] }) => postJson<{ text: string; worded: boolean }>(`${base()}/insight`, body),
  /** Ask this dashboard (CWBA-157): the next step for a question, given the steps so far and their results. */
  ask: (body: { question: string; source: { kind: 'olap'; catalog: string; cube: string }; context: unknown; steps: unknown[] }) =>
    postJson<{ step: import('./askDashboard').AskStep }>(`${base()}/ask`, body),
};

// ------------------------------------------------------------------ the source

/** The cube or reporting model a widget is built from; the server reads its names and captions, as the user. */
export type SourceRef = { kind: 'olap'; catalog: string; cube: string } | { kind: 'meta'; domain: string; model: string };

// ------------------------------------------------------------------ what it answers

export interface OlapAnswer {
  title: string;
  problem: string | null;
  chart: ChartType;
  rows: string[];
  columns: string[];
  measures: string[];
  filters: { level: string; members: string[]; exclude: boolean }[];
  latest: { level: string; count: number } | null;
  top: { level: string; count: number; measure: string; bottom: boolean } | null;
}
export interface MetaAnswer {
  title: string;
  problem: string | null;
  columns: { column: string; aggregation: string }[];
  groups: string[];
  filters: { column: string; op: MetaOp; values: string[] }[];
  sort: { column: string; descending: boolean } | null;
  limit: number | null;
}
export type Answer = OlapAnswer | MetaAnswer;

/** An answer that can't be used as it is; the message goes back to the model for one retry. */
export class AnswerError extends Error {}

const norm = (s: string) => s.trim().toLowerCase();

/**
 * The analysis an answer describes. Members are named the way people say them ("EMEA", "classic cars"), so they're
 * looked up among the level's members; a name that isn't there is an error the model gets to fix.
 */
export async function toAnalysis(a: OlapAnswer, meta: CubeMeta, membersOf: (level: string) => Promise<OlapMember[]>): Promise<AnalysisSpec> {
  const info = new Map(meta.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels.map((l) => [l.uniqueName, { hierarchy: h.uniqueName, caption: l.caption }] as const))));
  const field = (u: string) => {
    const l = info.get(u);
    if (!l) throw new AnswerError(`The cube has no level ${u}.`);
    return { level: u, hierarchy: l.hierarchy, caption: l.caption };
  };
  const rows = a.rows.map(field);
  const columns = a.columns.map(field);
  for (const r of rows) if (columns.some((c) => c.hierarchy === r.hierarchy)) throw new AnswerError(`${r.caption} and a level of the same hierarchy are on both rows and columns; put them on one axis.`);
  if (!a.measures.length) throw new AnswerError('Pick at least one measure.');
  const measureCaption = (u: string) => meta.measures.find((m) => m.uniqueName === u)?.caption ?? u;
  const filters: OlapFilter[] = [];
  for (const [i, f] of a.filters.entries()) {
    if (!f.members.length) continue;
    const lv = field(f.level);
    const all = await membersOf(f.level);
    const picked = f.members.map((name) => {
      const hit = all.find((m) => norm(m.c) === norm(name)) ?? all.filter((m) => norm(m.c).startsWith(norm(name))).at(0);
      if (!hit) throw new AnswerError(`No member named "${name}" on ${lv.caption}. Its members include: ${all.slice(0, 25).map((m) => m.c).join(', ')}.`);
      return { u: hit.u, c: hit.c };
    });
    filters.push({ id: `a-f${i}`, kind: 'members', mode: f.exclude ? 'exclude' : 'include', ...lv, members: picked });
  }
  if (a.latest) {
    const lv = field(a.latest.level);
    filters.push({ id: 'a-latest', kind: 'lastN', ...lv, from: 'last', count: Math.max(1, Math.min(1000, Math.round(a.latest.count))), measure: a.measures[0] });
  }
  if (a.top) {
    const lv = field(a.top.level);
    filters.push({ id: 'a-top', kind: 'topN', ...lv, mode: a.top.bottom ? 'bottom' : 'top', count: Math.max(1, Math.min(1000, Math.round(a.top.count))), measure: a.top.measure });
  }
  const spec = newSpec(meta.catalog, meta.cube, a.title);
  return {
    ...spec,
    title: a.title.trim() || spec.title,
    rows,
    columns,
    measures: a.measures.map((u, i) => ({ id: `m${i + 1}`, kind: 'base' as const, base: u, caption: measureCaption(u) })),
    filters,
    view: a.chart,
  };
}

/** The report an answer describes. */
export function toReport(a: MetaAnswer, model: MetaModel): ReportSpec {
  const cols = new Map<string, { col: MetaModel['categories'][number]['columns'][number]; category: string }>(model.categories.flatMap((c) => c.columns.map((col) => [`${c.id}|${col.id}`, { col, category: c.id }] as [string, { col: typeof col; category: string }])));
  const pick = (key: string) => {
    const hit = cols.get(key);
    if (!hit) throw new AnswerError(`The model has no column ${key}.`);
    return { column: hit.col.id, category: hit.category, caption: hit.col.name, dataType: hit.col.dataType };
  };
  if (!a.columns.length) throw new AnswerError('Pick at least one column.');
  if (a.sort && !a.columns.some((c) => c.column === a.sort!.column)) throw new AnswerError('Sort on one of the report’s columns.');
  const spec = newReport(model.domain, model.model, model.name);
  return {
    ...spec,
    title: a.title.trim() || spec.title,
    columns: a.columns.map((c, i) => ({
      id: `c${i + 1}`,
      ...pick(c.column),
      aggregation: c.aggregation,
      summary: c.aggregation === 'SUM' || c.aggregation === 'COUNT' ? ('SUM' as const) : ('NONE' as const),
      ...(a.sort?.column === c.column ? { sort: a.sort.descending ? ('DESC' as const) : ('ASC' as const) } : {}),
    })),
    groups: a.groups.map((g, i) => ({ id: `g${i + 1}`, ...pick(g), sort: 'ASC' as const, showSummary: true })),
    filters: a.filters.map((f, i) => ({ id: `f${i + 1}`, ...pick(f.column), op: f.op, values: f.values })),
    options: { ...spec.options, rowLimit: a.limit && a.limit > 0 ? Math.min(a.limit, 100000) : spec.options.rowLimit },
  };
}

// ------------------------------------------------------------------ the loop

export type Built = { kind: 'analysis'; spec: AnalysisSpec; problem: string | null; rows: number } | { kind: 'report'; spec: ReportSpec; problem: string | null; rows: number };

export interface BuildDeps {
  ask: (body: { request: string; previous?: unknown; error?: string }) => Promise<Answer>;
  members: (level: string) => Promise<OlapMember[]>;
  runMdx: (mdx: string) => Promise<{ rows: unknown[] }>;
  runReport: (body: unknown) => Promise<{ rows: unknown[] }>;
  onStep?: (step: string) => void;
}

const message = (e: unknown) => (e instanceof Error ? e.message : String(e));

/**
 * Asks for a widget, builds it and runs its query as the user. When building or the query fails, the model gets
 * the error and one more try; a second failure is thrown with the error, for the user to see.
 */
export async function buildWidget(request: string, source: { kind: 'olap'; meta: CubeMeta } | { kind: 'meta'; model: MetaModel }, deps: BuildDeps): Promise<Built> {
  let previous: Answer | undefined;
  let error: string | undefined;
  for (let attempt = 0; attempt < 2; attempt++) {
    deps.onStep?.(attempt ? t('assistant.fixing') : t('assistant.asking'));
    const answer = await deps.ask({ request, ...(previous ? { previous, error } : {}) });
    try {
      deps.onStep?.(t('assistant.runningQuery'));
      if (source.kind === 'olap') {
        const spec = await toAnalysis(answer as OlapAnswer, source.meta, deps.members);
        const res = await deps.runMdx(buildMdx(spec, source.meta.cube, depthLookup(source.meta), source.meta).mdx);
        return { kind: 'analysis', spec: { ...spec, exec: analysisExec(spec, source.meta) }, problem: answer.problem, rows: res.rows.length };
      }
      const spec = toReport(answer as MetaAnswer, source.model);
      const res = await deps.runReport(queryBody(spec));
      return { kind: 'report', spec: { ...spec, exec: reportExec(spec) }, problem: answer.problem, rows: res.rows.length };
    } catch (e) {
      previous = answer;
      error = message(e);
      if (attempt === 1) throw new Error(t('assistant.notBuilt', { error }));
    }
  }
  throw new Error(t('assistant.notBuiltShort'));
}

/** A file name for the widget's saved document, from its title. */
export const fileStem = (title: string) => title.replace(/[\\/:*?"<>|\t\n]+/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 80) || t('assistant.fileStem');
