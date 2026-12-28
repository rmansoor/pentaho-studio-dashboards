/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { currentLocale } from '@studio/common/lib/i18n';
import { mdxNumber, scenarioRefs, withScenarioRefs } from '@studio/common/lib/mdx';
import type { AnalysisSpec, DashboardSpec, ParamValue } from '@studio/common/lib/types';
import { normalizeRange, numberValue } from './dates';

/**
 * What-if parameters (CWBA-148). A scenario slider sets one number; a calculated measure in an analysis uses it as
 * `Param("price_change", 0)`, so "Projected sales" can be `[Measures].[Sales] * (1 + Param("price_change", 0) / 100)`.
 * In the dashboard the slider's value goes into the formula; in a scheduled PDF the formula carries a marker the
 * server fills with the schedule's number (never anything else).
 */

/** The number a parameter holds (`n:5`), or null. */
export function scenarioNumber(v: ParamValue[] | undefined): number | null {
  const m = v?.length === 1 ? /^n:(-?\d+(?:\.\d+)?)$/.exec(v[0].u) : null;
  return m ? Number(m[1]) : null;
}

/** The slider that sets a what-if parameter: its bounds and step, or null when no scenario slider sets it. */
export function scenarioRange(spec: Pick<DashboardSpec, 'widgets'>, name: string): { min: number; max: number; step: number } | null {
  const p = spec.widgets.find((w) => w.prompt?.parameter === name && w.prompt.control === 'scenario')?.prompt;
  return p ? normalizeRange(p.range) : null;
}

/** A what-if value kept within its slider's bounds. */
export function clampScenario(n: number, range: { min: number; max: number } | null): number {
  return range ? Math.min(range.max, Math.max(range.min, n)) : n;
}

/** The parameters with every unset what-if parameter at its default, so clearing a slider goes back to it. */
export function withScenarioDefaults<T extends Record<string, ParamValue[]>>(params: T, spec: Pick<DashboardSpec, 'parameters'>): T {
  let out = params;
  for (const p of spec.parameters) {
    if (p.type !== 'scenario' || (params[p.name]?.length ?? 0) > 0 || !p.defaults?.length) continue;
    out = { ...out, [p.name]: p.defaults };
  }
  return out;
}

/** Whether any calculated measure of the analysis uses a what-if parameter. */
export const usesScenario = (spec: AnalysisSpec | undefined) => !!spec?.measures.some((m) => m.kind === 'calc' && scenarioRefs(m.expression).length > 0);

/** The value each what-if parameter the analysis uses has now ("price_change=5;churn=-2"): what its query depends on. */
export function scenarioKey(spec: AnalysisSpec | undefined, params: Record<string, ParamValue[]>): string {
  if (!usesScenario(spec)) return '';
  const names = new Set(spec!.measures.flatMap((m) => (m.kind === 'calc' ? scenarioRefs(m.expression).map((r) => r.name) : [])));
  return [...names].map((n) => `${n}=${scenarioNumber(params[n]) ?? ''}`).join(';');
}

function mapFormulas(spec: AnalysisSpec, value: (name: string, fallback: number) => string): AnalysisSpec {
  if (!usesScenario(spec)) return spec;
  return { ...spec, measures: spec.measures.map((m) => (m.kind === 'calc' && m.expression ? { ...m, expression: withScenarioRefs(m.expression, value) } : m)) };
}

/** The analysis with the dashboard's what-if values in its formulas; a parameter without a number keeps the fallback. */
export function withScenario(spec: AnalysisSpec, params: Record<string, ParamValue[]>): AnalysisSpec {
  return mapFormulas(spec, (name, fallback) => mdxNumber(scenarioNumber(params[name]) ?? fallback));
}

/** A what-if parameter as the server's snapshot describes it: a number, its default and bounds. */
export interface ScenarioExecParam {
  name: string;
  label: string;
  type: 'number';
  values: ParamValue[];
  min?: number;
  max?: number;
}

/**
 * The analysis for a scheduled run: each reference to a dashboard what-if parameter becomes a marker holding its
 * default, which the server replaces with the schedule's number, plus the parameters' descriptions.
 */
export function scenarioExec(file: AnalysisSpec, spec: Pick<DashboardSpec, 'parameters' | 'widgets'>): { spec: AnalysisSpec; params: ScenarioExecParam[] } {
  const params: ScenarioExecParam[] = [];
  const out = mapFormulas(file, (name, fallback) => {
    const p = spec.parameters.find((x) => x.name === name && x.type === 'scenario');
    if (!p) return mdxNumber(fallback);
    const range = scenarioRange(spec, name);
    const value = clampScenario(scenarioNumber(p.defaults) ?? fallback, range);
    if (!params.some((x) => x.name === name)) params.push({ name, label: p.label || name, type: 'number', values: [numberValue(value)], ...(range ? { min: range.min, max: range.max } : {}) });
    return `/*@p:${name}*/${mdxNumber(value)}/*@/p*/`;
  });
  return { spec: out, params };
}

/** "+5", "-2.5", "0": a what-if value as the slider and filter bar show it. */
export const scenarioText = (n: number) => new Intl.NumberFormat(currentLocale(), { signDisplay: 'exceptZero' }).format(n);
