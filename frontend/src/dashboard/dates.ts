/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { currentLocale } from '@studio/common/lib/i18n';
import { dashboardTexts as t } from '../i18n/dashboard';
import { formatDatePattern } from '@studio/common/lib/mdx';
import type { DashboardParamType, OlapFilter, ParamValue, PromptControl } from '@studio/common/lib/types';

/**
 * Date, period and number filter values. A parameter keeps ParamValue[] like every other filter, with
 * self-describing unique names so any widget can read them without knowing which control set them:
 *   d:2026-03-31            one date (a date range is two of these: from, to; `d:` is an open end)
 *   rel:3:month:1           the last 3 months, counting the current one (…:0 = the 3 before it)
 *   n:250                   one number (a number range is two of these: from, to)
 * Member unique names start with "[", so they never collide.
 */
export type PeriodUnit = 'day' | 'week' | 'month' | 'quarter' | 'year';
export const PERIOD_UNITS: PeriodUnit[] = ['day', 'week', 'month', 'quarter', 'year'];

export const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
const parseIso = (s: string) => {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
  return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 12) : null;
};
const fmt = (s: string) => parseIso(s)?.toLocaleDateString(currentLocale(), { day: 'numeric', month: 'short', year: 'numeric' }) ?? s;

export const dateValue = (isoDate: string): ParamValue => ({ u: `d:${isoDate}`, c: fmt(isoDate) });
/** The open end of a date range ("from X on" / "until Y"). */
export const OPEN_DATE: ParamValue = { u: 'd:', c: '' };
export const numberValue = (n: number): ParamValue => ({ u: `n:${n}`, c: n.toLocaleString(currentLocale()) });
export function relativeValue(count: number, unit: PeriodUnit, includeCurrent: boolean): ParamValue {
  const n = Math.max(1, Math.floor(count));
  return { u: `rel:${n}:${unit}:${includeCurrent ? 1 : 0}`, c: t(`relative.${includeCurrent ? 'last' : 'previous'}.${unit}`, { count: n }) };
}

export interface Relative { count: number; unit: PeriodUnit; includeCurrent: boolean }
export function parseRelative(v: ParamValue | undefined): Relative | null {
  const m = v && /^rel:(\d+):(day|week|month|quarter|year):([01])$/.exec(v.u);
  return m ? { count: Number(m[1]), unit: m[2] as PeriodUnit, includeCurrent: m[3] === '1' } : null;
}
const parseDate = (v: ParamValue | undefined) => (v && v.u.startsWith('d:') ? v.u.slice(2) || null : null);
const parseNumber = (v: ParamValue | undefined) => {
  if (!v || !v.u.startsWith('n:')) return null;
  const n = Number(v.u.slice(2));
  return Number.isFinite(n) ? n : null;
};

/** Start of the period containing `d`. Weeks start on Monday. */
export function periodStart(d: Date, unit: PeriodUnit): Date {
  const x = new Date(d.getFullYear(), d.getMonth(), d.getDate(), 12);
  if (unit === 'week') x.setDate(x.getDate() - ((x.getDay() + 6) % 7));
  if (unit === 'month') x.setDate(1);
  if (unit === 'quarter') x.setMonth(Math.floor(x.getMonth() / 3) * 3, 1);
  if (unit === 'year') x.setMonth(0, 1);
  return x;
}
export function addPeriods(d: Date, unit: PeriodUnit, n: number): Date {
  const x = new Date(d);
  if (unit === 'day') x.setDate(x.getDate() + n);
  if (unit === 'week') x.setDate(x.getDate() + 7 * n);
  if (unit === 'month') x.setMonth(x.getMonth() + n);
  if (unit === 'quarter') x.setMonth(x.getMonth() + 3 * n);
  if (unit === 'year') x.setFullYear(x.getFullYear() + n);
  return x;
}

/** The concrete dates a relative period covers today, inclusive. */
export function relativeRange(r: Relative, now = new Date()): { from: string; to: string } {
  const cur = periodStart(now, r.unit);
  const endStart = r.includeCurrent ? cur : addPeriods(cur, r.unit, -1);
  const from = addPeriods(endStart, r.unit, -(r.count - 1));
  const to = addPeriods(addPeriods(endStart, r.unit, 1), 'day', -1);
  return { from: iso(from), to: iso(to) };
}

export type Resolved =
  | { kind: 'dates'; from: string | null; to: string | null; relative?: Relative }
  | { kind: 'numbers'; from: number | null; to: number | null }
  | null;

/** What a parameter's values mean, if they are dates, a period or numbers; null for ordinary members. */
export function resolveValues(vals: ParamValue[], now = new Date()): Resolved {
  if (!vals.length) return null;
  const rel = parseRelative(vals[0]);
  if (rel) return { kind: 'dates', ...relativeRange(rel, now), relative: rel };
  if (vals[0].u.startsWith('d:')) {
    const from = parseDate(vals[0]);
    const to = vals.length > 1 ? parseDate(vals[1]) : from;
    return { kind: 'dates', from, to };
  }
  if (vals[0].u.startsWith('n:')) {
    return { kind: 'numbers', from: parseNumber(vals[0]), to: vals.length > 1 ? parseNumber(vals[1]) : parseNumber(vals[0]) };
  }
  return null;
}

/** The report filter for a resolved date or number value: BETWEEN, EQUAL, or one-sided when an end is open. */
export function rangeFilter(r: NonNullable<Resolved>): { op: 'BETWEEN' | 'GTE' | 'LTE' | 'EQUAL'; values: string[] } | null {
  let { from, to } = r;
  if (from !== null && to !== null && from > to) [from, to] = [to, from];
  if (from !== null && to !== null) return from === to ? { op: 'EQUAL', values: [String(from)] } : { op: 'BETWEEN', values: [String(from), String(to)] };
  if (from !== null) return { op: 'GTE', values: [String(from)] };
  if (to !== null) return { op: 'LTE', values: [String(to)] };
  return null;
}

/** The period a time level holds, from its AnalyzerDateFormat (the finest token wins). */
export function levelUnit(dateFormat: string): PeriodUnit | null {
  const bare = dateFormat.replace(/'[^']*'/g, '');
  if (/d/.test(bare)) return 'day';
  if (/M/.test(bare)) return 'month';
  if (/q/.test(bare)) return 'quarter';
  if (/y/.test(bare)) return 'year';
  return null;
}

/** Whole periods of `unit` from the one holding `from` to the one holding `to`, inclusive. */
export function periodsBetween(from: string, to: string, unit: PeriodUnit): number {
  const a = periodStart(parseIso(from)!, unit);
  const b = periodStart(parseIso(to)!, unit);
  if (unit === 'day' || unit === 'week') return Math.round((b.getTime() - a.getTime()) / (86_400_000 * (unit === 'week' ? 7 : 1))) + 1;
  const months = (b.getFullYear() - a.getFullYear()) * 12 + b.getMonth() - a.getMonth();
  return Math.floor(months / (unit === 'quarter' ? 3 : unit === 'year' ? 12 : 1)) + 1;
}

/** Longest run of periods listed member by member; longer ranges fall back to an anchored Lag range. */
export const MAX_LISTED_PERIODS = 400;

/**
 * A date or period value as a filter on a time level (one with an AnalyzerDateFormat). The members of every period
 * from the one holding `from` to the one holding `to` are listed by name, keeping only members the cube has: a range
 * reaching past the data then still finds the periods inside it (Mondrian fails on a slicer full of missing
 * members). Very long runs use the relativeDate filter (N periods ending at `asOf`). Null when the level has no date format or the value isn't a date.
 */
export function olapDateFilter(
  target: { level: string; hierarchy: string; caption: string },
  param: string,
  vals: ParamValue[],
  dateFormat: string | undefined,
  now = new Date(),
  /** Whether a member exists in the cube; listed periods it rejects are left out (see above). */
  exists?: (uniqueName: string) => boolean,
): OlapFilter | null {
  const r = resolveValues(vals, now);
  if (!r || r.kind !== 'dates' || !dateFormat) return null;
  const unit = levelUnit(dateFormat);
  if (!unit || unit === 'week') return null;
  // an open end runs to today, or back to the earliest periods (the long run then uses the anchored fallback)
  const open = vals.length === 2 && !r.relative;
  const from = r.from ?? (open && r.to ? '1900-01-01' : r.to);
  const to = r.to ?? (open && r.from ? iso(now) : r.from);
  if (!from || !to) return null;
  const [a, b] = from <= to ? [from, to] : [to, from];
  const count = Math.max(1, periodsBetween(a, b, unit));
  const base = { id: `p-${param}`, level: target.level, hierarchy: target.hierarchy, caption: target.caption };
  if (count > MAX_LISTED_PERIODS) return { ...base, kind: 'relativeDate', count, includeCurrent: true, dateFormat, asOf: b };
  const members: ParamValue[] = [];
  let d = periodStart(parseIso(a)!, unit);
  for (let i = 0; i < count; i++, d = addPeriods(d, unit, 1)) {
    const name = formatDatePattern(dateFormat, d);
    const u = `${target.hierarchy}.${name}`;
    if (!exists || exists(u)) members.push({ u, c: name });
  }
  return { ...base, kind: 'members', mode: 'include', members };
}

/** The parameter type a filter control produces. */
export function paramTypeFor(control: PromptControl): DashboardParamType {
  if (control === 'date') return 'date';
  if (control === 'dateRange' || control === 'relative') return 'dateRange';
  if (control === 'number') return 'number';
  if (control === 'scenario') return 'scenario';
  if (control === 'text') return 'text';
  return 'members';
}
export const isValueControl = (c: PromptControl) => c === 'date' || c === 'dateRange' || c === 'relative' || c === 'number' || c === 'scenario';

/** Number-range settings made safe: finite bounds, min below max, a positive step. */
export function normalizeRange(r?: { min?: number; max?: number; step?: number }): { min: number; max: number; step: number } {
  let min = Number.isFinite(r?.min) ? (r!.min as number) : 0;
  let max = Number.isFinite(r?.max) ? (r!.max as number) : 100;
  if (min > max) [min, max] = [max, min];
  if (min === max) max = min + 1;
  const step = Number.isFinite(r?.step) && (r!.step as number) > 0 ? (r!.step as number) : 1;
  return { min, max, step };
}

/** Why number-range settings will be adjusted, or null when they're fine. */
export function rangeProblem(r?: { min?: number; max?: number; step?: number }): string | null {
  if (!r) return null;
  if (r.min === undefined || r.max === undefined) return t('range.both');
  if (r.min >= r.max) return t('range.order');
  if (r.step !== undefined && !(r.step > 0)) return t('range.step');
  return null;
}
