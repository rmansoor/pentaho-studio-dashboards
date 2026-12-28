/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describeChart } from '@studio/common/analyzer/describe';
import { CHART_TYPES } from '@studio/common/lib/chart';
import type { PivotModel } from '@studio/common/lib/pivot';
import type { DashboardLayoutItem } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/*
 * Accessibility (CWBA-167): what a screen reader is told about a chart widget, and moving and resizing widgets with
 * the keyboard in edit mode.
 */

/** Views that are drawn (a canvas says nothing to a screen reader); tables and tiles are read as they are. */
export const isDrawn = (view: string | undefined) => !!view && view !== 'table' && view !== 'kpi';

/** A chart's data rows as describeChart reads them: one label per data row, a series per column. */
export function modelTable(model: PivotModel): { labels: string[]; series: { name: string; values: (number | null)[]; formatted: (string | null)[] }[] } {
  const rows = model.rows.filter((r) => r.kind === 'data');
  return {
    labels: rows.map((r) => r.headers.map((h) => h.caption).join(' · ')),
    series: model.columns.map((c, j) => ({
      name: [...c.path.map((p) => p.caption), c.measure.caption].filter(Boolean).join(' / '),
      values: rows.map((r) => r.values[j] ?? null),
      formatted: rows.map((r) => r.formatted[j] ?? null),
    })),
  };
}

/** The screen-reader summary of a chart widget, or null for a table or tiles. */
export function chartSummary(view: string | undefined, title: string, model: PivotModel | null | undefined): string | null {
  if (!isDrawn(view) || !model) return null;
  const type = CHART_TYPES.find((c) => c.id === view)?.label ?? view!;
  return describeChart({ type, title, ...modelTable(model), trend: /line|area|spark/i.test(view!) });
}

export type ArrowKey = 'ArrowLeft' | 'ArrowRight' | 'ArrowUp' | 'ArrowDown';
export const isArrow = (k: string): k is ArrowKey => k === 'ArrowLeft' || k === 'ArrowRight' || k === 'ArrowUp' || k === 'ArrowDown';

/**
 * One widget moved (or, with `resize`, resized) by one grid step: the layout to store, or null when it is already at
 * the edge. Widgets stay inside the grid's columns and keep at least the grid's smallest size.
 */
export function nudge(items: DashboardLayoutItem[], id: string, key: ArrowKey, resize: boolean, cols: number, min = { w: 2, h: 2 }): DashboardLayoutItem[] | null {
  const it = items.find((x) => x.i === id);
  if (!it) return null;
  const dx = key === 'ArrowRight' ? 1 : key === 'ArrowLeft' ? -1 : 0;
  const dy = key === 'ArrowDown' ? 1 : key === 'ArrowUp' ? -1 : 0;
  const next = { ...it };
  let swapped: DashboardLayoutItem | null = null;
  if (resize) {
    next.w = Math.max(Math.min(min.w, cols), Math.min(cols - it.x, it.w + dx));
    next.h = Math.max(min.h, it.h + dy);
  } else {
    next.x = Math.max(0, Math.min(cols - it.w, it.x + dx));
    next.y = Math.max(0, it.y + dy);
    // up or down into a touching widget: the two change places, as dragging would (the grid packs widgets upwards)
    const overlaps = (o: DashboardLayoutItem) => o.i !== id && o.x < it.x + it.w && it.x < o.x + o.w;
    const touching = dy < 0 ? items.find((o) => overlaps(o) && o.y + o.h === it.y) : dy > 0 ? items.find((o) => overlaps(o) && o.y === it.y + it.h) : undefined;
    if (touching && dy < 0) {
      next.y = touching.y;
      swapped = { ...touching, y: touching.y + it.h };
    } else if (touching && dy > 0) {
      next.y = it.y + touching.h;
      swapped = { ...touching, y: it.y };
    }
  }
  if (next.x === it.x && next.y === it.y && next.w === it.w && next.h === it.h) return null;
  return items.map((x) => (x.i === id ? next : swapped && x.i === swapped.i ? swapped : x));
}

/** What a screen reader hears after a keyboard move or resize. */
export const placeText = (title: string, it: DashboardLayoutItem, resized: boolean) =>
  resized ? t('a11y.resized', { title, w: it.w, h: it.h }) : t('a11y.moved', { title, column: it.x + 1, row: it.y + 1 });
