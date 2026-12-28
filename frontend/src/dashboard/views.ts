/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { CONTEXT, send } from '@studio/common/lib/api';
import { uid } from '@studio/common/lib/history';
import type { DashboardSpec } from '@studio/common/lib/types';
import { initialParams, type ParamState } from './params';
import { PREFIX, readUrlParams, writeUrlParams } from './urlState';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Saved views (CWBA-154): each user's named filter sets for a dashboard, one of which can be their default. They are
 * kept in the user's own Pentaho user settings (`/api/user-settings`), one setting per dashboard, so nobody sees
 * another user's views or default. A view is the filters as the address bar writes them (`f.<parameter>=…`, see
 * urlState.ts) plus the page, so a view's link is just the dashboard's address with that hash.
 */

export interface SavedView {
  id: string;
  name: string;
  /** The filters as a hash fragment, `f.territory=[Markets].[EMEA]&…`; empty means every filter at its default. */
  filters: string;
  /** The page the view opens on (CWBA-150), when not the first. */
  page?: string;
}

export interface ViewStore {
  /** The dashboard the views belong to: a setting whose path doesn't match (a hash collision) reads as empty. */
  path: string;
  views: SavedView[];
  defaultId: string | null;
}

export const emptyStore = (path: string): ViewStore => ({ path, views: [], defaultId: null });

/** The user setting holding one dashboard's views: a short, safe name from the path (FNV-1a, two seeds). */
export function settingKey(path: string): string {
  const fnv = (seed: number) => {
    let h = seed >>> 0;
    for (let i = 0; i < path.length; i++) {
      h ^= path.charCodeAt(i);
      h = Math.imul(h, 0x01000193) >>> 0;
    }
    return h.toString(36);
  };
  return `studio-dashboards-views-${fnv(0x811c9dc5)}${fnv(0x2f9be6dc)}`;
}

/** The filters that differ from the dashboard's defaults, as a view stores them. */
export function filtersOf(params: ParamState, spec: DashboardSpec): string {
  return writeUrlParams('', params, initialParams(spec)).replace(/^#/, '');
}

/** The filters a view applies: the dashboard's defaults, then the view's own choices. */
export function paramsOf(view: SavedView, spec: DashboardSpec): ParamState {
  return { ...initialParams(spec), ...readUrlParams(view.filters, spec.parameters.map((p) => p.name)) };
}

/** Whether the address already names filters: a link someone shared wins over the user's default view. */
export const hasUrlFilters = (hash: string) => [...new URLSearchParams(hash.replace(/^#/, '')).keys()].some((k) => k.startsWith(PREFIX));

/** The saved view showing now: the one whose filters (and page) match. */
export function currentView(store: ViewStore, filters: string, page: string | undefined): SavedView | undefined {
  return store.views.find((v) => v.filters === filters && (v.page ?? undefined) === (page ?? undefined));
}

/** A link to a view: this address with the view's filters and page in place of the current ones. */
export function viewLink(view: SavedView, href: string, firstPage: string): string {
  const url = new URL(href);
  const hs = new URLSearchParams(url.hash.replace(/^#/, ''));
  for (const k of [...hs.keys()]) if (k.startsWith(PREFIX) || k === 'page') hs.delete(k);
  for (const [k, v] of new URLSearchParams(view.filters)) hs.append(k, v);
  if (view.page && view.page !== firstPage) hs.set('page', view.page);
  const h = hs.toString().replace(/%5B/gi, '[').replace(/%5D/gi, ']').replace(/%3A/gi, ':').replace(/%7C/gi, '|');
  return `${url.origin}${url.pathname}${url.search}${h ? `#${h}` : ''}`;
}

const clean = (name: string) => name.replace(/\s+/g, ' ').trim().slice(0, 80);

export function addView(store: ViewStore, name: string, filters: string, page?: string): { store: ViewStore; view: SavedView } {
  const view: SavedView = { id: uid('v'), name: clean(name) || t('defaults.view'), filters, ...(page ? { page } : {}) };
  return { store: { ...store, views: [...store.views, view] }, view };
}

export const renameView = (store: ViewStore, id: string, name: string): ViewStore => ({ ...store, views: store.views.map((v) => (v.id === id ? { ...v, name: clean(name) || v.name } : v)) });

export const deleteView = (store: ViewStore, id: string): ViewStore => ({
  ...store,
  views: store.views.filter((v) => v.id !== id),
  defaultId: store.defaultId === id ? null : store.defaultId,
});

/** Makes a view the user's default, or clears the default with null. */
export const setDefault = (store: ViewStore, id: string | null): ViewStore => ({ ...store, defaultId: id && store.views.some((v) => v.id === id) ? id : null });

/** A stored setting read back: anything malformed, or for another dashboard, reads as no views. */
export function parseStore(text: string | null | undefined, path: string): ViewStore {
  if (!text) return emptyStore(path);
  try {
    const s = JSON.parse(text) as Partial<ViewStore>;
    if (s.path !== path || !Array.isArray(s.views)) return emptyStore(path);
    const views = s.views.filter((v): v is SavedView => !!v && typeof v.id === 'string' && typeof v.name === 'string' && typeof v.filters === 'string');
    return { path, views, defaultId: views.some((v) => v.id === s.defaultId) ? (s.defaultId as string) : null };
  } catch {
    return emptyStore(path);
  }
}

const url = (path: string) => `${CONTEXT}/api/user-settings/${settingKey(path)}`;

/** The current user's views of a dashboard, from their own user settings. */
export const viewsApi = {
  async load(path: string): Promise<ViewStore> {
    // the endpoint answers the stored text as is, labelled JSON; asking for text/plain gets a 406
    const res = await fetch(url(path), { credentials: 'same-origin', headers: { Accept: '*/*' } });
    if (res.status === 204 || res.status === 404) return emptyStore(path);
    if (!res.ok) throw new Error(t('views.readError', { status: String(res.status) }));
    return parseStore(await res.text(), path);
  },
  async save(store: ViewStore): Promise<void> {
    const res = await send('POST', url(store.path), { body: JSON.stringify(store), headers: { 'Content-Type': 'text/plain; charset=UTF-8' } });
    if (!res.ok) throw new Error(t('views.saveError', { status: String(res.status) }));
  },
};
