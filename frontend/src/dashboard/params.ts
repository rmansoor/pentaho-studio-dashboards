import type { DashboardSpec, DashboardWidget, OlapFilter, ParamValue, ReportFilter, WidgetBinding } from '@studio/common/lib/types';

export type ParamState = Record<string, ParamValue[]>;

export function initialParams(spec: DashboardSpec): ParamState {
  return Object.fromEntries(spec.parameters.map((p) => [p.name, p.defaults ?? []]));
}

/**
 * OLAP filters for one widget from the current parameter values.
 * A value whose unique name belongs to the bound hierarchy is matched by unique name;
 * anything else (a value picked from a report column, a static list) is matched by caption.
 */
export function olapFiltersFor(w: DashboardWidget, params: ParamState): OlapFilter[] {
  const out: OlapFilter[] = [];
  for (const b of w.bindings ?? []) {
    if (b.target.kind !== 'olapLevel') continue;
    const vals = params[b.parameter] ?? [];
    if (!vals.length) continue;
    const target = b.target;
    const same = vals.every((v) => v.u && v.u.startsWith(target.hierarchy.replace(/\]$/, '')));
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
    out.push({ id: `p-${b.parameter}`, column: b.target.column, category: b.target.category, caption: b.target.caption, dataType: b.target.dataType, op: 'IN', values: vals.map((v) => v.c) });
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
  return text.replace(/\{([\w-]+)\}/g, (_, n: string) => (params[n]?.length ? params[n].map((v) => v.c).join(', ') : 'All'));
}
