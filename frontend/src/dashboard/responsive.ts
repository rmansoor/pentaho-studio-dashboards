/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { dashboardTexts as t } from '../i18n/dashboard';
import type { DashboardBreakpoint, DashboardLayoutItem, DashboardPage, DashboardSpec, DashboardWidget } from '@studio/common/lib/types';

/**
 * Desktop, tablet and phone layouts (CWBA-149). Each page has its desktop (lg) arrangement; the tablet (md) and phone
 * (sm) ones are worked out from it, widgets stacked in reading order, until the designer rearranges that device in
 * edit mode, which stores its own arrangement. On a phone, filter widgets leave the grid for a filter sheet.
 */

/** Grid columns per device. */
export const COLS: Record<DashboardBreakpoint, number> = { lg: 12, md: 6, sm: 2 };

/** The width the edit-mode device toggle previews each device at, in px (desktop: the full width). */
export const DEVICE_WIDTH: Record<DashboardBreakpoint, number | null> = { lg: null, md: 768, sm: 390 };

/** Device names, in the current language. */
export const DEVICE_LABEL: Record<DashboardBreakpoint, () => string> = { lg: () => t('device.lg'), md: () => t('device.md'), sm: () => t('device.sm') };

/** The device a dashboard this wide shows: phone under 600 px, tablet under 1000 px, else desktop. */
export function breakpointFor(width: number): DashboardBreakpoint {
  if (width < 600) return 'sm';
  if (width < 1000) return 'md';
  return 'lg';
}

/** Widget types that go into the filter sheet on a phone instead of the grid. */
export const isSheetWidget = (type: string) => type === 'prompt';

/**
 * A filter bar (CWBA-849): a card container with one tab that holds only prompts drawn with their label beside the box.
 * It is drawn as one compact row, and on a phone its filters go into the filter sheet like loose ones.
 */
export function isFilterBar(w: DashboardWidget, byId: ReadonlyMap<string, DashboardWidget>): boolean {
  const c = w.type === 'container' ? w.container : undefined;
  if (!c || c.style !== 'card' || c.tabs.length !== 1) return false;
  const items = c.tabs[0].layout.filter((it) => byId.has(it.i));
  return items.length > 0 && items.every((it) => { const p = byId.get(it.i)!; return p.type === 'prompt' && !!p.prompt?.inline; });
}

/** Widgets that may be one grid row high: section headings, filters beside their label, and filter bars. */
export const oneRow = (w: DashboardWidget, byId: ReadonlyMap<string, DashboardWidget>) =>
  w.type === 'section' || (w.type === 'prompt' && !!w.prompt?.inline) || isFilterBar(w, byId);

/** A filter bar's prompts in reading order. */
export function barPrompts(w: DashboardWidget, byId: ReadonlyMap<string, DashboardWidget>): { widget: DashboardWidget; w: number }[] {
  const items = [...(w.container?.tabs[0]?.layout ?? [])].sort((a, b) => a.y - b.y || a.x - b.x);
  return items.flatMap((it) => { const x = byId.get(it.i); return x ? [{ widget: x, w: it.w }] : []; });
}

/** The filters a page widget puts in the phone's filter sheet: itself for a prompt, a filter bar's prompts, else none. */
export function sheetFilters(w: DashboardWidget, byId: ReadonlyMap<string, DashboardWidget>): DashboardWidget[] {
  if (isSheetWidget(w.type)) return [w];
  return isFilterBar(w, byId) ? barPrompts(w, byId).map((x) => x.widget) : [];
}

const readingOrder = (a: DashboardLayoutItem, b: DashboardLayoutItem) => a.y - b.y || a.x - b.x;

/**
 * A tablet or phone arrangement worked out from the desktop one, in reading order (top to bottom, left to right).
 * Tablet: half the desktop width (at least half the screen, at most all of it), filled left to right. Phone: one
 * widget per row, full width. Heights are kept, so charts keep their proportions as rows.
 */
export function autoLayout(lg: DashboardLayoutItem[], bp: Exclude<DashboardBreakpoint, 'lg'>): DashboardLayoutItem[] {
  const cols = COLS[bp];
  const out: DashboardLayoutItem[] = [];
  let x = 0;
  let y = 0;
  let rowH = 0;
  for (const it of [...lg].sort(readingOrder)) {
    const w = bp === 'sm' ? cols : Math.min(cols, Math.max(cols / 2, Math.round(it.w / 2)));
    if (x + w > cols) {
      y += rowH;
      x = 0;
      rowH = 0;
    }
    out.push({ i: it.i, x, y, w, h: it.h });
    x += w;
    rowH = Math.max(rowH, it.h);
  }
  return out;
}

/**
 * A page's arrangement on a device. Desktop: as stored. Tablet and phone: the stored arrangement when the designer
 * made one (widgets added since go below it, in their automatic places), else the automatic one. On a phone, filter
 * widgets are left out (they go into the filter sheet).
 */
export function layoutFor(spec: Pick<DashboardSpec, 'widgets'>, page: DashboardPage, bp: DashboardBreakpoint): DashboardLayoutItem[] {
  if (bp === 'lg') return page.layouts.lg;
  const byId = new Map(spec.widgets.map((w) => [w.id, w]));
  const keep = (it: DashboardLayoutItem) => byId.has(it.i) && !(bp === 'sm' && sheetFilters(byId.get(it.i)!, byId).length > 0);
  const lg = page.layouts.lg.filter(keep);
  const stored = page.layouts[bp]?.filter(keep);
  if (!stored?.length) return autoLayout(lg, bp);
  const placed = new Set(stored.map((it) => it.i));
  const missing = lg.filter((it) => !placed.has(it.i));
  if (!missing.length) return stored;
  const below = stored.reduce((m, it) => Math.max(m, it.y + it.h), 0);
  return [...stored, ...autoLayout(missing, bp).map((it) => ({ ...it, y: it.y + below }))];
}

/** Whether the designer arranged this device themselves (desktop always counts as arranged). */
export const isCustomLayout = (page: DashboardPage, bp: DashboardBreakpoint) => bp === 'lg' || !!page.layouts[bp]?.length;

/** The page back on the automatic arrangement for a device (tablet or phone). */
export function resetLayout(spec: DashboardSpec, pageId: string, bp: Exclude<DashboardBreakpoint, 'lg'>): DashboardSpec {
  return {
    ...spec,
    pages: spec.pages.map((p) => {
      if (p.id !== pageId || !p.layouts[bp]) return p;
      const { [bp]: _gone, ...layouts } = p.layouts;
      return { ...p, layouts: layouts as DashboardPage['layouts'] };
    }),
  };
}
