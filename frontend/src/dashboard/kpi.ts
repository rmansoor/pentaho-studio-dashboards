/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { currentLocale } from '@studio/common/lib/i18n';
import { widgetsTexts as tw } from '../i18n/widgets';
import type { AnalysisSpec, CellSetJson, CubeMeta, KpiConfig, LevelMeta, MeasureField } from '@studio/common/lib/types';
import { levelUnit, type PeriodUnit } from './dates';

/**
 * KPI tiles (CWBA-139). One query serves the browser and the scheduled PDF: the KPI measure over every period of a
 * time level that has data (NON EMPTY; the analysis file's own filters and the dashboard's still apply), with the
 * comparison as a second measure in the same row: the value N periods back (Lag, counted by member, so empty months
 * don't shift it). The latest row with a value is the value; the last SPARK_POINTS rows are the sparkline.
 *
 * The latest periods are picked here, not in MDX: `Tail(Filter(level.Members, NOT IsEmpty(m)), n)` makes Mondrian
 * push a native SQL filter that once held up SampleData's database for every user on :8090. The plain NON EMPTY
 * level costs the same as any chart over that level.
 */
export const SPARK_POINTS = 12;
const YEAR: Record<PeriodUnit, number> = { day: 365, week: 52, month: 12, quarter: 4, year: 1 };

export interface TimeLevel {
  level: LevelMeta;
  hierarchy: string;
  caption: string;
}

/** Levels a KPI can run over: every level, time levels (with a date format) first. */
export function timeLevels(meta: CubeMeta | undefined): TimeLevel[] {
  const all = (meta?.dimensions ?? []).flatMap((d) =>
    d.hierarchies.flatMap((h) => h.levels.filter((l) => !/all/i.test(l.levelType) && l.depth > 0).map((l) => ({ level: l, hierarchy: h.uniqueName, caption: `${d.caption} › ${l.caption}` }))),
  );
  return [...all.filter((t) => t.level.dateFormat), ...all.filter((t) => !t.level.dateFormat)];
}

/** Periods back for "same period a year ago" on a level, from its date format; null when it can't be told. */
export function periodsPerYear(level: LevelMeta | undefined): number | null {
  const unit = level?.dateFormat ? levelUnit(level.dateFormat) : null;
  return unit ? YEAR[unit] : null;
}

/** Why a KPI configuration can't run as asked, or null. */
export function kpiProblem(kpi: KpiConfig | undefined, meta: CubeMeta | undefined): string | null {
  if (!kpi?.measure) return tw('kpi.chooseMeasure');
  if (meta && !meta.measures.some((m) => m.uniqueName === kpi.measure)) return tw('kpi.measureMissing');
  const t = timeLevels(meta).find((x) => x.level.uniqueName === kpi.compareLevel);
  if ((kpi.compare === 'previous' || kpi.compare === 'yearAgo' || kpi.sparkline) && !kpi.compareLevel) return tw('kpi.chooseTimeLevel');
  if (kpi.compareLevel && meta && !t) return tw('kpi.timeLevelMissing');
  if (kpi.compare === 'yearAgo' && meta && !periodsPerYear(t?.level)) return tw('kpi.yearAgoLevel');
  if (kpi.compare === 'target' && !Number.isFinite(kpi.target)) return tw('kpi.enterTarget');
  return null;
}

/** The analysis behind a KPI tile, derived from the widget's saved analysis (catalog, cube, filters). */
export function kpiSpec(file: AnalysisSpec, meta: CubeMeta, kpi: KpiConfig): AnalysisSpec {
  const measure = meta.measures.find((m) => m.uniqueName === kpi.measure);
  const t = timeLevels(meta).find((x) => x.level.uniqueName === kpi.compareLevel);
  const measures: MeasureField[] = [{ id: 'kpi', kind: 'base', base: kpi.measure, caption: kpi.label || measure?.caption || 'Value' }];
  const back = kpi.compare === 'previous' ? 1 : kpi.compare === 'yearAgo' ? periodsPerYear(t?.level) : null;
  if (t && back) {
    measures.push({ id: 'kpi_cmp', kind: 'trend', base: kpi.measure, caption: 'Compared with', trend: { type: 'prev', level: t.level.uniqueName, hierarchy: t.hierarchy, periods: back } });
  }
  return {
    ...file,
    title: kpi.label || file.title,
    rows: t ? [{ level: t.level.uniqueName, hierarchy: t.hierarchy, caption: t.caption }] : [],
    columns: [],
    measures,
    filters: [...file.filters],
    view: 'table',
    options: { ...file.options, showEmpty: false, grandTotalRows: false, grandTotalCols: false },
    exec: undefined,
  };
}

export type KpiStatus = 'good' | 'warn' | 'bad';

export interface KpiResult {
  value: number | null;
  formatted: string;
  /** The period shown (the latest one), when there is a time level. */
  period: string | null;
  compare: { value: number; formatted: string; label: string } | null;
  delta: number | null;
  deltaPct: number | null;
  status: KpiStatus | null;
  spark: number[];
}

/** Rows of a KPI query, as the server's TableData gives them too: label, value, comparison value. */
export interface KpiRow {
  label: string;
  value: number | null;
  formatted: string;
  compare: number | null;
  compareFormatted: string;
}

/**
 * A period's caption with its year when the caption alone lacks one: "May" under [Time].[2005].[QTR2] reads
 * "May 2005" (CWBA-785, DB2). Captions that already carry a year, and members without a year above them, stay as they are.
 */
export function periodCaption(m: { u?: string; c: string }): string {
  if (/\b\d{4}\b/.test(m.c)) return m.c;
  const year = (m.u ?? '').match(/\[(\d{4})\]/)?.[1];
  return year ? `${m.c} ${year}` : m.c;
}

export function rowsFromCellSet(cs: CellSetJson): KpiRow[] {
  const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : null);
  if (!cs.rows.length) {
    const c = cs.cells[0] ?? [];
    return c.length ? [{ label: '', value: num(c[0]?.[0]), formatted: c[0]?.[1] ?? '', compare: num(c[1]?.[0]), compareFormatted: c[1]?.[1] ?? '' }] : [];
  }
  return cs.rows.map((r, i) => {
    const c = cs.cells[i] ?? [];
    return { label: periodCaption(r[r.length - 1]), value: num(c[0]?.[0]), formatted: c[0]?.[1] ?? '', compare: num(c[1]?.[0]), compareFormatted: c[1]?.[1] ?? '' };
  });
}

/** Up to 2 decimals for small numbers; whole numbers from 100 up, so a change reads like the value beside it. */
export const fmtNumber = (n: number) => n.toLocaleString(currentLocale(), { maximumFractionDigits: Math.abs(n) >= 100 ? 0 : 2 });

/** Value, comparison, change and status from the query rows. The server computes the same (DashboardRenderer#kpi). */
export function kpiResult(all: KpiRow[], kpi: KpiConfig): KpiResult {
  // A trailing period with only a year-earlier value (no data of its own yet) isn't the latest period.
  let end = all.length;
  while (end > 0 && all[end - 1].value === null) end--;
  const rows = all.slice(Math.max(0, end - SPARK_POINTS), end);
  const last = rows[rows.length - 1];
  const value = last?.value ?? null;
  let compare: KpiResult['compare'] = null;
  if (kpi.compare === 'target' && Number.isFinite(kpi.target)) compare = { value: kpi.target!, formatted: fmtNumber(kpi.target!), label: tw('kpi.target') };
  else if (kpi.compare === 'previous' && last?.compare !== null && last?.compare !== undefined) compare = { value: last.compare, formatted: last.compareFormatted || fmtNumber(last.compare), label: tw('kpi.previous') };
  else if (kpi.compare === 'yearAgo' && last?.compare !== null && last?.compare !== undefined) compare = { value: last.compare, formatted: last.compareFormatted || fmtNumber(last.compare), label: tw('kpi.yearAgo') };
  const delta = value !== null && compare ? value - compare.value : null;
  const deltaPct = delta !== null && compare && compare.value !== 0 ? (delta / Math.abs(compare.value)) * 100 : null;
  return {
    value,
    formatted: value === null ? '—' : last.formatted || fmtNumber(value),
    period: kpi.compareLevel && last ? last.label : null,
    compare,
    delta,
    deltaPct,
    status: kpiStatus(deltaPct, kpi),
    spark: kpi.sparkline ? rows.map((r) => r.value).filter((v): v is number => v !== null) : [],
  };
}

/** Green / amber / red from the % change, flipped when lower is better; null without a comparison. */
export function kpiStatus(deltaPct: number | null, kpi: KpiConfig): KpiStatus | null {
  if (deltaPct === null || !kpi.thresholds) return null;
  const change = kpi.higherIsBetter === false ? -deltaPct : deltaPct;
  if (change >= kpi.thresholds.good) return 'good';
  if (change >= kpi.thresholds.warn) return 'warn';
  return 'bad';
}
