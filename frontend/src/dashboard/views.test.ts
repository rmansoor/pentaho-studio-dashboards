/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { dashboard, widget } from './testFixtures';

const io = vi.hoisted(() => ({ send: vi.fn() }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), send: io.send }));

const { addView, currentView, deleteView, emptyStore, filtersOf, hasUrlFilters, paramsOf, parseStore, renameView, setDefault, settingKey, viewLink, viewsApi } = await import('./views');

const spec = {
  ...dashboard([widget({ id: 'p', type: 'prompt' })], [
    { name: 'territory', label: 'Territory', type: 'members', defaults: [] },
    { name: 'years', label: 'Years', type: 'members', defaults: [{ u: '[Time].[2005]', c: '2005' }] },
  ]),
  pages: [{ id: 'p1', title: 'One', layouts: { lg: [] } }, { id: 'p2', title: 'Two', layouts: { lg: [] } }],
};
const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA' };
const PATH = '/home/suzy/Sales overview.xboard';

describe('saved views (CWBA-154)', () => {
  it('keeps one user setting per dashboard, with a short safe name', () => {
    expect(settingKey(PATH)).toMatch(/^studio-dashboards-views-[a-z0-9]+$/);
    expect(settingKey(PATH)).toBe(settingKey(PATH));
    expect(settingKey(PATH)).not.toBe(settingKey('/home/suzy/Sales overview 2.xboard'));
  });

  it('stores the filters that differ from the defaults, and applies them back over the defaults', () => {
    const f = filtersOf({ territory: [EMEA], years: [{ u: '[Time].[2005]', c: '2005' }] }, spec);
    expect(f).toBe('f.territory=[Markets].[EMEA]');
    const { store, view } = addView(emptyStore(PATH), '  EMEA   this year ', f, 'p2');
    expect(view).toMatchObject({ name: 'EMEA this year', filters: f, page: 'p2' });
    expect(paramsOf(view, spec)).toEqual({ territory: [EMEA], years: [{ u: '[Time].[2005]', c: '2005' }] });
    expect(currentView(store, f, 'p2')?.id).toBe(view.id);
    expect(currentView(store, f, undefined)).toBeUndefined();
    // "All" on a filter with a default is a choice too
    expect(filtersOf({ territory: [], years: [] }, spec)).toBe('f.years=');
  });

  it('renames, deletes and sets one default, which deleting the view clears', () => {
    let { store, view } = addView(emptyStore(PATH), 'A', '');
    const second = addView(store, 'B', 'f.territory=[Markets].[EMEA]');
    store = setDefault(second.store, view.id);
    expect(store.defaultId).toBe(view.id);
    expect(setDefault(store, 'nope').defaultId).toBeNull();
    store = renameView(store, view.id, 'Everything');
    expect(store.views.map((v) => v.name)).toEqual(['Everything', 'B']);
    expect(renameView(store, view.id, '   ').views[0].name).toBe('Everything');
    store = deleteView(store, view.id);
    expect(store).toMatchObject({ defaultId: null, views: [{ name: 'B' }] });
    view = store.views[0];
    expect(deleteView(setDefault(store, view.id), 'other').defaultId).toBe(view.id);
  });

  it('copies a link with the view in place of the current filters and page', () => {
    const v = { id: 'v1', name: 'EMEA', filters: 'f.territory=[Markets].[EMEA]', page: 'p2' };
    expect(viewLink(v, 'http://h/pentaho/api/repos/x/xboard.view#f.years=&page=p1&mode=view', 'p1')).toBe('http://h/pentaho/api/repos/x/xboard.view#mode=view&f.territory=[Markets].[EMEA]&page=p2');
    expect(viewLink({ ...v, page: 'p1' }, 'http://h/d', 'p1')).toBe('http://h/d#f.territory=[Markets].[EMEA]');
    expect(viewLink({ ...v, filters: '', page: undefined }, 'http://h/d#f.x=1', 'p1')).toBe('http://h/d');
  });

  it('lets a shared link win over the default: only an address with filters counts', () => {
    expect(hasUrlFilters('#f.territory=[Markets].[EMEA]')).toBe(true);
    expect(hasUrlFilters('#page=p2&mode=view')).toBe(false);
    expect(hasUrlFilters('')).toBe(false);
  });

  it('reads a stored setting defensively: malformed, foreign or partial settings lose only what is wrong', () => {
    expect(parseStore(null, PATH)).toEqual(emptyStore(PATH));
    expect(parseStore('not json', PATH)).toEqual(emptyStore(PATH));
    expect(parseStore(JSON.stringify({ path: '/other.xboard', views: [{ id: 'v', name: 'x', filters: '' }], defaultId: 'v' }), PATH)).toEqual(emptyStore(PATH));
    const ok = parseStore(JSON.stringify({ path: PATH, views: [{ id: 'v', name: 'x', filters: '' }, { id: 3 }, null], defaultId: 'gone' }), PATH);
    expect(ok).toEqual({ path: PATH, views: [{ id: 'v', name: 'x', filters: '' }], defaultId: null });
  });
});

describe('the user settings API', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('reads no views from an unset setting, and the views from a set one', async () => {
    const fetch = vi.fn().mockResolvedValueOnce(new Response(null, { status: 204 }));
    vi.stubGlobal('fetch', fetch);
    expect(await viewsApi.load(PATH)).toEqual(emptyStore(PATH));
    expect(fetch.mock.calls[0][0]).toContain(`/api/user-settings/${settingKey(PATH)}`);
    const stored = { path: PATH, views: [{ id: 'v', name: 'EMEA', filters: 'f.territory=[Markets].[EMEA]' }], defaultId: 'v' };
    fetch.mockResolvedValueOnce(new Response(JSON.stringify(stored), { status: 200 }));
    expect(await viewsApi.load(PATH)).toEqual(stored);
    fetch.mockResolvedValueOnce(new Response('', { status: 500 }));
    await expect(viewsApi.load(PATH)).rejects.toThrow(/500/);
  });

  it('saves the whole store as the setting', async () => {
    io.send.mockResolvedValueOnce(new Response(null, { status: 200 }));
    const store = addView(emptyStore(PATH), 'EMEA', 'f.territory=[Markets].[EMEA]').store;
    await viewsApi.save(store);
    expect(io.send.mock.calls[0][0]).toBe('POST');
    expect(io.send.mock.calls[0][1]).toContain(settingKey(PATH));
    expect(JSON.parse(io.send.mock.calls[0][2].body)).toEqual(store);
    io.send.mockResolvedValueOnce(new Response(null, { status: 403 }));
    await expect(viewsApi.save(store)).rejects.toThrow(/403/);
  });
});
