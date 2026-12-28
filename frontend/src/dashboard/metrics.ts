/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { ApiError, CONTEXT, getJson, send } from '@studio/common/lib/api';
import type { AnalysisSpec, MeasureField, ModelChartSpec, NumberFormat } from '@studio/common/lib/types';

/**
 * The certified metrics catalog (CWBA-160): governed cube measures shared across dashboards. A widget keeps only the
 * metric's id; the formula (and format, unless the widget sets one) is put in when the widget runs, here and on the
 * server, so changing a metric changes every widget that uses it. Values always come from MDX run as the reader.
 *
 * A metric may instead be on a report model (CWBA-804, `kind: 'model'`): a formula over named, aggregated inputs,
 * worked out on the server per result row. Its inputs are queried as the reader and never come back to the browser.
 */
export interface MetricInputColumn {
  name: string;
  column: string;
  agg: 'SUM' | 'AVERAGE' | 'COUNT' | 'COUNT_DISTINCT' | 'MINIMUM' | 'MAXIMUM';
}

export interface Metric {
  id: string;
  name: string;
  kind?: 'model';
  catalog: string;
  cube: string;
  domain?: string;
  model?: string;
  inputs?: MetricInputColumn[];
  formula: string;
  format?: NumberFormat;
  description: string;
  owner: string;
  state: 'draft' | 'certified';
  certification: { by: string; at: string; note?: string } | null;
  version: number;
  updatedAt: string;
  updatedBy: string;
  canEdit: boolean;
  canDelete: boolean;
  /** After a save: "ok" when the formula ran on the cube, "unverified" when the check ran out of time. */
  check?: 'ok' | 'unverified';
}

export interface MetricList {
  metrics: Metric[];
  canCreate: boolean;
  canCertify: boolean;
}

export interface MetricInput {
  kind?: 'model';
  catalog?: string;
  cube?: string;
  domain?: string;
  model?: string;
  inputs?: MetricInputColumn[];
  name: string;
  formula: string;
  format?: NumberFormat;
  description?: string;
  version?: number;
}

export interface MetricSettings {
  admin: boolean;
  canCertify: boolean;
  certifyRole?: string;
  checkSeconds?: number;
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/metrics`;

async function write<T>(method: 'POST' | 'PUT' | 'DELETE', to: string, body?: unknown): Promise<T> {
  const res = await send(method, to, body === undefined ? { headers: { Accept: 'application/json' } } : { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json', Accept: 'application/json' } });
  const out = (await res.json().catch(() => ({}))) as T & { error?: string };
  if (!res.ok) throw new ApiError(res.status, out.error ?? `${res.status}`);
  return out;
}

const q = (catalog?: string, cube?: string, model?: { domain: string; model: string }) => {
  const p = new URLSearchParams();
  if (catalog) p.set('catalog', catalog);
  if (cube) p.set('cube', cube);
  if (model) {
    p.set('domain', model.domain);
    p.set('model', model.model);
  }
  const s = p.toString();
  return s ? `${url}?${s}` : url;
};

/**
 * Where a metric is used (CWBA-803, CWBA-814): the dashboards and saved analyses using it that the reader can open, from an index the server
 * builds in the background. {@code more} (how many the reader can't open) comes only to certifiers and
 * administrators; {@code indexing} while the first index is being built.
 */
export interface MetricUsage {
  metric: string;
  indexing?: boolean;
  asOf?: number;
  partial?: boolean;
  count?: number;
  dashboards?: { path: string; title: string }[];
  more?: number;
  unchecked?: number;
  /** Saved analyses using it (CWBA-814), under the same rules. */
  analysisCount?: number;
  analyses?: { path: string; title: string }[];
  analysisMore?: number;
  analysisUnchecked?: number;
}

export const metricsApi = {
  usage: (id: string) => getJson<MetricUsage>(`${url}/${encodeURIComponent(id)}/usage`),
  list: (catalog?: string, cube?: string) => getJson<MetricList>(q(catalog, cube)),
  listOnModel: (domain: string, model: string) => getJson<MetricList>(q(undefined, undefined, { domain, model })),
  create: (m: MetricInput) => write<Metric>('POST', url, m),
  update: (id: string, m: MetricInput) => write<Metric>('PUT', `${url}/${encodeURIComponent(id)}`, m),
  certify: (id: string, version: number, note?: string) => write<Metric>('PUT', `${url}/${encodeURIComponent(id)}/certification`, { version, ...(note ? { note } : {}) }),
  uncertify: (id: string, version: number) => write<Metric>('DELETE', `${url}/${encodeURIComponent(id)}/certification?version=${version}`),
  remove: (id: string) => write<{ deleted: string }>('DELETE', `${url}/${encodeURIComponent(id)}`),
  settings: () => getJson<MetricSettings>(`${url}/settings`),
  saveSettings: (s: { certifyRole: string; checkSeconds: number }) => write<MetricSettings>('PUT', `${url}/settings`, s),
};

/** The metrics on one cube the reader can see, or every one when no cube is given. */
export function useMetrics(catalog?: string, cube?: string, enabled = true) {
  return useQuery({ queryKey: ['metrics', catalog ?? '', cube ?? ''], queryFn: () => metricsApi.list(catalog, cube), enabled, staleTime: 60_000, retry: false });
}

/** The metrics on one report model the reader can see (CWBA-804). */
export function useModelMetrics(domain?: string, model?: string, enabled = true) {
  return useQuery({ queryKey: ['metrics', 'model', domain ?? '', model ?? ''], queryFn: () => metricsApi.listOnModel(domain!, model!), enabled: enabled && !!domain && !!model, staleTime: 60_000, retry: false });
}

/** Where a metric is: its cube, or its report model. */
export const metricSource = (m: Pick<Metric, 'kind' | 'catalog' | 'cube' | 'domain' | 'model'>) => (m.kind === 'model' ? `${m.domain} · ${m.model}` : `${m.catalog} · ${m.cube}`);

type ChartMeasure = ModelChartSpec['measures'][number];

/** A model chart's measure that is a metric: the id is what the widget keeps; the server puts in the formula. */
export const chartMetricId = (m: ChartMeasure): string | undefined => (m as ChartMeasure & { metric?: string }).metric || undefined;

/** The metric ids a model chart uses. */
export const chartMetricIds = (c: Pick<ModelChartSpec, 'measures'> | null | undefined): string[] => [...new Set((c?.measures ?? []).flatMap((m) => chartMetricId(m) ?? []))];

/**
 * A model chart measure for a metric (CWBA-804): its column and aggregation only name it (`metric:<id>`, METRIC) so
 * keys stay unique; the server reads the metric from the catalog, never a formula or inputs from the widget.
 */
export function chartMetricMeasure(m: Metric): ChartMeasure {
  return { metric: m.id, column: `metric:${m.id}`, category: '', caption: m.name, dataType: 'NUMERIC', agg: 'METRIC' } as unknown as ChartMeasure;
}

/** The metric ids an analysis uses. */
export const metricIds = (spec: Pick<AnalysisSpec, 'measures'> | null | undefined): string[] => [...new Set((spec?.measures ?? []).flatMap((m) => (m.metric ? [m.metric] : [])))];

export class MetricUnavailable extends Error {
  constructor() {
    super('metric-unavailable');
  }
}

/**
 * The spec with each metric measure's current formula (and format, when the measure has none of its own). A metric
 * that's gone, on another cube or not visible throws {@link MetricUnavailable}: an old copy never runs.
 */
export function resolveMetrics(spec: AnalysisSpec, metrics: readonly Metric[] | undefined): AnalysisSpec {
  if (!metricIds(spec).length) return spec;
  const byId = new Map((metrics ?? []).map((m) => [m.id, m]));
  return {
    ...spec,
    measures: spec.measures.map((m) => {
      if (!m.metric) return m;
      const found = byId.get(m.metric);
      if (!found || found.catalog !== spec.catalog || found.cube !== spec.cube) throw new MetricUnavailable();
      return { ...m, kind: 'calc', expression: found.formula, ...(m.format || !found.format ? {} : { format: found.format }) };
    }),
  };
}

/** What a saved widget keeps of its metric measures: the id, never a copy of the formula. */
export function withoutMetricFormulas(spec: AnalysisSpec): AnalysisSpec {
  if (!metricIds(spec).length) return spec;
  return { ...spec, measures: spec.measures.map((m) => (m.metric ? (({ expression: _, ...rest }) => rest)(m) : m)) };
}

let seq = 0;
/** A measure that uses a metric, for a widget on its cube. */
export function metricMeasure(m: Metric, taken: readonly MeasureField[]): MeasureField {
  const ids = new Set(taken.map((x) => x.id));
  let id = `metric-${m.id}`;
  while (ids.has(id)) id = `metric-${m.id}-${++seq}`;
  return { id, kind: 'calc', metric: m.id, caption: m.name, expression: m.formula, ...(m.format ? { format: m.format } : {}) };
}

/** Certified ones first, then by name. */
export const sortedMetrics = (ms: readonly Metric[]) => [...ms].sort((a, b) => (a.state === b.state ? a.name.localeCompare(b.name) : a.state === 'certified' ? -1 : 1));
