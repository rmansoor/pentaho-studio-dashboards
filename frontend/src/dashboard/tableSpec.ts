/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import type { CondRule, MetaColumn, MetaModel, ReportColumn, ReportFilter, ReportGroup, ReportSpec, SummaryType } from '@studio/common/lib/types';
import { opsFor } from '@studio/common/report/reportModel';

/**
 * Editing a table built in the dashboard (CWBA-300): small, pure steps on a ReportSpec, so the builder's buttons stay
 * simple and the rules are testable. Every field comes from the model as the user read it; the server checks the
 * result again before running it.
 */

export const TABLE_CAP = 5000;
export const AGGREGATIONS = ['NONE', 'SUM', 'AVERAGE', 'COUNT', 'COUNT_DISTINCT', 'MINIMUM', 'MAXIMUM'] as const;
export type Aggregation = (typeof AGGREGATIONS)[number];

export interface ModelField extends MetaColumn {
  categoryId: string;
  categoryName: string;
}

export const fieldsOf = (model: MetaModel): ModelField[] =>
  model.categories.flatMap((c) => c.columns.map((col) => ({ ...col, categoryId: c.id, categoryName: c.name })));

export const isNumeric = (dataType: string) => /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(dataType);

/** The aggregations a column can take: numbers all of them, other types a count. */
export const aggregationsFor = (dataType: string): Aggregation[] => (isNumeric(dataType) ? [...AGGREGATIONS] : ['NONE', 'COUNT', 'COUNT_DISTINCT', 'MINIMUM', 'MAXIMUM']);

const nextId = (prefix: string, taken: { id: string }[]) => {
  let n = taken.length + 1;
  while (taken.some((t) => t.id === `${prefix}${n}`)) n++;
  return `${prefix}${n}`;
};

export function addColumn(spec: ReportSpec, f: ModelField): ReportSpec {
  if (spec.columns.some((c) => c.column === f.id)) return spec;
  const col: ReportColumn = {
    id: nextId('c', spec.columns),
    column: f.id,
    category: f.categoryId,
    caption: f.name,
    dataType: f.dataType,
    aggregation: 'NONE',
    summary: isNumeric(f.dataType) ? 'SUM' : 'NONE',
  };
  return { ...spec, columns: [...spec.columns, col] };
}

export const removeColumn = (spec: ReportSpec, id: string): ReportSpec => ({ ...spec, columns: spec.columns.filter((c) => c.id !== id) });

export function moveColumn(spec: ReportSpec, id: string, by: -1 | 1): ReportSpec {
  const i = spec.columns.findIndex((c) => c.id === id);
  const j = i + by;
  if (i < 0 || j < 0 || j >= spec.columns.length) return spec;
  const cols = [...spec.columns];
  [cols[i], cols[j]] = [cols[j], cols[i]];
  return { ...spec, columns: cols };
}

/** Changes a column; an aggregation the column's type can't take is ignored, and sorting is on one column at a time. */
export function setColumn(spec: ReportSpec, id: string, change: Partial<Pick<ReportColumn, 'caption' | 'aggregation' | 'summary' | 'sort'>>): ReportSpec {
  const col = spec.columns.find((c) => c.id === id);
  if (!col) return spec;
  if (change.aggregation && !aggregationsFor(col.dataType).includes(change.aggregation as Aggregation)) return spec;
  return {
    ...spec,
    columns: spec.columns.map((c) => (c.id === id ? { ...c, ...change } : change.sort ? { ...c, sort: undefined } : c)),
  };
}

/** Groups the table by a field, with a total line per group; the field leaves the columns (it heads each group). */
export function addGroup(spec: ReportSpec, f: ModelField): ReportSpec {
  if (spec.groups.some((g) => g.column === f.id)) return spec;
  const group: ReportGroup = { id: nextId('g', spec.groups), column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType, sort: 'ASC', showSummary: true };
  return { ...spec, groups: [...spec.groups, group], columns: spec.columns.filter((c) => c.column !== f.id) };
}

export const removeGroup = (spec: ReportSpec, id: string): ReportSpec => ({ ...spec, groups: spec.groups.filter((g) => g.id !== id) });

export const setGroup = (spec: ReportSpec, id: string, change: Partial<Pick<ReportGroup, 'sort' | 'showSummary'>>): ReportSpec => ({
  ...spec,
  groups: spec.groups.map((g) => (g.id === id ? { ...g, ...change } : g)),
});

/** A filter on a field, with the first operator its type allows; values are added in the builder. */
export function addFilter(spec: ReportSpec, f: ModelField): ReportSpec {
  const filter: ReportFilter = { id: nextId('f', spec.filters), column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType, op: opsFor(f.dataType)[0] as ReportFilter['op'], values: [] };
  return { ...spec, filters: [...spec.filters, filter] };
}

export const setFilter = (spec: ReportSpec, id: string, change: Partial<Pick<ReportFilter, 'op' | 'values'>>): ReportSpec => ({
  ...spec,
  filters: spec.filters.map((f) => (f.id === id ? { ...f, ...change } : f)),
});

export const removeFilter = (spec: ReportSpec, id: string): ReportSpec => ({ ...spec, filters: spec.filters.filter((f) => f.id !== id) });

/** Values typed into a filter: comma-separated, trimmed, blanks dropped. */
export const parseValues = (text: string) => text.split(',').map((v) => v.trim()).filter(Boolean);

/** The table's row limit, within the server's cap. */
export const setRowLimit = (spec: ReportSpec, n: number): ReportSpec => ({
  ...spec,
  options: { ...spec.options, rowLimit: Math.max(1, Math.min(TABLE_CAP, Math.round(Number.isFinite(n) ? n : TABLE_CAP))) },
});

/** What's wrong with the table before it can be added, or null. */
export function tableProblem(spec: ReportSpec): string | null {
  if (!spec.columns.length) return t('checks.addColumn');
  const empty = spec.filters.find((f) => f.op !== 'IS_NULL' && f.op !== 'NOT_NULL' && !f.values.length);
  if (empty) return t('checks.filterValue', { field: empty.caption });
  return null;
}

export const SUMMARIES: SummaryType[] = ['NONE', 'SUM', 'AVERAGE', 'COUNT', 'MINIMUM', 'MAXIMUM'];

// ---------- number and conditional formats (CWBA-307) ----------

/** Colours offered for rules: fixed hex values, so nothing else reaches a style. */
export const RULE_COLORS = {
  red: { text: '#b42318', fill: '#fde2e1' },
  amber: { text: '#9a5b00', fill: '#fdf0d5' },
  green: { text: '#256c35', fill: '#dff3e3' },
  blue: { text: '#1d4f91', fill: '#dceafb' },
} as const;
export type RuleColor = keyof typeof RULE_COLORS;
export const SCALES = {
  'Red → green': { low: '#fde2e1', high: '#c8e6c9' },
  'Green → red': { low: '#c8e6c9', high: '#fde2e1' },
  'White → blue': { low: '#ffffff', high: '#9ecae1' },
} as const;
export const BAR_COLORS = { Blue: '#9ecae1', Green: '#a1d99b', Amber: '#fdd49e' } as const;

const nextRuleId = (c: ReportColumn) => `r${(c.rules?.length ?? 0) + 1}${Date.now().toString(36).slice(-3)}`;

export function setFormat(spec: ReportSpec, id: string, format: ReportColumn['format'] | undefined): ReportSpec {
  return { ...spec, columns: spec.columns.map((c) => (c.id === id ? { ...c, format } : c)) };
}

export function addRule(spec: ReportSpec, id: string, rule: Omit<CondRule, 'id'>): ReportSpec {
  return { ...spec, columns: spec.columns.map((c) => (c.id === id ? { ...c, rules: [...(c.rules ?? []), { ...rule, id: nextRuleId(c) }].slice(0, MAX_RULES) } : c)) };
}

export function removeRule(spec: ReportSpec, id: string, ruleId: string): ReportSpec {
  return { ...spec, columns: spec.columns.map((c) => (c.id === id ? { ...c, rules: (c.rules ?? []).filter((r) => r.id !== ruleId) } : c)) };
}

export const MAX_RULES = 10;

/** A rule in words, for the builder's list. */
export function describeRule(r: CondRule): string {
  const sym: Record<string, string> = { GT: '>', GTE: '≥', LT: '<', LTE: '≤', EQ: '=', NEQ: '≠' };
  if (r.kind === 'value') return r.op === 'BETWEEN' ? t('formats.rule.between', { from: r.values?.[0], to: r.values?.[1] }) : t('formats.rule.compare', { op: sym[r.op ?? 'GT'] ?? r.op, value: r.values?.[0] });
  if (r.kind === 'rank') return t(r.rank?.dir === 'bottom' ? (r.rank?.percent ? 'formats.rule.bottomPct' : 'formats.rule.bottom') : r.rank?.percent ? 'formats.rule.topPct' : 'formats.rule.top', { n: r.rank?.n });
  if (r.kind === 'scale') return t('formats.rule.scale');
  if (r.kind === 'bar') return t('formats.rule.bars');
  return t('formats.rule.arrows');
}
