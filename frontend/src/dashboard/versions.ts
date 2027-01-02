/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { CONTEXT, getJson } from '@studio/common/lib/api';
import type { DashboardLayoutItem, DashboardParameter, DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';
import { migrateDashboard } from './spec';

/*
 * Version history (CWBA-163): the repository's saved versions of a dashboard, what changed between two of them, and
 * an old one to look at or put back. Restoring saves the old dashboard again, so it becomes the newest version and
 * nothing is lost.
 */

export interface SavedVersion {
  id: string;
  /** ISO time of the save. */
  date: string | null;
  author: string | null;
  message?: string;
}
export interface VersionList {
  /** Whether the repository keeps a version on every save; when it doesn't, there is only the current one. */
  enabled: boolean;
  /** Newest first: the first is the dashboard as it is saved now. */
  versions: SavedVersion[];
}

const fileApi = `${CONTEXT}/plugin/studio-dashboards/api/file`;

export const versionsApi = {
  list: (path: string) => getJson<VersionList>(`${fileApi}/versions?path=${encodeURIComponent(path)}`),
  /** One version, upgraded to the current format as opening the file would. */
  read: async (path: string, id: string): Promise<DashboardSpec> =>
    migrateDashboard(await getJson<unknown>(`${fileApi}/version?path=${encodeURIComponent(path)}&id=${encodeURIComponent(id)}`)),
};

export type ChangeKind = 'added' | 'removed' | 'moved' | 'resized' | 'reconfigured' | 'renamed' | 'page' | 'parameter' | 'theme' | 'title' | 'setting';
export interface VersionChange {
  kind: ChangeKind;
  /** For the reader, in their language. */
  text: string;
  /** The widget the change is about, to point at it. */
  widgetId?: string;
}

/** Where a widget is: on a page or in a container's tab, with its desktop place. */
interface Place {
  where: string;
  item: DashboardLayoutItem;
}
function places(spec: DashboardSpec): Map<string, Place> {
  const out = new Map<string, Place>();
  for (const p of spec.pages) for (const it of p.layouts.lg) out.set(it.i, { where: `page:${p.id}`, item: it });
  for (const w of spec.widgets) for (const tab of w.container?.tabs ?? []) for (const it of tab.layout) out.set(it.i, { where: `tab:${w.id}:${tab.id}`, item: it });
  return out;
}
function placeName(spec: DashboardSpec, where: string): string {
  const [kind, id, tab] = where.split(':');
  if (kind === 'page') return spec.pages.find((p) => p.id === id)?.title ?? id;
  const c = spec.widgets.find((w) => w.id === id);
  const tb = c?.container?.tabs.find((x) => x.id === tab);
  return c ? (c.container && c.container.tabs.length > 1 && tb ? `${c.title} › ${tb.title}` : c.title) : id;
}

/** Stable text of a value, keys sorted, so that the same content always compares equal. */
export function canonical(v: unknown): string {
  if (Array.isArray(v)) return `[${v.map(canonical).join(',')}]`;
  if (v && typeof v === 'object') {
    return `{${Object.keys(v as object)
      .filter((k) => (v as Record<string, unknown>)[k] !== undefined)
      .sort()
      .map((k) => `${JSON.stringify(k)}:${canonical((v as Record<string, unknown>)[k])}`)
      .join(',')}}`;
  }
  return JSON.stringify(v ?? null);
}
const same = (a: unknown, b: unknown) => canonical(a) === canonical(b);

/** What a widget's settings are called in the change list; anything else is "other settings". */
const SETTING_KEYS = ['type', 'title', 'showTitle', 'path', 'query', 'viewOverride', 'text', 'url', 'prompt', 'kpi', 'insight', 'bindings', 'linkParameter', 'contentParams', 'hideContentPrompts', 'clickOpen', 'refreshSeconds', 'container', 'collapsed', 'annotations', 'chartExtras', 'tableExtras'] as const;
function widgetSettings(a: DashboardWidget, b: DashboardWidget): string[] {
  const keys = new Set([...Object.keys(a), ...Object.keys(b)]);
  keys.delete('id');
  const changed: string[] = [];
  for (const k of keys) {
    const ka = (a as unknown as Record<string, unknown>)[k];
    const kb = (b as unknown as Record<string, unknown>)[k];
    // a container's tabs hold the layout of the widgets in it: that is told as moves, not as a setting
    if (k === 'container') {
      const strip = (c: unknown) => (c ? { ...(c as object), tabs: (c as { tabs: { id: string; title: string }[] }).tabs.map(({ id, title }) => ({ id, title })) } : c);
      if (!same(strip(ka), strip(kb))) changed.push(k);
    } else if (!same(ka, kb)) changed.push(k);
  }
  return changed.sort((x, y) => SETTING_KEYS.indexOf(x as never) - SETTING_KEYS.indexOf(y as never));
}
const settingLabel = (k: string) => ((SETTING_KEYS as readonly string[]).includes(k) ? t(`history.settings.${k as (typeof SETTING_KEYS)[number]}`) : k);

function paramChange(a: DashboardParameter, b: DashboardParameter): string[] {
  const out: string[] = [];
  if (a.label !== b.label) out.push(t('history.param.label', { from: a.label, to: b.label }));
  if (a.type !== b.type) out.push(t('history.param.type', { from: a.type, to: b.type }));
  if (!same(a.defaults, b.defaults)) out.push(t('history.param.defaults'));
  if (!same(a.dependsOn ?? [], b.dependsOn ?? [])) out.push(t('history.param.dependsOn'));
  return out;
}

const BUILT_IN_THEMES = ['light', 'dark', 'slate', 'ocean'] as const;
const themeName = (id: string) =>
  (BUILT_IN_THEMES as readonly string[]).includes(id) ? t(`header.themes.${id as (typeof BUILT_IN_THEMES)[number]}`) : id === 'company' ? t('header.themes.company') : id;

/** Dashboard-wide settings, besides title, theme, pages, widgets and parameters. */
const DASHBOARD_SETTINGS = ['description', 'rowHeight', 'applyFilters', 'time', 'refresh', 'freshness', 'palette', 'events'] as const;

/**
 * What changed from `before` to `after`, in reading order: title and theme, pages, widgets added and removed, then
 * moved, resized and reconfigured, then filters (parameters) and other dashboard settings. The query snapshots saved
 * with a dashboard (`exec`) are derived from the rest and never listed.
 */
export function diffDashboards(before: DashboardSpec, after: DashboardSpec): VersionChange[] {
  const out: VersionChange[] = [];
  if (before.title !== after.title) out.push({ kind: 'title', text: t('history.change.title', { from: before.title, to: after.title }) });
  if (before.theme !== after.theme) out.push({ kind: 'theme', text: t('history.change.theme', { from: themeName(before.theme), to: themeName(after.theme) }) });

  const pagesBefore = new Map(before.pages.map((p) => [p.id, p]));
  const pagesAfter = new Map(after.pages.map((p) => [p.id, p]));
  for (const p of after.pages) if (!pagesBefore.has(p.id)) out.push({ kind: 'page', text: t('history.change.pageAdded', { page: p.title }) });
  for (const p of before.pages) if (!pagesAfter.has(p.id)) out.push({ kind: 'page', text: t('history.change.pageRemoved', { page: p.title }) });
  for (const p of after.pages) {
    const was = pagesBefore.get(p.id);
    if (was && was.title !== p.title) out.push({ kind: 'page', text: t('history.change.pageRenamed', { from: was.title, to: p.title }) });
  }
  const order = (s: DashboardSpec) => s.pages.map((p) => p.id).filter((id) => pagesBefore.has(id) && pagesAfter.has(id)).join();
  if (order(before) !== order(after)) out.push({ kind: 'page', text: t('history.change.pagesReordered') });

  const wBefore = new Map(before.widgets.map((w) => [w.id, w]));
  const wAfter = new Map(after.widgets.map((w) => [w.id, w]));
  const pBefore = places(before);
  const pAfter = places(after);
  for (const w of after.widgets) {
    if (wBefore.has(w.id)) continue;
    const where = pAfter.get(w.id)?.where;
    out.push({ kind: 'added', widgetId: w.id, text: where ? t('history.change.addedTo', { title: w.title, place: placeName(after, where) }) : t('history.change.added', { title: w.title }) });
  }
  for (const w of before.widgets) if (!wAfter.has(w.id)) out.push({ kind: 'removed', widgetId: w.id, text: t('history.change.removed', { title: w.title }) });

  for (const w of after.widgets) {
    const was = wBefore.get(w.id);
    if (!was) continue;
    const a = pBefore.get(w.id);
    const b = pAfter.get(w.id);
    if (a && b) {
      if (a.where !== b.where) out.push({ kind: 'moved', widgetId: w.id, text: t('history.change.movedTo', { title: w.title, place: placeName(after, b.where) }) });
      else if (a.item.x !== b.item.x || a.item.y !== b.item.y) out.push({ kind: 'moved', widgetId: w.id, text: t('history.change.moved', { title: w.title }) });
      if (a.item.w !== b.item.w || a.item.h !== b.item.h) {
        out.push({ kind: 'resized', widgetId: w.id, text: t('history.change.resized', { title: w.title, from: `${a.item.w}×${a.item.h}`, to: `${b.item.w}×${b.item.h}` }) });
      }
    }
    const changed = widgetSettings(was, w);
    if (changed.length === 1 && changed[0] === 'title') out.push({ kind: 'renamed', widgetId: w.id, text: t('history.change.renamed', { from: was.title, to: w.title }) });
    else if (changed.length) out.push({ kind: 'reconfigured', widgetId: w.id, text: t('history.change.reconfigured', { title: w.title, settings: changed.map(settingLabel).join(', ') }) });
  }

  // tablet and phone arrangements: one line, the desktop moves above tell the story
  // (only pages in both, and only widgets that stayed on the same page: the rest is told above)
  const stayed = (id: string) => {
    const a = pBefore.get(id);
    const b = pAfter.get(id);
    return !!a && !!b && a.where === b.where;
  };
  const small = (s: DashboardSpec) =>
    s.pages
      .filter((p) => pagesBefore.has(p.id) && pagesAfter.has(p.id))
      .map((p) => [p.id, ...(['md', 'sm'] as const).map((bp) => p.layouts[bp]?.filter((it) => stayed(it.i)) ?? null)]);
  if (!same(small(before), small(after))) out.push({ kind: 'moved', text: t('history.change.smallLayouts') });

  const parBefore = new Map(before.parameters.map((p) => [p.name, p]));
  const parAfter = new Map(after.parameters.map((p) => [p.name, p]));
  for (const p of after.parameters) {
    const was = parBefore.get(p.name);
    if (!was) out.push({ kind: 'parameter', text: t('history.change.paramAdded', { name: p.label || p.name }) });
    else for (const d of paramChange(was, p)) out.push({ kind: 'parameter', text: t('history.change.paramChanged', { name: p.label || p.name, change: d }) });
  }
  for (const p of before.parameters) if (!parAfter.has(p.name)) out.push({ kind: 'parameter', text: t('history.change.paramRemoved', { name: p.label || p.name }) });

  for (const k of DASHBOARD_SETTINGS) {
    if (!same(before[k], after[k])) out.push({ kind: 'setting', text: t('history.change.setting', { setting: t(`history.dashboardSettings.${k}`) }) });
  }
  return out;
}
