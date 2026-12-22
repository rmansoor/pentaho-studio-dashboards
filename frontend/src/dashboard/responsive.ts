import { dashboardTexts as t } from '../i18n/dashboard';
import type { DashboardBreakpoint, DashboardLayoutItem, DashboardPage, DashboardSpec } from '@studio/common/lib/types';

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
  const type = new Map(spec.widgets.map((w) => [w.id, w.type]));
  const keep = (it: DashboardLayoutItem) => type.has(it.i) && !(bp === 'sm' && isSheetWidget(type.get(it.i)!));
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
