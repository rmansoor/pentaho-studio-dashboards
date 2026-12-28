/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import type { AnalysisSpec, CellSetJson, CubeMeta } from '@studio/common/lib/types';
import { levelUnit, type PeriodUnit } from './dates';

/**
 * Narrative insights (CWBA-153). The facts are computed here, deterministically, from what the widget shows: for rows
 * over time, the latest change and the change on a year earlier, what drove it, a break in a run, the peak and
 * outliers; for a breakdown, the leader and the last with their shares, and outliers. A fixed template phrases them;
 * the language model may phrase them instead, but every number it writes must be one of the facts' (see
 * {@link numbersOutside}). The server's PDF does the same in Java (Insights.java), so both read alike: numbers are
 * formatted the same way on both sides (en-US, whole numbers from 100 up, percentages to one decimal).
 */

export type { PeriodUnit };

/** A widget's data rows as insights read them: one label per row, and the value columns. */
export interface InsightTable {
  labels: string[];
  series: { name: string; values: (number | null)[]; formatted: (string | null)[] }[];
}

export interface InsightInput {
  table: InsightTable;
  /** What the values are, e.g. "Sales". */
  measure: string;
  /** The period the rows run over, or null for a breakdown. */
  unit: PeriodUnit | null;
  /** The value columns add up (one measure across a breakdown, e.g. sales by territory across); else the first is used. */
  sum: boolean;
  /**
   * The measure's values may be added up: a sum or a count, with every row there (CWBA-411). Shares, drivers and a
   * total across columns need that; an average or a ratio has none, and unknown counts as no.
   */
  adds: boolean;
}

export type Fact =
  | { kind: 'change'; latest: string; previous: string; value: string; was: string; pct: string | null; dir: 'up' | 'down' | 'flat' }
  | { kind: 'yearAgo'; pct: string; dir: 'up' | 'down' | 'flat' }
  /** share: of the whole change, or null when the others moved the other way and it alone exceeds the change. */
  | { kind: 'driver'; series: string; delta: string; share: string | null; dir: 'up' | 'down' }
  | { kind: 'break'; dir: 'up' | 'down'; run: number }
  | { kind: 'peak'; label: string; value: string; ago: number }
  | { kind: 'outliers'; items: { label: string; value: string }[] }
  | { kind: 'top'; label: string; value: string; share: string | null }
  | { kind: 'bottom'; label: string; value: string; share: string | null };

const PER_YEAR: Record<PeriodUnit, number> = { day: 365, week: 52, month: 12, quarter: 4, year: 1 };

/** A computed number, as both sides write it: whole from 100 up, else up to 2 decimals. */
export const fmt = (n: number) => {
  const s = n.toLocaleString('en-US', { maximumFractionDigits: Math.abs(n) >= 100 ? 0 : 2 });
  return s === '-0' ? '0' : s;
};
/** A percentage's size, to one decimal (the direction goes in words). */
export const pct = (n: number) => (Math.round(Math.abs(n) * 10) / 10).toLocaleString('en-US', { minimumFractionDigits: 1, maximumFractionDigits: 1 });

const dirOf = (d: number): 'up' | 'down' | 'flat' => (d > 0 ? 'up' : d < 0 ? 'down' : 'flat');

/** The series insights describe: the sum across columns when they add up, else the first column. */
function mainSeries(t: InsightTable, sum: boolean): { values: (number | null)[]; formatted: (string | null)[] } {
  if (!t.series.length) return { values: [], formatted: [] };
  if (!sum || t.series.length === 1) return t.series[0];
  const values = t.labels.map((_, i) => {
    const vs = t.series.map((s) => s.values[i]).filter((v): v is number => typeof v === 'number');
    return vs.length ? vs.reduce((a, b) => a + b, 0) : null;
  });
  return { values, formatted: values.map((v) => (v === null ? null : fmt(v))) };
}

/** Quartiles by linear interpolation, the same on both sides. */
function quartiles(sorted: number[]): [number, number] {
  const q = (p: number) => {
    const at = (sorted.length - 1) * p;
    const lo = Math.floor(at);
    return sorted[lo] + (sorted[Math.min(lo + 1, sorted.length - 1)] - sorted[lo]) * (at - lo);
  };
  return [q(0.25), q(0.75)];
}

/** Rows well above the rest (beyond Q3 + 1.5 × IQR), in row order, leaving out the ones named. */
function outliers(points: { i: number; v: number }[], skip: Set<number>, min: number): number[] {
  if (points.length < min) return [];
  const [q1, q3] = quartiles(points.map((p) => p.v).sort((a, b) => a - b));
  const hi = q3 + 1.5 * (q3 - q1);
  return points.filter((p) => p.v > hi && !skip.has(p.i)).map((p) => p.i).slice(0, 3);
}

/** The facts behind a widget's caption. */
export function insightFacts(input: InsightInput): Fact[] {
  const { table: t, unit, adds } = input;
  // one measure across several columns, and no total to describe: any one column would pass for the whole
  if (input.sum && !adds && t.series.length > 1) return [];
  const main = mainSeries(t, input.sum);
  const points = main.values.flatMap((v, i) => (typeof v === 'number' && Number.isFinite(v) ? [{ i, v }] : []));
  if (points.length < 2) return [];
  const label = (i: number) => t.labels[i] ?? '';
  const shown = (i: number) => main.formatted[i] ?? fmt(main.values[i]!);
  const facts: Fact[] = [];

  if (unit) {
    const last = points[points.length - 1];
    const prev = points[points.length - 2];
    const delta = last.v - prev.v;
    facts.push({ kind: 'change', latest: label(last.i), previous: label(prev.i), value: shown(last.i), was: shown(prev.i), pct: prev.v !== 0 ? pct((delta / Math.abs(prev.v)) * 100) : null, dir: dirOf(delta) });
    const back = PER_YEAR[unit];
    const yearAgo = main.values[last.i - back];
    if (unit !== 'year' && typeof yearAgo === 'number' && yearAgo !== 0) facts.push({ kind: 'yearAgo', pct: pct(((last.v - yearAgo) / Math.abs(yearAgo)) * 100), dir: dirOf(last.v - yearAgo) });
    if (input.sum && t.series.length > 1 && delta !== 0) {
      const moves = t.series.map((s) => ({ name: s.name, d: (s.values[last.i] ?? 0) - (s.values[prev.i] ?? 0) })).filter((m) => Math.sign(m.d) === Math.sign(delta));
      const top = moves.sort((a, b) => Math.abs(b.d) - Math.abs(a.d))[0];
      if (top) facts.push({ kind: 'driver', series: top.name, delta: fmt(Math.abs(top.d)), share: top.d / delta <= 1 ? pct((top.d / delta) * 100) : null, dir: delta > 0 ? 'up' : 'down' });
    }
    // a turn: the latest change goes against a run of at least 3 the other way
    const steps = points.slice(1).map((p, k) => Math.sign(p.v - points[k].v));
    const lastStep = steps[steps.length - 1];
    let run = 0;
    for (let k = steps.length - 2; k >= 0 && lastStep !== 0 && steps[k] === -lastStep; k--) run++;
    if (run >= 3) facts.push({ kind: 'break', dir: lastStep > 0 ? 'up' : 'down', run });
    const peak = points.reduce((a, b) => (b.v > a.v ? b : a));
    // a peak at the previous point is already in the change
    if (peak.i !== last.i && peak.i !== prev.i) facts.push({ kind: 'peak', label: label(peak.i), value: shown(peak.i), ago: last.i - peak.i });
    const odd = outliers(points, new Set([peak.i, last.i]), 8);
    if (odd.length) facts.push({ kind: 'outliers', items: odd.map((i) => ({ label: label(i), value: shown(i) })) });
    return facts;
  }

  const total = adds && points.every((p) => p.v >= 0) ? points.reduce((a, p) => a + p.v, 0) : null;
  const share = (v: number) => (total ? pct((v / total) * 100) : null);
  const top = points.reduce((a, b) => (b.v > a.v ? b : a));
  facts.push({ kind: 'top', label: label(top.i), value: shown(top.i), share: share(top.v) });
  if (points.length >= 3) {
    const bottom = points.reduce((a, b) => (b.v < a.v ? b : a));
    facts.push({ kind: 'bottom', label: label(bottom.i), value: shown(bottom.i), share: share(bottom.v) });
  }
  const odd = outliers(points, new Set([top.i]), 5);
  if (odd.length) facts.push({ kind: 'outliers', items: odd.map((i) => ({ label: label(i), value: shown(i) })) });
  return facts;
}

/** "A, B and C" in the current language. */
const list = (xs: string[]) => (xs.length < 2 ? xs.join('') : t('insight.and', { rest: xs.slice(0, -1).join(t('listSep')), last: xs[xs.length - 1] }));

/** The facts as plain sentences, in the current language: the caption when the assistant doesn't phrase it. */
export function phrase(facts: Fact[], measure: string, unit: PeriodUnit | null): string {
  const u = unit ?? 'period';
  const out: string[] = [];
  const year = facts.find((f) => f.kind === 'yearAgo');
  const yearText = !year ? '' : year.dir === 'flat' ? t('insight.yearAgoFlat') : t(year.dir === 'up' ? 'insight.yearAgoUp' : 'insight.yearAgoDown', { pct: year.pct });
  const bottom = facts.find((f) => f.kind === 'bottom');
  const bottomText = !bottom ? '' : bottom.share !== null ? t('insight.bottomShare', { label: bottom.label, share: bottom.share, value: bottom.value }) : t('insight.bottom', { label: bottom.label, value: bottom.value });
  let change = '';
  for (const f of facts) {
    switch (f.kind) {
      case 'change': {
        const key = f.dir === 'flat' ? 'flat' : f.dir === 'up' ? (f.pct ? 'upPct' : 'up') : f.pct ? 'downPct' : 'down';
        change = t(`insight.${key}`, { measure, pct: f.pct, when: t(`insight.latest.${u}`), latest: f.latest, value: f.value, was: f.was, previous: f.previous, more: yearText });
        break;
      }
      case 'driver':
        out.push(
          f.share !== null
            ? t(f.dir === 'up' ? 'insight.driverShareUp' : 'insight.driverShareDown', { series: f.series, share: f.share, delta: f.delta })
            : t(f.dir === 'up' ? 'insight.driverUp' : 'insight.driverDown', { series: f.series, delta: f.delta }),
        );
        break;
      case 'break':
        out.push(t(f.dir === 'up' ? 'insight.breakUp' : 'insight.breakDown', { run: f.run }));
        break;
      case 'peak':
        out.push(t(`insight.peak.${u}`, { ago: f.ago, value: f.value, label: f.label }));
        break;
      case 'outliers':
        out.push(t('insight.outliers', { count: f.items.length, items: list(f.items.map((x) => t('insight.item', { label: x.label, value: x.value }))) }));
        break;
      case 'top':
        out.push(
          f.share !== null
            ? t('insight.topShare', { label: f.label, share: f.share, measure, value: f.value, more: bottomText })
            : t('insight.top', { label: f.label, value: f.value, more: bottomText }),
        );
        break;
    }
  }
  if (change) out.unshift(change);
  return out.reduce((all, next) => (all ? t('sentences', { first: all, next }) : next), '');
}

// ------------------------------------------------------------------ checking a model's wording

/** Number tokens in text: 1,234.5 · 81.3 · 2004 · 6. */
const NUMBERS = /\d[\d,]*(?:\.\d+)?/g;
const canon = (s: string) => s.replace(/,/g, '').replace(/\.0+$/, '').replace(/(\.\d*?)0+$/, '$1');

/** The numbers a caption may use: every number in the facts, their labels and the measure. */
export function allowedNumbers(facts: Fact[], measure: string): Set<string> {
  return new Set([...(JSON.stringify(facts) + ' ' + measure).matchAll(NUMBERS)].map((m) => canon(m[0])));
}

/** Numbers in a caption that the facts don't have; a caption with any is rejected for the template. */
export function numbersOutside(text: string, facts: Fact[], measure: string): string[] {
  const ok = allowedNumbers(facts, measure);
  return [...text.matchAll(NUMBERS)].map((m) => m[0]).filter((n) => !ok.has(canon(n)));
}

// ------------------------------------------------------------------ from a query's result

/** A cube query's result as insights read it: row captions, and one value column per column tuple. */
export function tableFromCellSet(cs: CellSetJson, measureCaption: (u: string) => string): InsightTable {
  const isMeasure = (u: string) => u.startsWith('[Measures]');
  const names = cs.columns.length
    ? cs.columns.map((tuple) => {
        const other = tuple.filter((m) => !isMeasure(m.u)).map((m) => m.c);
        return other.length ? other.join(' / ') : tuple.filter((m) => isMeasure(m.u)).map((m) => measureCaption(m.u) || m.c).join(' / ');
      })
    : [''];
  const width = Math.max(names.length, ...cs.cells.map((r) => r.length));
  return {
    labels: cs.rows.map((r) => r.map((m) => m.c).join(' · ')),
    series: Array.from({ length: width }, (_, j) => ({
      name: names[j] ?? '',
      values: cs.cells.map((r) => (typeof r[j]?.[0] === 'number' ? (r[j][0] as number) : null)),
      formatted: cs.cells.map((r) => r[j]?.[1] ?? null),
    })),
  };
}

/** Whether a cube query's value columns are one measure (its total across them, if the measure adds up). */
export function columnsAddUp(cs: CellSetJson): boolean {
  const measures = new Set(cs.columns.flatMap((t) => t.filter((m) => m.u.startsWith('[Measures]')).map((m) => m.u)));
  return measures.size <= 1;
}
/** The period an analysis's rows run over: its first row level's, when that level is dated. */
export function rowsUnit(spec: Pick<AnalysisSpec, 'rows'>, meta: CubeMeta | undefined): PeriodUnit | null {
  const first = spec.rows[0];
  const df = first && meta?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels)).find((l) => l.uniqueName === first.level)?.dateFormat;
  return df ? levelUnit(df) : null;
}

