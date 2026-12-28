/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { uid } from '@studio/common/lib/history';
import type {
  DashboardBreakpoint,
  DashboardLayoutItem,
  DashboardPage,
  DashboardParameter,
  DashboardSpec,
  DashboardSpecV1,
  DashboardWidget,
} from '@studio/common/lib/types';
import { layoutFor } from './responsive';
import { cleanFormats, inlineOk } from './inline';
import { moveToPage } from './pages';
import { dashboardTexts as t } from '../i18n/dashboard';

/** The .xboard format this build writes. Older files are upgraded by migrateDashboard as they are opened. */
export const DASHBOARD_VERSION = 2;

const BREAKPOINTS: DashboardBreakpoint[] = ['lg', 'md', 'sm'];

export function newDashboard(): DashboardSpec {
  return {
    version: 2,
    kind: 'dashboard',
    title: t('defaults.untitled'),
    theme: 'light',
    rowHeight: 40,
    pages: [newPage(1)],
    widgets: [],
    parameters: [],
  };
}

function newPage(n: number): DashboardPage {
  return { id: n === 1 ? 'p1' : uid('p'), title: t('defaults.page', { n }), layouts: { lg: [] } };
}

/**
 * Reads any .xboard document and returns it in the current format.
 * Version 1 (widgets carry x/y/w/h) becomes one page whose `lg` layout is the old grid, with every parameter
 * typed `members`. Version 2 documents are repaired where a hand edit or an older build left them inconsistent.
 * Throws for documents that are not dashboards or were written by a newer build.
 */
export function migrateDashboard(raw: unknown): DashboardSpec {
  if (!raw || typeof raw !== 'object' || (raw as { kind?: unknown }).kind !== 'dashboard') {
    throw new Error(t('spec.notDashboard'));
  }
  const version = (raw as { version?: unknown }).version ?? 1;
  if (version === 1) return fromV1(raw as DashboardSpecV1);
  if (version === 2) return repair(raw as DashboardSpec);
  if (typeof version === 'number' && version > DASHBOARD_VERSION) {
    throw new Error(t('spec.newer', { version: String(version) }));
  }
  throw new Error(t('spec.unknown', { version: String(version) }));
}

function fromV1(s: DashboardSpecV1): DashboardSpec {
  const oldWidgets = Array.isArray(s.widgets) ? s.widgets : [];
  const lg: DashboardLayoutItem[] = oldWidgets.map((wd) => ({
    i: wd.id,
    x: num(wd.x, 0),
    y: num(wd.y, 0),
    w: num(wd.w, 6),
    h: num(wd.h, 6),
  }));
  const widgets: DashboardWidget[] = oldWidgets.map((wd) => {
    const { x: _x, y: _y, w: _w, h: _h, ...rest } = wd;
    return rest;
  });
  const { widgets: _old, parameters, version: _v, ...rest } = s;
  return repair({
    ...rest,
    version: 2,
    pages: [{ id: 'p1', title: 'Page 1', layouts: { lg } }],
    widgets,
    parameters: (parameters ?? []).map((p) => ({ ...p, type: 'members' as const })),
  });
}

/**
 * Makes a version 2 document consistent: at least one page; layout items only for widgets that exist, each widget
 * placed once per breakpoint and on one page only (the first that holds it); unplaced widgets added at the bottom of
 * the first page; parameters typed.
 */
/** A widget has a file or a definition kept in the dashboard (CWBA-299), not both; a malformed definition is dropped. */
function keepInline(w: DashboardWidget): DashboardWidget {
  if (w.query === undefined) return w;
  if (w.path || !inlineOk(w.query)) {
    const { query: _q, ...rest } = w;
    return rest;
  }
  // a table's formats are kept only as far as they're valid (CWBA-307)
  if (w.query.kind === 'report') return { ...w, query: { ...w.query, spec: cleanFormats(w.query.spec) } };
  return w;
}

function repair(s: DashboardSpec): DashboardSpec {
  const ids = new Set((Array.isArray(s.widgets) ? s.widgets : []).map((w) => w.id));
  const owner = new Map<string, string>(); // widget id -> page id (or 'container:<id>'), from the lg layouts
  // containers claim their widgets first (CWBA-150): each once, never a container or section, never itself
  const types = new Map((Array.isArray(s.widgets) ? s.widgets : []).map((w) => [w.id, w.type]));
  const widgets = (Array.isArray(s.widgets) ? s.widgets : []).map(keepInline).map((w) => {
    if (w.type !== 'container') return w;
    const tabs = (w.container?.tabs?.length ? w.container.tabs : [{ id: `${w.id}-t1`, title: 'Tab 1', layout: [] }]).map((t, n) => ({
      id: t.id || `${w.id}-t${n + 1}`,
      title: t.title ?? `Tab ${n + 1}`,
      layout: (Array.isArray(t.layout) ? t.layout : []).filter((it) => {
        const ty = types.get(it.i);
        if (!ty || ty === 'container' || ty === 'section' || owner.has(it.i)) return false;
        owner.set(it.i, `container:${w.id}`);
        return true;
      }),
    }));
    return { ...w, container: { style: w.container?.style === 'tabs' ? ('tabs' as const) : ('card' as const), tabs } };
  });
  const pages: DashboardPage[] = (Array.isArray(s.pages) && s.pages.length ? s.pages : [newPage(1)]).map((p, n) => ({
    ...p,
    id: p.id || `p${n + 1}`,
    title: p.title ?? `Page ${n + 1}`,
    layouts: { ...p.layouts, lg: Array.isArray(p.layouts?.lg) ? p.layouts.lg : [] },
  }));

  for (const p of pages) {
    p.layouts.lg = p.layouts.lg.filter((it) => {
      if (!ids.has(it.i) || owner.has(it.i)) return false;
      owner.set(it.i, p.id);
      return true;
    });
  }
  for (const p of pages) {
    for (const bp of ['md', 'sm'] as const) {
      const items = p.layouts[bp];
      if (!items) continue;
      const seen = new Set<string>();
      p.layouts[bp] = items.filter((it) => owner.get(it.i) === p.id && !seen.has(it.i) && !!seen.add(it.i));
    }
  }
  const first = pages[0];
  for (const w of widgets) {
    if (!owner.has(w.id)) first.layouts.lg.push({ i: w.id, x: 0, y: bottom(first.layouts.lg), w: 6, h: 6 });
  }
  const parameters: DashboardParameter[] = (s.parameters ?? []).map((p) => ({ ...p, type: p.type ?? 'members', defaults: p.defaults ?? [] }));
  return { ...s, version: 2, pages, widgets, parameters };
}

const num = (v: unknown, d: number) => (typeof v === 'number' && Number.isFinite(v) ? v : d);
const bottom = (items: DashboardLayoutItem[]) => items.reduce((m, it) => Math.max(m, it.y + it.h), 0);

/** The page a widget is placed on (by its lg layout), or undefined. */
export function pageOf(spec: DashboardSpec, widgetId: string): DashboardPage | undefined {
  return spec.pages.find((p) => p.layouts.lg.some((it) => it.i === widgetId));
}

/**
 * The widgets on a page, each with its place on a device: desktop as stored, tablet and phone as arranged or worked
 * out from desktop (CWBA-149). Filter widgets aren't placed on a phone.
 */
export function placedWidgets(spec: DashboardSpec, pageId: string, bp: DashboardBreakpoint = 'lg') {
  const page = spec.pages.find((p) => p.id === pageId) ?? spec.pages[0];
  const items = layoutFor(spec, page, bp);
  const byId = new Map(spec.widgets.map((w) => [w.id, w]));
  return items.flatMap((it) => {
    const widget = byId.get(it.i);
    return widget ? [{ widget, item: it }] : [];
  });
}

/** Adds a widget at the bottom of a page (the first page by default). */
export function addWidget(
  spec: DashboardSpec,
  partial: Omit<DashboardWidget, 'id'>,
  size: { w: number; h: number },
  pageId = spec.pages[0].id,
): { spec: DashboardSpec; widget: DashboardWidget } {
  const widget: DashboardWidget = { id: uid('w'), ...partial };
  const pages = spec.pages.map((p) =>
    p.id === pageId ? { ...p, layouts: { ...p.layouts, lg: [...p.layouts.lg, { i: widget.id, x: 0, y: bottom(p.layouts.lg), ...size }] } } : p,
  );
  return { spec: { ...spec, widgets: [...spec.widgets, widget], pages }, widget };
}

/** Copies a widget onto the same page, just below the original. */
export function duplicateWidget(spec: DashboardSpec, widgetId: string): DashboardSpec {
  const src = spec.widgets.find((w) => w.id === widgetId);
  const page = pageOf(spec, widgetId);
  const at = page?.layouts.lg.find((it) => it.i === widgetId);
  if (!src || !page || !at) return spec;
  const copy: DashboardWidget = { ...src, id: uid('w') };
  const pages = spec.pages.map((p) =>
    p.id === page.id ? { ...p, layouts: { ...p.layouts, lg: [...p.layouts.lg, { ...at, i: copy.id, y: at.y + at.h }] } } : p,
  );
  return { ...spec, widgets: [...spec.widgets, copy], pages };
}

/**
 * Removes a widget and its place in every layout. A removed container's widgets aren't lost: they go to the bottom of
 * the container's page (CWBA-150).
 */
export function removeWidget(spec: DashboardSpec, widgetId: string): DashboardSpec {
  const gone = spec.widgets.find((w) => w.id === widgetId);
  if (gone?.container) {
    const page = pageOf(spec, widgetId) ?? spec.pages[0];
    let next: DashboardSpec = spec;
    for (const t of gone.container.tabs) for (const it of t.layout) next = moveToPage(next, it.i, page.id);
    spec = next;
  }
  const pages = spec.pages.map((p) => {
    const layouts = { ...p.layouts };
    for (const bp of BREAKPOINTS) {
      const items = layouts[bp];
      if (items) layouts[bp] = items.filter((it) => it.i !== widgetId);
    }
    return { ...p, layouts: layouts as DashboardPage['layouts'] };
  });
  const widgets = spec.widgets
    .filter((w) => w.id !== widgetId)
    .map((w) => (w.container?.tabs.some((t) => t.layout.some((it) => it.i === widgetId)) ? { ...w, container: { ...w.container, tabs: w.container.tabs.map((t) => ({ ...t, layout: t.layout.filter((it) => it.i !== widgetId) })) } } : w));
  return { ...spec, widgets, pages };
}

/**
 * Stores a page's arrangement for one breakpoint. Returns the same object when nothing moved,
 * so a layout callback that fires on every render does not add undo steps.
 */
export function setLayout(spec: DashboardSpec, pageId: string, bp: DashboardBreakpoint, items: DashboardLayoutItem[]): DashboardSpec {
  const page = spec.pages.find((p) => p.id === pageId);
  if (!page) return spec;
  const cur = page.layouts[bp] ?? [];
  const same =
    cur.length === items.length &&
    items.every((it) => {
      const c = cur.find((x) => x.i === it.i);
      return c && c.x === it.x && c.y === it.y && c.w === it.w && c.h === it.h;
    });
  if (same) return spec;
  const clean = items.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }));
  return { ...spec, pages: spec.pages.map((p) => (p.id === pageId ? { ...p, layouts: { ...p.layouts, [bp]: clean } } : p)) };
}

/** Sets (or clears, with 0) the whole-dashboard refresh interval, keeping any event trigger. */
export function withDashboardRefresh(spec: DashboardSpec, seconds: number): DashboardSpec {
  const { seconds: _old, ...rest } = spec.refresh ?? {};
  const refresh = seconds > 0 ? { ...rest, seconds } : rest;
  const { refresh: _r, ...base } = spec;
  return Object.keys(refresh).length ? { ...base, refresh } : base;
}

/** Sets which parameters narrow a parameter's value list (cascading filters); an empty list clears it. */
export function setDependsOn(spec: DashboardSpec, param: string, dependsOn: string[]): DashboardSpec {
  const clean = [...new Set(dependsOn.filter((d) => d && d !== param))];
  let changed = false;
  const parameters = spec.parameters.map((p) => {
    if (p.name !== param) return p;
    const { dependsOn: old, ...rest } = p;
    if ((old ?? []).join('\u0000') === clean.join('\u0000')) return p;
    changed = true;
    return clean.length ? { ...rest, dependsOn: clean } : rest;
  });
  return changed ? { ...spec, parameters } : spec;
}
