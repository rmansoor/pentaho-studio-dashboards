/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { CONTEXT, getJson, isRefusal, postJson, send } from '@studio/common/lib/api';
import { displaySpec, layoutReport, newReport } from '@studio/common/report/reportModel';
import type { AnalysisSpec, CellSetJson, CubeMeta, DashboardWidget, InlineQuery, MetaModel, MetaQueryResult, ReportColumn, ReportFilter, ReportSpec } from '@studio/common/lib/types';
import { cubeStarter } from './starter';
import { withPreview } from './preview';
import { en, buildersTexts as t } from '../i18n/builders';

/**
 * The dashboard builder (CWBA-299): "Chart or table from data…" picks a dataset, model or cube and adds a widget
 * whose definition is kept in the dashboard (`widget.query`) instead of a file. Everything here runs as the signed-in
 * user: the lists are what that user can read, and an inline widget runs through the same endpoints as a file.
 */

// The picker's model is shared with the other Studio tools (CWBA-830): it lives in studio-common now.
export { choiceKey, choiceName, pickerSections } from '@studio/common/lib/dataPicker';
export type { DataChoice, DatasetItem, PickerSections } from '@studio/common/lib/dataPicker';
import { choiceName, datasetsApi, type DataChoice } from '@studio/common/lib/dataPicker';

export interface BuilderSettings {
  onlyCertified: boolean;
  admin: boolean;
}

const SETTINGS = `${CONTEXT}/plugin/studio-dashboards/api/builder/settings`;
const TABLE = `${CONTEXT}/plugin/studio-dashboards/api/builder/table`;
const CHART = `${CONTEXT}/plugin/studio-dashboards/api/builder/chart`;

/** An inline table's rows as the server returns them (CWBA-300): cut at `shown` (its limit within the server's cap). */
export interface TableResult extends MetaQueryResult {
  shown: number;
  cap: number;
}

export const builderApi = {
  /** The datasets this user can read; an empty list when the data-access plugin isn't there or won't answer. */
  datasets: datasetsApi.list,
  /** A sample of the dataset's columns (the first 1,000 rows), for the preview. */
  profile: datasetsApi.profile,
  settings: () => getJson<BuilderSettings>(SETTINGS),
  /**
   * Runs a table built in the dashboard (CWBA-300). The server checks the definition against the model as this user
   * reads it, builds the query itself and caps the rows (500 for a preview, 5,000 for a table).
   */
  table: (body: { query: InlineQuery; filters?: ReportFilter[]; preview?: boolean }, signal?: AbortSignal) => postJson<TableResult>(TABLE, withPreview(body), signal),
  /**
   * Runs one query of a chart or pivot built in the dashboard (CWBA-303). The server checks the definition against
   * the cube as this user reads it, that the MDX reads that cube, and caps the cells (1,000 for a chart, 5,000 for a
   * pivot table).
   */
  chart: (body: { query: InlineQuery; mdx: string }, signal?: AbortSignal) => postJson<CellSetJson>(CHART, withPreview(body), signal),
  saveSettings: async (onlyCertified: boolean) => {
    const res = await send('PUT', SETTINGS, { body: JSON.stringify({ onlyCertified }), headers: { 'Content-Type': 'application/json' } });
    if (!res.ok) throw new Error(((await res.json().catch(() => null)) as { error?: string } | null)?.error ?? t('errors.savingFailed', { status: res.status }));
    return (await res.json()) as BuilderSettings;
  },
};

export function useBuilderSettings() {
  return useQuery({ queryKey: ['builder-settings'], queryFn: builderApi.settings, staleTime: 60_000, retry: false });
}

/** The MDX runner for an inline chart: its queries go through the server's checks and cap (CWBA-303). */
export const inlineChartRunner = (spec: AnalysisSpec) => (_catalog: string, mdx: string, signal?: AbortSignal) => builderApi.chart({ query: { kind: 'analysis', spec }, mdx }, signal);

/** The dashboard's filters on a table: they replace the table's own filter on the same column, as on a saved report. */
export function withDashboardFilters(spec: ReportSpec, extra?: ReportFilter[]): ReportSpec {
  return extra?.length ? { ...spec, filters: spec.filters.filter((f) => !extra.some((x) => x.column === f.column)) } : spec;
}

/** A table built in the dashboard, run through the server (CWBA-300), laid out as a saved report would be. */
export function useInlineTable(spec: ReportSpec | null | undefined, extra?: ReportFilter[], preview = false) {
  const own = useMemo(() => (spec ? withDashboardFilters(spec, extra) : null), [spec, extra]);
  const q = useQuery({
    queryKey: ['inline-table', own, extra ?? [], preview],
    queryFn: ({ signal }) => builderApi.table({ query: { kind: 'report', spec: own! }, filters: extra ?? [], preview }, signal),
    enabled: !!own && own.columns.length > 0,
    placeholderData: keepPreviousData,
    retry: false,
    staleTime: 60_000,
  });
  const lines = useMemo(() => (q.data && own ? layoutReport(displaySpec(own), q.data) : []), [q.data, own]);
  return { data: q.data, lines, loading: q.isFetching, error: q.error as Error | null, refetch: q.refetch, updatedAt: q.dataUpdatedAt };
}

/** How many columns a new table starts with; the table builder (CWBA-300) changes them. */
export const START_COLUMNS = 6;
/** The rows a table asks for; the server's own cap applies on top (CWBA-300). */
export const TABLE_ROWS = 5000;

const isNumber = (dt: string) => /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(dt);

/** A first table on a model: its first columns, text before numbers, numbers summed in the total row. */
export function startingReport(model: MetaModel, title: string): ReportSpec {
  const cols = model.categories.flatMap((c) => c.columns.map((col) => ({ ...col, categoryId: c.id })));
  const ordered = [...cols.filter((c) => !isNumber(c.dataType)), ...cols.filter((c) => isNumber(c.dataType))];
  const picked = [...ordered.filter((c) => !isNumber(c.dataType)).slice(0, START_COLUMNS - 2), ...ordered.filter((c) => isNumber(c.dataType)).slice(0, 2)];
  const columns: ReportColumn[] = (picked.length ? picked : ordered.slice(0, START_COLUMNS)).slice(0, START_COLUMNS).map((c, i) => ({
    id: `c${i + 1}`,
    column: c.id,
    category: c.categoryId,
    caption: c.name,
    dataType: c.dataType,
    aggregation: 'NONE',
    summary: isNumber(c.dataType) ? 'SUM' : 'NONE',
  }));
  const base = newReport(model.domain, model.model, model.name);
  return { ...base, title, columns, options: { ...base.options, distinct: false, rowLimit: TABLE_ROWS, pageSize: 0 } };
}

/** A first chart on a cube: the starter's first chart (a trend or the main breakdown), as the dashboard starter makes it. */
export function startingAnalysis(meta: CubeMeta, title: string): AnalysisSpec {
  const first = cubeStarter(meta).docs.find((d) => d.ext === 'xview');
  if (!first) throw new Error(t('errors.nothingToChart'));
  return { ...(first.spec as AnalysisSpec), title };
}

/** The inline query for a choice, once its model or cube has been read (as the user). */
export function startingQuery(choice: DataChoice, read: { model?: MetaModel; cube?: CubeMeta }): InlineQuery {
  const dataset = choice.kind === 'dataset' ? { dataset: { id: choice.dataset.id, name: choice.dataset.name } } : {};
  const title = choiceName(choice);
  if (read.model) return { kind: 'report', spec: startingReport(read.model, title), ...dataset };
  if (read.cube) return { kind: 'analysis', spec: startingAnalysis(read.cube, title), ...dataset };
  throw new Error(t('errors.dataUnreadable'));
}

/** The widget type an inline query shows as. */
export const widgetTypeOf = (q: InlineQuery): DashboardWidget['type'] => (q.kind === 'report' ? 'report' : 'analysis');

export { inlineOk } from './inline';

/** Whether a widget has data to show: a saved file, or a definition kept in the dashboard. */
export const hasData = (w: Pick<DashboardWidget, 'path' | 'query'>) => !!w.path || !!w.query;

/** An error from reading or running a source that means "this user can't read it". */
// what the plugins answer for a source the user can't read (or that's gone): a 403, from older plugins reporting's 400 "Unknown model", Mondrian's
// INSUFFICIENT_PERMISSION, and plain 401/403/404s
export const isNoAccess = (e: unknown) =>
  isRefusal(e) || /\b(401|403|404)\b|forbidden|not authori[sz]ed|access denied|no access|not found|don.t have access|unknown (model|domain|cube|catalog)|insufficient_?permission/i.test(e instanceof Error ? e.message : String(e ?? ''));
/** The general sentence, in English (noAccessText gives it in the user's language). */
export const NO_ACCESS = en.errors.noAccess;
/** What to say then: the server's sentence, which names the data model and who can help (CWBA-472), or the general one. */
export const noAccessText = (e: unknown) => (isRefusal(e) ? e.message : t('errors.noAccess'));
