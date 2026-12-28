/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { uid } from '@studio/common/lib/history';
import type { DashboardContainer, DashboardLayoutItem, DashboardPage, DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Pages, sections and containers (CWBA-150). A dashboard has several pages, shown as tabs, all under one filter bar.
 * A section widget is a heading that can fold away the widgets below it (down to the next section). A container
 * widget holds other widgets in its own grid, as a titled card or a set of tabs; those widgets are on no page layout.
 */

const bottom = (items: DashboardLayoutItem[]) => items.reduce((m, it) => Math.max(m, it.y + it.h), 0);
const DEFAULT_SIZE = { w: 6, h: 6 };

/** A new, empty page at the end; returns the dashboard and the page's id. */
export function addPage(spec: DashboardSpec, title?: string): { spec: DashboardSpec; pageId: string } {
  const page: DashboardPage = { id: uid('p'), title: title ?? t('defaults.page', { n: spec.pages.length + 1 }), layouts: { lg: [] } };
  return { spec: { ...spec, pages: [...spec.pages, page] }, pageId: page.id };
}

export function renamePage(spec: DashboardSpec, pageId: string, title: string): DashboardSpec {
  const t = title.trim();
  if (!t) return spec;
  return { ...spec, pages: spec.pages.map((p) => (p.id === pageId ? { ...p, title: t } : p)) };
}

/** The page moved one place left (-1) or right (+1). */
export function movePage(spec: DashboardSpec, pageId: string, dir: -1 | 1): DashboardSpec {
  const i = spec.pages.findIndex((p) => p.id === pageId);
  const j = i + dir;
  if (i < 0 || j < 0 || j >= spec.pages.length) return spec;
  const pages = [...spec.pages];
  [pages[i], pages[j]] = [pages[j], pages[i]];
  return { ...spec, pages };
}

/**
 * The page removed. Its widgets aren't lost: they move to the bottom of the page before it (or after it, for the
 * first page), in their desktop sizes. The last page can't be removed.
 */
export function deletePage(spec: DashboardSpec, pageId: string): DashboardSpec {
  const i = spec.pages.findIndex((p) => p.id === pageId);
  if (i < 0 || spec.pages.length < 2) return spec;
  const gone = spec.pages[i];
  const target = spec.pages[i > 0 ? i - 1 : 1];
  const at = bottom(target.layouts.lg);
  const moved = gone.layouts.lg.map((it) => ({ ...it, y: it.y + at }));
  const pages = spec.pages
    .filter((p) => p.id !== pageId)
    .map((p) => (p.id === target.id ? { ...p, layouts: { ...p.layouts, lg: [...p.layouts.lg, ...moved] } } : p));
  return { ...spec, pages };
}

/** Where a widget sits: a page (by id) or a container's tab. */
export type WidgetHome = { kind: 'page'; pageId: string } | { kind: 'container'; containerId: string; tabId: string } | null;

export function homeOf(spec: DashboardSpec, widgetId: string): WidgetHome {
  for (const w of spec.widgets) {
    for (const t of w.container?.tabs ?? []) if (t.layout.some((it) => it.i === widgetId)) return { kind: 'container', containerId: w.id, tabId: t.id };
  }
  const p = spec.pages.find((pg) => pg.layouts.lg.some((it) => it.i === widgetId));
  return p ? { kind: 'page', pageId: p.id } : null;
}

/** The widget's desktop place wherever it is, and the dashboard with it taken out of every page and container. */
function detach(spec: DashboardSpec, widgetId: string): { spec: DashboardSpec; size: { w: number; h: number } } {
  let size = DEFAULT_SIZE;
  const pages = spec.pages.map((p) => {
    const it = p.layouts.lg.find((x) => x.i === widgetId);
    if (it) size = { w: it.w, h: it.h };
    const layouts = Object.fromEntries(Object.entries(p.layouts).map(([bp, items]) => [bp, (items ?? []).filter((x) => x.i !== widgetId)]));
    return { ...p, layouts: layouts as DashboardPage['layouts'] };
  });
  const widgets = spec.widgets.map((w) => {
    if (!w.container) return w;
    let touched = false;
    const tabs = w.container.tabs.map((t) => {
      const it = t.layout.find((x) => x.i === widgetId);
      if (!it) return t;
      touched = true;
      size = { w: it.w, h: it.h };
      return { ...t, layout: t.layout.filter((x) => x.i !== widgetId) };
    });
    return touched ? { ...w, container: { ...w.container, tabs } } : w;
  });
  return { spec: { ...spec, pages, widgets }, size };
}

/** The widget moved to the bottom of a page, in its desktop size. */
export function moveToPage(spec: DashboardSpec, widgetId: string, pageId: string): DashboardSpec {
  if (!spec.pages.some((p) => p.id === pageId) || !spec.widgets.some((w) => w.id === widgetId)) return spec;
  const { spec: out, size } = detach(spec, widgetId);
  return {
    ...out,
    pages: out.pages.map((p) => (p.id === pageId ? { ...p, layouts: { ...p.layouts, lg: [...p.layouts.lg, { i: widgetId, x: 0, y: bottom(p.layouts.lg), ...size }] } } : p)),
  };
}

/** The widget moved into a container's tab, at its bottom. Containers and sections don't go into containers. */
export function moveToContainer(spec: DashboardSpec, widgetId: string, containerId: string, tabId: string): DashboardSpec {
  const w = spec.widgets.find((x) => x.id === widgetId);
  const c = spec.widgets.find((x) => x.id === containerId);
  if (!w || !c?.container || w.type === 'container' || w.type === 'section' || !c.container.tabs.some((t) => t.id === tabId)) return spec;
  const { spec: out, size } = detach(spec, widgetId);
  return {
    ...out,
    widgets: out.widgets.map((x) =>
      x.id === containerId && x.container
        ? { ...x, container: { ...x.container, tabs: x.container.tabs.map((t) => (t.id === tabId ? { ...t, layout: [...t.layout, { i: widgetId, x: 0, y: bottom(t.layout), w: Math.min(12, size.w), h: size.h }] } : t)) } }
        : x,
    ),
  };
}

/** A new container's content: one tab, shown as a card. */
export const newContainer = (): DashboardContainer => ({ style: 'card', tabs: [{ id: uid('t'), title: t('defaults.tab', { n: 1 }), layout: [] }] });

/**
 * A container's tabs renamed, added or removed from a list of titles (one per tab, in order). Widgets on a removed
 * tab move to the first tab, so nothing is lost.
 */
export function setTabs(container: DashboardContainer, titles: string[]): DashboardContainer {
  const names = titles.map((t) => t.trim()).filter(Boolean);
  if (!names.length) names.push(t('defaults.tab', { n: 1 }));
  const tabs = names.map((title, i) => (container.tabs[i] ? { ...container.tabs[i], title } : { id: uid('t'), title, layout: [] }));
  const dropped = container.tabs.slice(names.length).flatMap((t) => t.layout);
  if (dropped.length) {
    const at = bottom(tabs[0].layout);
    tabs[0] = { ...tabs[0], layout: [...tabs[0].layout, ...dropped.map((it, k) => ({ ...it, x: 0, y: at + k * it.h }))] };
  }
  return { ...container, tabs };
}

/** A container tab's arrangement stored (same object when nothing moved). */
export function setTabLayout(spec: DashboardSpec, containerId: string, tabId: string, items: DashboardLayoutItem[]): DashboardSpec {
  const c = spec.widgets.find((w) => w.id === containerId)?.container;
  const tab = c?.tabs.find((t) => t.id === tabId);
  if (!c || !tab) return spec;
  const same = tab.layout.length === items.length && items.every((it) => tab.layout.some((x) => x.i === it.i && x.x === it.x && x.y === it.y && x.w === it.w && x.h === it.h));
  if (same) return spec;
  const clean = items.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }));
  return { ...spec, widgets: spec.widgets.map((w) => (w.id === containerId && w.container ? { ...w, container: { ...w.container, tabs: w.container.tabs.map((t) => (t.id === tabId ? { ...t, layout: clean } : t)) } } : w)) };
}

/**
 * The widgets a folded section hides: those below it on the layout, down to the next section. `collapsed` holds the
 * ids of the folded sections.
 */
export function hiddenBySections(items: DashboardLayoutItem[], widgets: Pick<DashboardWidget, 'id' | 'type'>[], collapsed: ReadonlySet<string>): Set<string> {
  const type = new Map(widgets.map((w) => [w.id, w.type]));
  const sections = items.filter((it) => type.get(it.i) === 'section').sort((a, b) => a.y - b.y);
  const hidden = new Set<string>();
  sections.forEach((s, k) => {
    if (!collapsed.has(s.i)) return;
    const from = s.y + s.h;
    const to = sections[k + 1]?.y ?? Infinity;
    for (const it of items) if (it.i !== s.i && it.y >= from && it.y < to && type.get(it.i) !== 'section') hidden.add(it.i);
  });
  return hidden;
}

/** The page named in the address bar (`page=<id>`), if the dashboard has it. */
export function pageFromHash(hash: string, spec: Pick<DashboardSpec, 'pages'>): string | null {
  const id = new URLSearchParams(hash.replace(/^#/, '')).get('page');
  return id && spec.pages.some((p) => p.id === id) ? id : null;
}

/** The hash with `page=<id>` set, or removed for the first page. */
export function withPageInHash(hash: string, pageId: string, firstPageId: string): string {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  if (pageId === firstPageId) hs.delete('page');
  else hs.set('page', pageId);
  // as writeUrlParams does: member names stay readable in a shared link
  const s = hs.toString().replace(/%5B/gi, '[').replace(/%5D/gi, ']').replace(/%3A/gi, ':').replace(/%7C/gi, '|');
  return s ? `#${s}` : '';
}
