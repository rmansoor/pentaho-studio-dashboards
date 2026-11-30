import type { DashboardParamType, DashboardSpec, DashboardWidget, OlapFilter, ParamValue, ReportFilter, WidgetBinding } from '@studio/common/lib/types';

import { isMemberName } from './cascade';
import { olapDateFilter, rangeFilter, resolveValues } from './dates';

export type ParamState = Record<string, ParamValue[]>;

export function initialParams(spec: DashboardSpec): ParamState {
  return Object.fromEntries(spec.parameters.map((p) => [p.name, p.defaults ?? []]));
}

/**
 * OLAP filters for one widget from the current parameter values.
 * A value whose unique name belongs to the bound hierarchy is matched by unique name;
 * anything else (a value picked from a report column, a static list) is matched by caption.
 */
export interface TimeLevel {
  dateFormat?: string;
  exists?: (uniqueName: string) => boolean;
}

export function olapFiltersFor(w: DashboardWidget, params: ParamState, timeLevel: (level: string) => TimeLevel = () => ({})): OlapFilter[] {
  const out: OlapFilter[] = [];
  for (const b of w.bindings ?? []) {
    if (b.target.kind !== 'olapLevel') continue;
    const vals = params[b.parameter] ?? [];
    if (!vals.length) continue;
    const target = b.target;
    // dates and periods filter time levels; numbers (and dates on a level without a date format) can't filter members
    if (resolveValues(vals)) {
      const t = timeLevel(target.level);
      const f = olapDateFilter(target, b.parameter, vals, t.dateFormat, undefined, t.exists);
      if (f) out.push(f);
      continue;
    }
    // member names go into MDX as written, so only well-formed names of this hierarchy are used as members;
    // anything else is matched by caption (an escaped MDX string)
    const same = vals.every((v) => isMemberName(v.u) && v.u.startsWith(target.hierarchy.replace(/\]$/, '')));
    out.push(
      same
        ? { id: `p-${b.parameter}`, kind: 'members', mode: 'include', level: target.level, hierarchy: target.hierarchy, caption: target.caption, members: vals }
        : { id: `p-${b.parameter}`, kind: 'captions', mode: 'include', level: target.level, hierarchy: target.hierarchy, caption: target.caption, captions: vals.map((v) => v.c) },
    );
  }
  return out;
}

export function reportFiltersFor(w: DashboardWidget, params: ParamState): ReportFilter[] {
  const out: ReportFilter[] = [];
  for (const b of w.bindings ?? []) {
    if (b.target.kind !== 'metaColumn') continue;
    const vals = params[b.parameter] ?? [];
    if (!vals.length) continue;
    const base = { id: `p-${b.parameter}`, column: b.target.column, category: b.target.category, caption: b.target.caption, dataType: b.target.dataType };
    const r = resolveValues(vals);
    if (r) {
      const f = rangeFilter(r);
      if (f) out.push({ ...base, ...f });
      continue;
    }
    out.push({ ...base, op: 'IN', values: vals.map((v) => v.c) });
  }
  return out;
}

export function boundParams(w: DashboardWidget): string[] {
  return (w.bindings ?? []).map((b: WidgetBinding) => b.parameter);
}

export function ensureParam(spec: DashboardSpec, name: string): DashboardSpec {
  if (!name || spec.parameters.some((p) => p.name === name)) return spec;
  return { ...spec, parameters: [...spec.parameters, { name, label: name, type: 'members', defaults: [] }] };
}

/** Text widgets may show parameter values with {name}. */
export function interpolate(text: string, params: ParamState): string {
  return text.replace(/\{([\w-]+)\}/g, (_, n: string) => (params[n]?.length ? valueText(params[n]) : 'All'));
}

/** How a parameter's value reads in text and chips: a range as "from – to", members joined by commas. */
export function valueText(vals: ParamValue[]): string {
  const r = resolveValues(vals);
  if (r && !(r.kind === 'dates' && r.relative) && vals.length === 2) {
    if (r.from === null) return `until ${vals[1].c}`;
    if (r.to === null) return `from ${vals[0].c}`;
    return `${vals[0].c} – ${vals[1].c}`;
  }
  return vals.map((v) => v.c).join(', ');
}

/** Sets a parameter's type (from the control of the filter that sets it), resetting defaults that no longer fit. */
export function setParamType(spec: DashboardSpec, name: string, type: DashboardParamType): DashboardSpec {
  const p = spec.parameters.find((x) => x.name === name);
  if (!p || p.type === type) return spec;
  return { ...spec, parameters: spec.parameters.map((x) => (x.name === name ? { ...x, type, defaults: [] } : x)) };
}

/** Time levels a widget filters with date or period parameters (their members are needed to build the filter). */
export function dateBoundLevels(w: DashboardWidget, params: ParamState): string[] {
  return [...new Set((w.bindings ?? []).filter((b) => b.target.kind === 'olapLevel' && resolveValues(params[b.parameter] ?? [])?.kind === 'dates').map((b) => (b.target as { level: string }).level))];
}
