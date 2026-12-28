/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import { formatValue } from '@studio/common/lib/format';
import { cellMembers, detailsPlan, type DetailsPlan } from '@studio/common/lib/details';
import type { PivotModel } from '@studio/common/lib/pivot';
import { isAdditive } from '@studio/common/lib/totals';
import { depthLookup } from '@studio/common/analyzer/useAnalysis';
import type { AnalysisSpec, CubeMeta, LevelField, OlapFilter, OlapMember, ReportColumn, ReportFilter, ReportSpec } from '@studio/common/lib/types';

/**
 * Drill paths and details in dashboard widgets (CWBA-146). A drill step keeps only the clicked member and shows the
 * next level of its hierarchy in place of the clicked one; steps live in the widget for the session and are never
 * saved. Details are the fact rows behind a number: drill-through for cube widgets, the rows behind an aggregated
 * line for reports.
 */
export interface DrillStep {
  /** The level clicked, and the member kept. */
  from: LevelField;
  member: Pick<OlapMember, 'u' | 'c'>;
  /** The level shown instead. */
  to: LevelField;
}

/** The level below `level` in its hierarchy, or null at the bottom (or when the cube doesn't list it). */
export function nextLevel(meta: CubeMeta | undefined, level: string): LevelField | null {
  for (const d of meta?.dimensions ?? []) {
    for (const h of d.hierarchies) {
      const at = h.levels.find((l) => l.uniqueName === level);
      if (!at) continue;
      const next = h.levels.filter((l) => l.depth > at.depth).sort((a, b) => a.depth - b.depth)[0];
      return next ? { level: next.uniqueName, hierarchy: h.uniqueName, caption: next.caption } : null;
    }
  }
  return null;
}

/** The analysis with the drill steps applied: each clicked level replaced by the next one, and its member kept. */
export function applyDrill(spec: AnalysisSpec, steps: DrillStep[]): AnalysisSpec {
  let out = spec;
  steps.forEach((s, i) => {
    const swap = (axis: LevelField[]) =>
      axis.some((l) => l.level === s.to.level) ? axis.filter((l) => l.level !== s.from.level) : axis.map((l) => (l.level === s.from.level ? { ...s.to, sort: l.sort } : l));
    const keep: OlapFilter = { id: `drill-${i}`, kind: 'members', mode: 'include', level: s.from.level, hierarchy: s.from.hierarchy, caption: s.from.caption, members: [{ u: s.member.u, c: s.member.c }] };
    out = {
      ...out,
      rows: swap(out.rows),
      columns: swap(out.columns),
      // the kept member replaces any other filter on that level (a saved one, or an earlier step's)
      filters: [...out.filters.filter((f) => f.level !== s.from.level), keep],
    };
  });
  return out;
}

/** Breadcrumb labels: where the widget started, then each kept member. */
export function drillCrumbs(steps: DrillStep[]): string[] {
  return steps.length ? [t('details.allOf', { level: steps[0].from.caption }), ...steps.map((s) => s.member.c)] : [];
}

/** The rows behind one number: how to find them, the number, and what to say about them. */
export interface CellDetails {
  plan: DetailsPlan;
  value: number | null;
  title: string;
  note?: string;
}

/**
 * Details of one number of a pivot, with every filter the viewer sees (CWBA-420): `spec` is the analysis as it ran, with
 * the dashboard's filters in it. Null for totals and for measures that aren't stored in the cube.
 */
export function cellDetails(model: PivotModel, rowIndex: number | null, colIndex: number | null, spec: AnalysisSpec, meta: CubeMeta): CellDetails | null {
  const row = rowIndex === null ? null : model.rows[rowIndex];
  const col = colIndex === null ? null : model.columns[colIndex];
  if (!row || row.kind !== 'data' || !col || col.key.startsWith('coltotal-')) return null;
  const m = col.measure;
  // a stored measure that the dashboard's period limits is a formula over it
  if (!m.base || (m.kind !== 'base' && !m.window)) return null;
  const at = cellMembers(model, rowIndex!, colIndex!);
  return {
    plan: detailsPlan(m.window ? withPeriodShown(spec, m.window.filter) : spec, meta, depthLookup(meta), m.base, at),
    value: row.values[colIndex!],
    title: `${m.caption} · ${at.map((x) => x.c).join(' · ') || t('details.all')}`,
    note: isAdditive(m, meta) ? undefined : t('details.notSum'),
  };
}

/**
 * The analysis with the period's own level beside the one it shows: under "January and February", the number of 2004 is
 * those two months' and not the year's, so its rows are too.
 */
function withPeriodShown(spec: AnalysisSpec, filter: string): AnalysisSpec {
  const f = spec.filters.find((x) => x.id === filter);
  if (!f) return spec;
  const add = (axis: LevelField[]) => (axis.some((l) => l.hierarchy === f.hierarchy) && !axis.some((l) => l.level === f.level) ? [...axis, { level: f.level, hierarchy: f.hierarchy, caption: f.caption }] : axis);
  return { ...spec, rows: add(spec.rows), columns: add(spec.columns) };
}

/** A value as a filter takes it: a date as yyyy-mm-dd, anything else as text. */
function filterText(v: unknown, dataType: string): string {
  const t = String(v);
  const m = /^(\d{4}-\d{2}-\d{2})/.exec(t);
  return m && /DATE|TIME/.test(dataType) ? m[1] : t;
}

/**
 * The columns a drill-through asks for: every level of every hierarchy (not the All level), then every stored
 * measure, so each fact row says what it is (customer, product, order number, month...).
 */
export function detailFields(meta: CubeMeta): string[] {
  const levels = meta.dimensions
    .filter((d) => d.type !== 'MEASURE' && d.uniqueName !== '[Measures]')
    .flatMap((d) => d.hierarchies.flatMap((h) => h.levels.filter((l) => l.depth > 0 || h.hasAll === false).map((l) => l.uniqueName)));
  return [...levels, ...meta.measures.filter((m) => !m.calculated).map((m) => m.uniqueName)];
}

/** Whether a report sums lines up, so a line stands for several rows that details can list. */
export const reportAggregates = (spec: ReportSpec) => spec.columns.some((c) => c.aggregation !== 'NONE');

/**
 * The rows behind one aggregated report line: the report with every column un-aggregated, filtered to the line's
 * group and non-aggregated values (`raw` is the line's row of the query result: group values first, then columns).
 * A missing value can't be matched by equality, so it is left out and counted in `loose`.
 */
export function reportDetailSpec(spec: ReportSpec, raw: readonly unknown[], extra: ReportFilter[] = []): { spec: ReportSpec; title: string; loose: number } {
  const keys: { column: string; category: string; caption: string; dataType: string; value: unknown }[] = [
    ...spec.groups.map((g, i) => ({ ...g, value: raw[i] })),
    ...spec.columns.map((c, i) => ({ c, value: raw[spec.groups.length + i] })).filter(({ c }) => c.aggregation === 'NONE').map(({ c, value }) => ({ ...c, value })),
  ];
  const known = keys.filter((k) => k.value !== null && k.value !== undefined && k.value !== '');
  const filters: ReportFilter[] = known.map((k, i) => ({ id: `detail-${i}`, column: k.column, category: k.category, caption: k.caption, dataType: k.dataType, op: 'EQUAL', values: [filterText(k.value, k.dataType)] }));
  const columns: ReportColumn[] = [
    ...spec.groups.map((g) => ({ id: `g-${g.id}`, column: g.column, category: g.category, caption: g.caption, dataType: g.dataType, aggregation: 'NONE', summary: 'NONE' as const })),
    ...spec.columns.map((c) => ({ ...c, aggregation: 'NONE', summary: 'NONE' as const, sort: undefined })),
  ];
  return {
    spec: {
      ...spec,
      groups: [],
      columns,
      filters: [...spec.filters.filter((f) => !known.some((k) => k.column === f.column)), ...extra.filter((f) => !known.some((k) => k.column === f.column)), ...filters],
      options: { ...spec.options, distinct: false, rowLimit: 500, pageSize: 0, showGrandTotal: false },
      exec: undefined,
    },
    title: known.map((k) => formatValue(k.value, k.dataType) || String(k.value)).join(' · ') || t('details.allRows'),
    loose: keys.length - known.length,
  };
}
