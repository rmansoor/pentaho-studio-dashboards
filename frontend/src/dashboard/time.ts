/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { AnalysisSpec, BindingTarget, CubeMeta, DashboardSpec, DashboardWidget, KpiConfig, OlapFilter, ParamValue, ReportSpec } from '@studio/common/lib/types';
import { currentLocale } from '@studio/common/lib/i18n';
import { dashboardTexts as t } from '../i18n/dashboard';
import { addPeriods, dateValue, iso, levelUnit, parseRelative, periodStart, relativeRange, relativeValue, type PeriodUnit } from './dates';

/**
 * Global time intelligence (CWBA-147): one period for the whole dashboard (last 7/30/90 days, month, quarter or year
 * to date, or a custom range), optionally compared with the previous period or the same period a year earlier. Every
 * time-aware widget follows it: cube widgets through their finest dated time level, reports through their first date
 * column, unless a widget is already bound to the period parameter some other way.
 */
export type DashboardTime = NonNullable<DashboardSpec['time']>;
export type Compare = NonNullable<DashboardTime['compare']>;
export type ToDate = 'month' | 'quarter' | 'year';

/** A "to date" period: from the start of the month, quarter or year holding the anchor, to the anchor. */
export const toDateValue = (unit: ToDate): ParamValue => ({ u: `td:${unit}`, c: t(`period.presets.${unit === 'month' ? 'mtd' : unit === 'quarter' ? 'qtd' : 'ytd'}`) });
export const parseToDate = (v: ParamValue | undefined): ToDate | null => {
  const m = v && /^td:(month|quarter|year)$/.exec(v.u);
  return m ? (m[1] as ToDate) : null;
};

/** The period presets, with label and value captions in the current language. */
export const PRESETS: { id: string; label: () => string; value: ParamValue[] }[] = [
  { id: '7d', label: () => t('period.presets.d7'), get value() { return [relativeValue(7, 'day', true)]; } },
  { id: '30d', label: () => t('period.presets.d30'), get value() { return [relativeValue(30, 'day', true)]; } },
  { id: '90d', label: () => t('period.presets.d90'), get value() { return [relativeValue(90, 'day', true)]; } },
  { id: 'mtd', label: () => t('period.presets.mtd'), get value() { return [toDateValue('month')]; } },
  { id: 'qtd', label: () => t('period.presets.qtd'), get value() { return [toDateValue('quarter')]; } },
  { id: 'ytd', label: () => t('period.presets.ytd'), get value() { return [toDateValue('year')]; } },
];
/** Quarter to date. Its caption is English (made as the module loads); only its unique name is compared. */
export const DEFAULT_PERIOD = [toDateValue('quarter')];

/** Which preset a value is, 'custom' for a date range, or null. */
export function presetOf(vals: ParamValue[]): string | null {
  const p = PRESETS.find((x) => x.value.length === vals.length && x.value.every((v, i) => v.u === vals[i]?.u));
  if (p) return p.id;
  return vals.length && vals[0].u.startsWith('d:') ? 'custom' : null;
}

/** The anchor date: the dashboard's fixed "as of" date, or today. */
export function anchorOf(time: Pick<DashboardTime, 'asOf'> | undefined, now = new Date()): Date {
  const m = time?.asOf && /^(\d{4})-(\d{2})-(\d{2})$/.exec(time.asOf);
  return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 12) : new Date(now.getFullYear(), now.getMonth(), now.getDate(), 12);
}

const day = (s: string) => new Date(`${s}T12:00:00`);
const days = (a: string, b: string) => Math.round((day(b).getTime() - day(a).getTime()) / 86_400_000);

export interface Window {
  from: string;
  to: string;
}

/**
 * `d` moved by `n` units, keeping the day of the month where it exists and otherwise taking the month's last day
 * (May 31 a quarter back is Feb 28, not Mar 3; Feb 29 a year back is Feb 28).
 */
export function shiftDate(d: Date, unit: PeriodUnit, n: number): Date {
  if (unit === 'day' || unit === 'week') return addPeriods(d, unit, n);
  const months = unit === 'month' ? n : unit === 'quarter' ? 3 * n : 12 * n;
  const target = new Date(d.getFullYear(), d.getMonth() + months, 1, 12);
  const last = new Date(target.getFullYear(), target.getMonth() + 1, 0, 12).getDate();
  target.setDate(Math.min(d.getDate(), last));
  return target;
}

/** The dates a period value covers, counted back from the anchor; null when it isn't a period. */
export function periodWindow(vals: ParamValue[], anchor: Date): Window | null {
  const td = parseToDate(vals[0]);
  if (td) return { from: iso(periodStart(anchor, td)), to: iso(anchor) };
  const rel = parseRelative(vals[0]);
  if (rel) return relativeRange(rel, anchor);
  const from = vals[0]?.u.startsWith('d:') ? vals[0].u.slice(2) : '';
  const to = vals[1]?.u.startsWith('d:') ? vals[1].u.slice(2) : from;
  if (!from || !to) return null;
  return from <= to ? { from, to } : { from: to, to: from };
}

/**
 * The window a period is compared with. A year earlier shifts both ends back a year. The previous period is the one
 * just before: the previous month, quarter or year to the same day for "to date" periods, the previous N units for
 * "last N", and the same number of days just before a custom range.
 */
export function compareWindow(vals: ParamValue[], win: Window, compare: Compare): Window {
  const shift = (d: string, unit: PeriodUnit, n: number) => iso(shiftDate(day(d), unit, n));
  if (compare === 'yearAgo') return { from: shift(win.from, 'year', -1), to: shift(win.to, 'year', -1) };
  const td = parseToDate(vals[0]);
  if (td) return { from: shift(win.from, td, -1), to: shift(win.to, td, -1) };
  const rel = parseRelative(vals[0]);
  if (rel) return { from: shift(win.from, rel.unit, -rel.count), to: shift(win.to, rel.unit, -rel.count) };
  const n = days(win.from, win.to) + 1;
  return { from: shift(win.from, 'day', -n), to: shift(win.to, 'day', -n) };
}

/** A window as the date-range value widgets filter by. */
export const windowValue = (w: Window): ParamValue[] => [dateValue(w.from), dateValue(w.to)];

export const compareLabel = (c: Compare) => t(c === 'yearAgo' ? 'period.compare.yearAgo' : 'period.compare.previous');
export const compareShort = (c: Compare) => t(c === 'yearAgo' ? 'period.compareShort.yearAgo' : 'period.compareShort.previous');

/** The period and comparison windows for the current value of the period parameter. */
export function timeWindows(time: DashboardTime | undefined, vals: ParamValue[] | undefined, now = new Date()): { current: Window; compare: Window | null } | null {
  if (!time) return null;
  const v = vals?.length ? vals : DEFAULT_PERIOD;
  const current = periodWindow(v, anchorOf(time, now));
  if (!current) return null;
  return { current, compare: time.compare ? compareWindow(v, current, time.compare) : null };
}

/**
 * The level the period filters a cube widget on: the finest dated level of the cube's time hierarchies (days before
 * months before quarters before years), preferring a hierarchy the widget shows. Weeks are skipped: a period can't be
 * listed as weeks. A widget that shows coarser periods of that hierarchy (years, say) gets its measures limited to
 * the window too, see windowMeasures.
 */
export function timeLevelOf(meta: CubeMeta | undefined, shownHierarchies: string[] = []): Extract<BindingTarget, { kind: 'olapLevel' }> | null {
  const rank: Record<string, number> = { day: 4, month: 3, quarter: 2, year: 1 };
  let best: { t: Extract<BindingTarget, { kind: 'olapLevel' }>; score: number } | null = null;
  for (const d of meta?.dimensions ?? []) {
    for (const h of d.hierarchies) {
      for (const l of h.levels) {
        const unit = l.dateFormat ? levelUnit(l.dateFormat) : null;
        if (!unit || unit === 'week') continue;
        const score = rank[unit] + (shownHierarchies.includes(h.uniqueName) ? 10 : 0);
        if (!best || score > best.score) best = { t: { kind: 'olapLevel', level: l.uniqueName, hierarchy: h.uniqueName, caption: `${h.caption} › ${l.caption}` }, score };
      }
    }
  }
  return best?.t ?? null;
}

/** Aggregators Aggregate() can roll up over any set of periods; distinct counts and averages can't. */
const ROLLS_UP = new Set(['SUM', 'COUNT', 'MIN', 'MAX']);

/** Whether a measure can be limited to the window: a known aggregator that rolls up (true when unknown). */
export function canWindow(meta: CubeMeta | undefined): (base: string) => boolean {
  return (base) => {
    const agg = meta?.measures.find((m) => m.uniqueName === base)?.aggregator?.toUpperCase();
    return !agg || ROLLS_UP.has(agg);
  };
}

/** A level or hierarchy unique name safe to write into MDX: bracketed parts only ([Time].[Months]). */
const NAME = /^\[(?:[^\]]|\]\])*\](?:\.\[(?:[^\]]|\]\])*\])*$/;

/**
 * Measures limited to the period's window, for a widget that shows its time hierarchy on an axis. Filtering months
 * only picks which years or quarters appear, each still with its whole value; so each stored measure becomes the
 * aggregate over the window's periods inside the shown one: 2005 within Apr–May 2005 is Apr–May 2005. Calculated
 * measures are left as they are, and so are measures that don't roll up (a distinct count can't be aggregated over a
 * set): those keep whole-period values and say so. Names that aren't well-formed unique names are never written into
 * the query: the measures are then left alone.
 */
export function windowMeasures(spec: AnalysisSpec, filter: OlapFilter | undefined, rollsUp: (base: string) => boolean = () => true): AnalysisSpec {
  if (!filter || filter.kind !== 'members' || filter.mode !== 'include' || !filter.members.length) return spec;
  const members = filter.members.map((m) => m.u);
  if (!members.every((u) => NAME.test(u) && u.startsWith(`${filter.hierarchy}.`))) return spec;
  return windowMeasuresOver(spec, filter.hierarchy, filter.level, `{${members.join(', ')}}`, filter.id, rollsUp);
}

/**
 * windowMeasures over any set of periods (the scheduled PDF uses a parameter marker the server fills in). `window` says
 * which measures limit themselves and to what, so that totals and rankings don't do it a second time (CWBA-411, 409).
 */
export function windowMeasuresOver(spec: AnalysisSpec, hierarchy: string, level: string, set: string, filter: string, rollsUp: (base: string) => boolean = () => true): AnalysisSpec {
  if (!NAME.test(hierarchy) || !NAME.test(level)) return spec;
  if (![...spec.rows, ...spec.columns].some((l) => l.hierarchy === hierarchy)) return spec;
  const within = `Intersect(Descendants(${hierarchy}.CurrentMember, ${level}), ${set})`;
  return {
    ...spec,
    measures: spec.measures.map((m) => {
      if (m.kind !== 'base' || !m.base) return m;
      if (!rollsUp(m.base)) return { ...m, caption: `${m.caption} (whole periods)` };
      return { ...m, kind: 'calc' as const, expression: `Aggregate(${within}, ${m.base})`, window: { hierarchy, filter, set } };
    }),
  };
}

/** A report's first date column, which its period filter goes on. */
export function dateColumnOf(spec: ReportSpec | undefined): Extract<BindingTarget, { kind: 'metaColumn' }> | null {
  const isDate = (t: string) => t === 'DATE' || t === 'DATETIME' || t === 'TIMESTAMP';
  const c = spec?.columns.find((x) => isDate(x.dataType)) ?? spec?.groups.find((x) => isDate(x.dataType));
  return c ? { kind: 'metaColumn', column: c.column, category: c.category, caption: c.caption, dataType: c.dataType } : null;
}

/** A KPI tile's settings under the dashboard period: the period's total (no latest period, no sparkline). */
export function periodKpiConfig(kpi: KpiConfig): KpiConfig {
  return { ...kpi, compareLevel: undefined, sparkline: false, compare: kpi.compare === 'target' ? 'target' : 'none' };
}

/** The widget with the period parameter bound to `target`, unless it is already bound to it. */
export function withTimeBinding(w: DashboardWidget, time: DashboardTime | undefined, target: BindingTarget | null): DashboardWidget {
  if (!time || !target || (w.bindings ?? []).some((b) => b.parameter === time.parameter)) return w;
  return { ...w, bindings: [...(w.bindings ?? []), { parameter: time.parameter, target }] };
}

/** The parameters widgets see: the period parameter resolved to a date range (or the comparison window's). */
export function resolvedParams<T extends Record<string, ParamValue[]>>(params: T, time: DashboardTime | undefined, win: Window | null | undefined): T {
  if (!time || !win) return params;
  return { ...params, [time.parameter]: windowValue(win) };
}

/** A short "Apr 1 – May 31, 2005" for a window. */
export function windowText(w: Window): string {
  const f = (s: string, year: boolean) => day(s).toLocaleDateString(currentLocale(), { day: 'numeric', month: 'short', ...(year ? { year: 'numeric' } : {}) });
  return w.from === w.to ? f(w.from, true) : t('period.range', { from: f(w.from, w.from.slice(0, 4) !== w.to.slice(0, 4)), to: f(w.to, true) });
}

/** The number of days a window spans, inclusive (shown for custom ranges). */
export const windowDays = (w: Window) => days(w.from, w.to) + 1;
