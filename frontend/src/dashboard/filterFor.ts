/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { BindingTarget, CubeMeta, DashboardSpec, DashboardWidget, MetaModel, PromptControl, PromptSource } from '@studio/common/lib/types';
import { addWidget } from './spec';
import { paramTypeFor } from './dates';

/**
 * "Add a filter for…" (CWBA-203): what a dashboard can be filtered by, worked out from its own widgets' sources (the
 * levels of their cubes, the columns of their models), and the one step that adds such a filter: a parameter, a
 * filter control for it, and a listener on every widget whose source has that level or column. Nobody types a name.
 */

/** A data widget's source, with its metadata once loaded. */
export type WidgetSource =
  | { kind: 'olap'; widgetId: string; catalog: string; cube: string; meta: CubeMeta }
  | { kind: 'meta'; widgetId: string; domain: string; model: string; meta: MetaModel };

export interface FilterCandidate {
  key: string;
  /** The cube or model it comes from, for grouping. */
  group: string;
  /** "Territory": the parameter's label. */
  caption: string;
  /** "Markets › Territory". */
  path: string;
  target: BindingTarget;
  source: PromptSource;
  control: PromptControl;
  multi: boolean;
  /** Parameters that already filter this level or column somewhere. */
  existing: string[];
}

const norm = (s: string) => s.trim().toLowerCase();

function olapCandidates(s: Extract<WidgetSource, { kind: 'olap' }>): Omit<FilterCandidate, 'existing'>[] {
  return s.meta.dimensions
    .filter((d) => !/measure/i.test(d.type))
    .flatMap((d) =>
      d.hierarchies.flatMap((h) =>
        h.levels
          .filter((l) => !(h.hasAll && l.depth === 0) && l.name !== '(All)')
          .map((l) => ({
            key: `o|${s.catalog}|${s.cube}|${l.uniqueName}`,
            group: s.meta.caption || s.cube,
            caption: l.caption,
            path: `${d.caption} › ${l.caption}`,
            target: { kind: 'olapLevel' as const, level: l.uniqueName, hierarchy: h.uniqueName, caption: `${d.caption} › ${l.caption}` },
            source: { type: 'olap' as const, catalog: s.catalog, cube: s.cube, level: l.uniqueName, hierarchy: h.uniqueName },
            control: 'dropdown' as const,
            multi: true,
          })),
      ),
    );
}

function metaControl(dataType: string): { control: PromptControl; multi: boolean } {
  if (/DATE|TIME/i.test(dataType)) return { control: 'dateRange', multi: false };
  if (/NUMERIC|NUMBER|INT|DECIMAL|DOUBLE|FLOAT/i.test(dataType)) return { control: 'number', multi: false };
  return { control: 'dropdown', multi: true };
}

function metaCandidates(s: Extract<WidgetSource, { kind: 'meta' }>): Omit<FilterCandidate, 'existing'>[] {
  return s.meta.categories.flatMap((c) =>
    c.columns.map((col) => ({
      key: `m|${s.domain}|${s.model}|${col.id}`,
      group: s.meta.name || s.model,
      caption: col.name,
      path: `${c.name} › ${col.name}`,
      target: { kind: 'metaColumn' as const, column: col.id, category: c.id, caption: `${c.name} › ${col.name}`, dataType: col.dataType },
      source: { type: 'meta' as const, domain: s.domain, model: s.model, column: col.id, category: c.id },
      ...metaControl(col.dataType),
    })),
  );
}

const sameTarget = (a: BindingTarget, b: BindingTarget) => (a.kind === 'olapLevel' && b.kind === 'olapLevel' ? a.level === b.level : a.kind === 'metaColumn' && b.kind === 'metaColumn' ? a.column === b.column : false);

/** Everything the dashboard's widgets can be filtered by, once per cube level or model column. */
export function filterCandidates(spec: DashboardSpec, sources: WidgetSource[]): FilterCandidate[] {
  const seen = new Map<string, Omit<FilterCandidate, 'existing'>>();
  for (const s of sources) for (const c of s.kind === 'olap' ? olapCandidates(s) : metaCandidates(s)) if (!seen.has(c.key)) seen.set(c.key, c);
  return [...seen.values()].map((c) => ({
    ...c,
    existing: [...new Set(spec.widgets.flatMap((w) => (w.bindings ?? []).filter((b) => sameTarget(b.target, c.target)).map((b) => b.parameter)))],
  }));
}

/**
 * The widgets a filter can reach, each with its own target: the same level or column in its source; else a level
 * with the same unique name in another cube; else a level or column with the same caption (matched by caption,
 * CWBA-141), so one Territory filter covers an analysis and a report.
 */
export function reachableWidgets(c: FilterCandidate, sources: WidgetSource[]): { widgetId: string; target: BindingTarget; how: 'same' | 'caption' }[] {
  const out: { widgetId: string; target: BindingTarget; how: 'same' | 'caption' }[] = [];
  for (const s of sources) {
    const own = s.kind === 'olap' ? olapCandidates(s) : metaCandidates(s);
    const same = own.find((o) => sameTarget(o.target, c.target));
    if (same) {
      out.push({ widgetId: s.widgetId, target: same.target, how: 'same' });
      continue;
    }
    const byCaption = own.find((o) => norm(o.caption) === norm(c.caption) && o.control === c.control);
    if (byCaption) out.push({ widgetId: s.widgetId, target: byCaption.target, how: 'caption' });
  }
  return out;
}

/**
 * Connects widgets to a filter the dashboard already has (CWBA-204), instead of adding a second one for the same
 * level or column. Widgets already listening to it are left as they are.
 */
export function bindToExisting(spec: DashboardSpec, parameter: string, binds: { widgetId: string; target: BindingTarget }[]): DashboardSpec {
  const chosen = new Map(binds.map((b) => [b.widgetId, b.target]));
  return {
    ...spec,
    widgets: spec.widgets.map((w) =>
      chosen.has(w.id) && !(w.bindings ?? []).some((b) => b.parameter === parameter) ? { ...w, bindings: [...(w.bindings ?? []), { parameter, target: chosen.get(w.id)! }] } : w,
    ),
  };
}

/** A parameter name from a caption: "Product Line" → product_line, unique in the dashboard. */
export function paramNameFor(spec: DashboardSpec, caption: string): string {
  const base = (caption.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '') || 'filter').replace(/^(\d)/, 'f_$1').slice(0, 40);
  const taken = new Set(spec.parameters.map((p) => p.name.toLowerCase()));
  let name = base;
  for (let i = 2; taken.has(name.toLowerCase()); i++) name = `${base}_${i}`;
  return name;
}

const FILTER_SIZE = { w: 4, h: 2 };

/**
 * Adds the filter: the parameter (labelled with the caption), a filter control at the top of the page (beside other
 * filters in the first row when there's room, else above everything), and the chosen widgets listening to it.
 */
export function addFilterFor(spec: DashboardSpec, c: FilterCandidate, binds: { widgetId: string; target: BindingTarget }[], pageId = spec.pages[0].id): { spec: DashboardSpec; parameter: string; widget: DashboardWidget } {
  const name = paramNameFor(spec, c.caption);
  const added = addWidget(
    spec,
    { type: 'prompt', title: c.caption, showTitle: true, prompt: { parameter: name, control: c.control, multi: c.multi, source: c.source } },
    FILTER_SIZE,
    pageId,
  );
  let next = added.spec;
  // to the top of the page
  next = {
    ...next,
    pages: next.pages.map((p) => {
      if (p.id !== pageId) return p;
      const others = p.layouts.lg.filter((it) => it.i !== added.widget.id);
      const isFilter = (id: string) => next.widgets.find((w) => w.id === id)?.type === 'prompt';
      const firstRow = others.filter((it) => it.y === 0);
      const used = firstRow.reduce((n, it) => Math.max(n, it.x + it.w), 0);
      const fits = firstRow.length > 0 && firstRow.every((it) => isFilter(it.i) && it.h === FILTER_SIZE.h) && used + FILTER_SIZE.w <= 12;
      const lg = fits
        ? [...others, { i: added.widget.id, x: used, y: 0, ...FILTER_SIZE }]
        : [{ i: added.widget.id, x: 0, y: 0, ...FILTER_SIZE }, ...others.map((it) => ({ ...it, y: it.y + FILTER_SIZE.h }))];
      return { ...p, layouts: { ...p.layouts, lg } };
    }),
  };
  const chosen = new Map(binds.map((b) => [b.widgetId, b.target]));
  next = {
    ...next,
    parameters: [...next.parameters, { name, label: c.caption, type: paramTypeFor(c.control), defaults: [] }],
    widgets: next.widgets.map((w) => (chosen.has(w.id) ? { ...w, bindings: [...(w.bindings ?? []), { parameter: name, target: chosen.get(w.id)! }] } : w)),
  };
  return { spec: next, parameter: name, widget: added.widget };
}
