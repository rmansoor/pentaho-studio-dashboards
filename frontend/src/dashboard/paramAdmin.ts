/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { buildersTexts as t } from '../i18n/builders';
import type { DashboardParameter, DashboardSpec, DashboardWidget, ParamValue } from '@studio/common/lib/types';

/**
 * The Parameters dialog's model (CWBA-198): where each parameter is used, and the edits an author makes to the
 * dashboard's parameter list — label, default, rename, add and remove. All pure: each returns a new spec.
 */

export interface ParamUsage {
  /** Filter controls that set it. */
  setBy: DashboardWidget[];
  /** Widgets filtered by it. */
  listens: DashboardWidget[];
  /** Widgets whose clicks set it. */
  clicks: DashboardWidget[];
  /** Widgets that pass it on: to Pentaho content (CWBA-200) or a linked dashboard (CWBA-155). */
  passes: DashboardWidget[];
  /** Text widgets and titles that show it with {name}. */
  shows: DashboardWidget[];
  /** Parameters whose value lists it narrows. */
  narrows: string[];
  /** It is the dashboard's period. */
  period: boolean;
}

const mentions = (s: string | undefined, name: string) => !!s && s.includes(`{${name}}`);

export function paramUsage(spec: DashboardSpec, name: string): ParamUsage {
  const ws = spec.widgets;
  return {
    setBy: ws.filter((w) => w.type === 'prompt' && w.prompt?.parameter === name),
    listens: ws.filter((w) => (w.bindings ?? []).some((b) => b.parameter === name)),
    clicks: ws.filter((w) => w.linkParameter === name),
    passes: ws.filter((w) => (w.contentParams ?? []).some((m) => m.parameter === name) || !!w.clickOpen?.carry?.includes(name)),
    shows: ws.filter((w) => mentions(w.text, name) || mentions(w.title, name)),
    narrows: spec.parameters.filter((p) => p.dependsOn?.includes(name)).map((p) => p.name),
    period: spec.time?.parameter === name,
  };
}

export const isUnused = (u: ParamUsage) => !u.setBy.length && !u.listens.length && !u.clicks.length && !u.passes.length && !u.shows.length && !u.narrows.length && !u.period;

/** One line on where a parameter is used, for the dialog. */
export function usageText(u: ParamUsage): string {
  const titles = (ws: DashboardWidget[]) => ws.map((w) => t('params.usage.quoted', { title: w.title })).join(', ');
  const parts = [
    u.period && t('params.usage.period'),
    u.setBy.length && t('params.usage.setBy', { titles: titles(u.setBy) }),
    u.clicks.length && t('params.usage.clicks', { titles: titles(u.clicks) }),
    u.listens.length && t('params.usage.listens', { titles: titles(u.listens) }),
    u.passes.length && t('params.usage.passes', { titles: titles(u.passes) }),
    u.shows.length && t('params.usage.shows', { titles: titles(u.shows) }),
    u.narrows.length && t('params.usage.narrows', { names: u.narrows.join(', ') }),
  ].filter(Boolean);
  return parts.length ? parts.join(t('params.usage.separator')) : t('params.usage.notUsed');
}

const NAME = /^[A-Za-z_][\w-]{0,63}$/;

/** Why a parameter can't take this name, or null when it can. */
export function nameProblem(spec: DashboardSpec, name: string, current?: string): string | null {
  if (!NAME.test(name)) return t('params.badName');
  if (spec.parameters.some((p) => p.name !== current && p.name.toLowerCase() === name.toLowerCase())) return t('params.taken');
  return null;
}

/** A rename's problem: what-if values are named inside analyses' formulas, which the dashboard can't rewrite. */
export function renameProblem(spec: DashboardSpec, from: string, to: string): string | null {
  const p = spec.parameters.find((x) => x.name === from);
  if (!p) return t('params.noSuch');
  if (p.type === 'scenario') return t('params.scenarioName');
  return nameProblem(spec, to, from);
}

const swap = (s: string | undefined, from: string, to: string) => (s === undefined ? s : s.split(`{${from}}`).join(`{${to}}`));

/** Renames a parameter everywhere the dashboard names it. Throws when renameProblem would object. */
export function renameParam(spec: DashboardSpec, from: string, to: string): DashboardSpec {
  if (from === to) return spec;
  const problem = renameProblem(spec, from, to);
  if (problem) throw new Error(problem);
  const n = (x: string) => (x === from ? to : x);
  return {
    ...spec,
    parameters: spec.parameters.map((p) => ({ ...p, name: n(p.name), ...(p.dependsOn ? { dependsOn: p.dependsOn.map(n) } : {}) })),
    widgets: spec.widgets.map((w) => {
      const next: DashboardWidget = { ...w, title: swap(w.title, from, to)! };
      if (w.text !== undefined) next.text = swap(w.text, from, to);
      if (w.prompt) next.prompt = { ...w.prompt, parameter: n(w.prompt.parameter) };
      if (w.bindings) next.bindings = w.bindings.map((b) => ({ ...b, parameter: n(b.parameter) }));
      if (w.linkParameter) next.linkParameter = n(w.linkParameter);
      if (w.contentParams) next.contentParams = w.contentParams.map((m) => ({ ...m, parameter: n(m.parameter) }));
      if (w.clickOpen?.carry) next.clickOpen = { ...w.clickOpen, carry: w.clickOpen.carry.map(n) };
      return next;
    }),
    ...(spec.time ? { time: { ...spec.time, parameter: n(spec.time.parameter) } } : {}),
  };
}

export function setParamLabel(spec: DashboardSpec, name: string, label: string): DashboardSpec {
  const clean = label.replace(/\s+/g, ' ').trim().slice(0, 80);
  return patch(spec, name, { label: clean || name });
}

/** The value a viewer starts with; [] means All. */
export const setParamDefaults = (spec: DashboardSpec, name: string, defaults: ParamValue[]): DashboardSpec => patch(spec, name, { defaults: defaults.map((v) => ({ ...v })) });

export function addParam(spec: DashboardSpec, name: string, label?: string): DashboardSpec {
  const problem = nameProblem(spec, name);
  if (problem) throw new Error(problem);
  return { ...spec, parameters: [...spec.parameters, { name, label: label?.trim() || name, type: 'members', defaults: [] }] };
}

/** Removes parameters nothing uses (used ones are kept). */
export function removeParams(spec: DashboardSpec, names: string[]): DashboardSpec {
  const gone = new Set(names.filter((n) => isUnused(paramUsage(spec, n))));
  if (!gone.size) return spec;
  return { ...spec, parameters: spec.parameters.filter((p) => !gone.has(p.name)) };
}

export const unusedParams = (spec: DashboardSpec) => spec.parameters.filter((p) => isUnused(paramUsage(spec, p.name))).map((p) => p.name);

function patch(spec: DashboardSpec, name: string, change: Partial<DashboardParameter>): DashboardSpec {
  return { ...spec, parameters: spec.parameters.map((p) => (p.name === name ? { ...p, ...change } : p)) };
}

/** Same values, in the same order. */
export const sameValues = (a: ParamValue[] = [], b: ParamValue[] = []) => a.length === b.length && a.every((v, i) => v.u === b[i].u);
