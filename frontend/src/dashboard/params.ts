/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { formatValue } from '@studio/common/lib/format';
import type { BindingTarget, DashboardParamType, DashboardSpec, DashboardWidget, OlapFilter, OlapMember, ParamValue, ReportColumn, ReportFilter, WidgetBinding } from '@studio/common/lib/types';

import { isMemberName } from './cascade';
import { buildersTexts as t } from '../i18n/builders';
import { dateValue, numberValue, olapDateFilter, rangeFilter, resolveValues } from './dates';

export type ParamState = Record<string, ParamValue[]>;

export function initialParams(spec: DashboardSpec): ParamState {
  return Object.fromEntries(spec.parameters.map((p) => [p.name, p.defaults ?? []]));
}

/**
 * What a click publishes (CWBA-141). A report cell publishes its typed value: a number as `n:<number>`, a date as
 * `d:<yyyy-mm-dd>`, text as itself, with the cell's formatted text as the caption. So a clicked number or date
 * filters other widgets by value, not by how this report happens to format it.
 */
export function clickValue(col: Pick<ReportColumn, 'dataType' | 'format'>, v: unknown): ParamValue | null {
  if (v === null || v === undefined || v === '') return null;
  const caption = formatValue(v, col.dataType, col.format) || String(v);
  if (typeof v === 'number' && Number.isFinite(v)) return { ...numberValue(v), c: caption };
  if (col.dataType === 'DATE' || col.dataType === 'DATETIME' || col.dataType === 'TIMESTAMP') {
    const m = /^(\d{4}-\d{2}-\d{2})/.exec(String(v));
    if (m) return { ...dateValue(m[1]), c: caption };
  }
  return { u: String(v), c: caption };
}

/** A clicked cube member, with its key when the server sends one. */
export function memberValue(m: Pick<OlapMember, 'u' | 'c' | 'key'>): ParamValue {
  return m.key === undefined || m.key === null ? { u: m.u, c: m.c } : { u: m.u, c: m.c, key: m.key };
}

/** The member of `level` whose key is `key`: Mondrian's key form, e.g. [Time].[Years].&[2004]. */
export const keyMemberName = (level: string, key: string) => `${level}.&[${key.replace(/\]/g, ']]')}]`;

/** The key written in a key-form member name ([Time].[Years].&[2004] gives 2004), or null. */
export function keyOf(uniqueName: string): string | null {
  const m = /\.&\[((?:[^\]]|\]\])*)\]$/.exec(uniqueName);
  return m ? m[1].replace(/\]\]/g, ']') : null;
}

/**
 * OLAP filters for one widget from the current parameter values.
 * A value whose unique name belongs to the bound hierarchy is matched by unique name. A date filters the periods
 * it falls in; a single number is matched by its plain digits (or as a member key). Anything else (a value from a
 * report column, a static list, another hierarchy's member) is matched by caption, or by key when the binding says
 * `match: 'key'` and the values carry one.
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
    const base = { id: `p-${b.parameter}`, mode: 'include' as const, level: target.level, hierarchy: target.hierarchy, caption: target.caption };
    const members = (ms: ParamValue[]): OlapFilter => ({ ...base, kind: 'members', members: ms });
    const captions = (cs: string[]): OlapFilter => ({ ...base, kind: 'captions', captions: cs });
    const r = resolveValues(vals);
    if (r?.kind === 'numbers') {
      // one number (a clicked cell): the member whose caption is its plain digits, or whose key it is;
      // a number range can't pick members
      if (r.from !== null && r.from === r.to && vals.length === 1) {
        const n = String(r.from);
        out.push(b.match === 'key' ? members([{ u: keyMemberName(target.level, n), c: n }]) : captions([n]));
      }
      continue;
    }
    // dates and periods filter time levels (not levels without a date format)
    if (r) {
      const t = timeLevel(target.level);
      const f = olapDateFilter(target, b.parameter, vals, t.dateFormat, undefined, t.exists);
      if (f) out.push(f);
      continue;
    }
    // member names go into MDX as written, so only well-formed names of this hierarchy are used as members
    const same = vals.every((v) => isMemberName(v.u) && v.u.startsWith(target.hierarchy.replace(/\]$/, '')));
    if (same) {
      out.push(members(vals));
      continue;
    }
    // by key: a member's own key, or a report value taken as the key; a key-form name is built here, so it's safe
    if (b.match === 'key') {
      const keys = vals.map((v) => v.key ?? (isMemberName(v.u) ? null : v.u));
      if (keys.every((k): k is string => k !== null)) {
        out.push(members(keys.map((k, i) => ({ u: keyMemberName(target.level, k), c: vals[i].c }))));
        continue;
      }
    }
    // anything else by caption (an escaped MDX string)
    out.push(captions(vals.map((v) => v.c)));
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
    // cube members reach a report column by key when the binding says so and every member has one; else by caption
    const keys = b.match === 'key' ? vals.map((v) => v.key ?? (isMemberName(v.u) ? keyOf(v.u) : v.u)) : null;
    out.push({ ...base, op: 'IN', values: keys && keys.every((k): k is string => k !== null) ? keys : vals.map((v) => v.c) });
  }
  return out;
}

/** Where a parameter's values come from: cube members, report values, or a fixed list. */
type SourceKind = 'olap' | 'meta' | 'static';
function sourcesOf(spec: DashboardSpec, param: string): { kind: SourceKind; title: string }[] {
  const out: { kind: SourceKind; title: string }[] = [];
  for (const w of spec.widgets) {
    const title = w.title || w.type;
    if (w.linkParameter === param && (w.type === 'analysis' || w.type === 'kpi')) out.push({ kind: 'olap', title });
    if (w.linkParameter === param && w.type === 'report') out.push({ kind: 'meta', title });
    if (w.prompt?.parameter === param && w.prompt.source) out.push({ kind: w.prompt.source.type === 'olap' ? 'olap' : w.prompt.source.type === 'meta' ? 'meta' : 'static', title });
  }
  return out;
}

/**
 * Warnings for a widget's bindings (CWBA-141): a cube level fed by report values, or a report column fed by cube
 * members, is matched by caption unless the binding matches by key; say so, so a silent mismatch can be fixed.
 */
export function bindingWarnings(spec: DashboardSpec, w: DashboardWidget): { index: number; text: string }[] {
  const out: { index: number; text: string }[] = [];
  (w.bindings ?? []).forEach((b, index) => {
    if (b.match === 'key') return;
    const mine: SourceKind = b.target.kind === 'olapLevel' ? 'olap' : 'meta';
    const other = sourcesOf(spec, b.parameter).find((s) => s.kind !== 'static' && s.kind !== mine);
    if (!other) return;
    out.push({ index, text: t(mine === 'olap' ? 'values.warnLevel' : 'values.warnColumn', { parameter: b.parameter, source: other.title, target: targetName(b.target) }) });
  });
  return out;
}

const targetName = (t: BindingTarget) => t.caption;

export function boundParams(w: DashboardWidget): string[] {
  return (w.bindings ?? []).map((b: WidgetBinding) => b.parameter);
}

export function ensureParam(spec: DashboardSpec, name: string): DashboardSpec {
  if (!name || spec.parameters.some((p) => p.name === name)) return spec;
  return { ...spec, parameters: [...spec.parameters, { name, label: name, type: 'members', defaults: [] }] };
}

/**
 * A widget title with {name} placeholders filled in (imported Dashboard Designer panels use them, e.g. "Orders by
 * Country {territory}"); a placeholder for a parameter with no value disappears (CWBA-144).
 */
export function interpolateTitle(title: string, params: ParamState): string {
  return title.replace(/\{([\w-]+)\}/g, (m, n: string) => (n in params ? (params[n].length ? valueText(params[n]) : '') : m)).replace(/\s{2,}/g, ' ').trim();
}

/** Text widgets may show parameter values with {name}. */
export function interpolate(text: string, params: ParamState): string {
  return text.replace(/\{([\w-]+)\}/g, (_, n: string) => (params[n]?.length ? valueText(params[n]) : t('values.all')));
}

/** How a parameter's value reads in text and chips: a range as "from – to", members joined by commas. */
export function valueText(vals: ParamValue[]): string {
  const r = resolveValues(vals);
  if (r && !(r.kind === 'dates' && r.relative) && vals.length === 2) {
    if (r.from === null) return t('values.until', { value: vals[1].c });
    if (r.to === null) return t('values.from', { value: vals[0].c });
    return t('values.range', { from: vals[0].c, to: vals[1].c });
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
