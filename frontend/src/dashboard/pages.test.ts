/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { addPage, deletePage, hiddenBySections, homeOf, movePage, moveToContainer, moveToPage, newContainer, pageFromHash, renamePage, setTabLayout, setTabs, withPageInHash } from './pages';
import { migrateDashboard, removeWidget } from './spec';

const w = (id: string, type: DashboardWidget['type'] = 'text', extra: Partial<DashboardWidget> = {}): DashboardWidget => ({ id, type, title: id, showTitle: true, ...extra });
const base = (): DashboardSpec =>
  migrateDashboard({
    version: 2,
    kind: 'dashboard',
    title: 'T',
    rowHeight: 40,
    parameters: [],
    widgets: [w('a'), w('b'), w('s', 'section'), w('c', 'container', { container: { style: 'tabs', tabs: [{ id: 't1', title: 'One', layout: [] }, { id: 't2', title: 'Two', layout: [] }] } })],
    pages: [
      { id: 'p1', title: 'Summary', layouts: { lg: [{ i: 'a', x: 0, y: 0, w: 6, h: 4 }, { i: 's', x: 0, y: 4, w: 12, h: 1 }, { i: 'c', x: 0, y: 5, w: 12, h: 8 }] } },
      { id: 'p2', title: 'Detail', layouts: { lg: [{ i: 'b', x: 0, y: 0, w: 4, h: 3 }] } },
    ],
  } as unknown as DashboardSpec);

describe('pages, sections and containers (CWBA-150)', () => {
  it('adds, renames and reorders pages', () => {
    const { spec, pageId } = addPage(base());
    expect(spec.pages.map((p) => p.title)).toEqual(['Summary', 'Detail', 'Page 3']);
    const renamed = renamePage(spec, pageId, '  Appendix ');
    expect(renamed.pages[2].title).toBe('Appendix');
    expect(renamePage(spec, pageId, '   ')).toBe(spec);
    expect(movePage(renamed, pageId, -1).pages.map((p) => p.title)).toEqual(['Summary', 'Appendix', 'Detail']);
    expect(movePage(renamed, 'p1', -1)).toBe(renamed);
  });

  it("deleting a page moves its widgets to the page before it; the last page can't go", () => {
    const out = deletePage(base(), 'p2');
    expect(out.pages.map((p) => p.id)).toEqual(['p1']);
    expect(out.pages[0].layouts.lg.find((it) => it.i === 'b')).toEqual({ i: 'b', x: 0, y: 13, w: 4, h: 3 });
    expect(deletePage(out, 'p1')).toBe(out);
    // the first page's widgets go to the next one
    expect(deletePage(base(), 'p1').pages[0].layouts.lg.map((it) => it.i)).toEqual(['b', 'a', 's', 'c']);
  });

  it('moves widgets between pages and into and out of containers, keeping their size', () => {
    let s = moveToPage(base(), 'a', 'p2');
    expect(homeOf(s, 'a')).toEqual({ kind: 'page', pageId: 'p2' });
    expect(s.pages[1].layouts.lg.at(-1)).toEqual({ i: 'a', x: 0, y: 3, w: 6, h: 4 });
    s = moveToContainer(s, 'a', 'c', 't2');
    expect(homeOf(s, 'a')).toEqual({ kind: 'container', containerId: 'c', tabId: 't2' });
    expect(s.pages.some((p) => p.layouts.lg.some((it) => it.i === 'a'))).toBe(false);
    s = moveToPage(s, 'a', 'p1');
    expect(homeOf(s, 'a')).toEqual({ kind: 'page', pageId: 'p1' });
    expect(s.widgets.find((x) => x.id === 'c')!.container!.tabs[1].layout).toEqual([]);
    // sections and containers don't go into containers
    expect(moveToContainer(base(), 's', 'c', 't1')).toEqual(base());
    expect(moveToContainer(base(), 'c', 'c', 't1')).toEqual(base());
  });

  it("a removed container's widgets go back to its page", () => {
    const s = removeWidget(moveToContainer(base(), 'b', 'c', 't1'), 'c');
    expect(s.widgets.map((x) => x.id)).toEqual(['a', 'b', 's']);
    expect(homeOf(s, 'b')).toEqual({ kind: 'page', pageId: 'p1' });
  });

  it('opening a file: a container holds each widget once, and they stay off the pages', () => {
    const raw = base();
    raw.widgets[3].container!.tabs[0].layout = [{ i: 'b', x: 0, y: 0, w: 6, h: 3 }, { i: 's', x: 0, y: 3, w: 12, h: 1 }, { i: 'gone', x: 0, y: 4, w: 6, h: 3 }];
    raw.widgets[3].container!.tabs[1].layout = [{ i: 'b', x: 0, y: 0, w: 6, h: 3 }];
    const s = migrateDashboard(raw);
    const tabs = s.widgets.find((x) => x.id === 'c')!.container!.tabs;
    expect(tabs[0].layout.map((it) => it.i)).toEqual(['b']);
    expect(tabs[1].layout).toEqual([]);
    expect(s.pages.flatMap((p) => p.layouts.lg.map((it) => it.i))).not.toContain('b');
  });

  it('tabs: renamed in place; widgets on a removed tab move to the first', () => {
    let s = moveToContainer(base(), 'b', 'c', 't2');
    const c = s.widgets.find((x) => x.id === 'c')!.container!;
    const one = setTabs(c, ['First', '']);
    expect(one.tabs.map((t) => [t.id, t.title])).toEqual([['t1', 'First']]);
    expect(one.tabs[0].layout.map((it) => it.i)).toEqual(['b']);
    expect(setTabs(c, ['One', 'Two', 'Three']).tabs.map((t) => t.title)).toEqual(['One', 'Two', 'Three']);
    expect(newContainer().tabs).toHaveLength(1);
    const moved = setTabLayout(s, 'c', 't2', [{ i: 'b', x: 6, y: 0, w: 6, h: 3 }]);
    expect(moved.widgets.find((x) => x.id === 'c')!.container!.tabs[1].layout[0].x).toBe(6);
    s = moved;
    expect(setTabLayout(s, 'c', 't2', [{ i: 'b', x: 6, y: 0, w: 6, h: 3 }])).toBe(s);
  });

  it('a folded section hides the widgets below it, down to the next section', () => {
    const items = [
      { i: 'k', x: 0, y: 0, w: 12, h: 3 },
      { i: 's1', x: 0, y: 3, w: 12, h: 1 },
      { i: 'a', x: 0, y: 4, w: 6, h: 4 },
      { i: 'b', x: 6, y: 4, w: 6, h: 6 },
      { i: 's2', x: 0, y: 10, w: 12, h: 1 },
      { i: 'c', x: 0, y: 11, w: 12, h: 4 },
    ];
    const ws = [w('k'), w('s1', 'section'), w('a'), w('b'), w('s2', 'section'), w('c')];
    expect([...hiddenBySections(items, ws, new Set(['s1']))].sort()).toEqual(['a', 'b']);
    expect([...hiddenBySections(items, ws, new Set(['s2']))]).toEqual(['c']);
    expect(hiddenBySections(items, ws, new Set()).size).toBe(0);
  });

  it('the page goes in the address bar beside the filters', () => {
    const spec = base();
    expect(pageFromHash('#f.x=1&page=p2', spec)).toBe('p2');
    expect(pageFromHash('#page=nope', spec)).toBeNull();
    expect(withPageInHash('#f.x=1', 'p2', 'p1')).toBe('#f.x=1&page=p2');
    expect(withPageInHash('#f.x=1&page=p2', 'p1', 'p1')).toBe('#f.x=1');
    expect(withPageInHash('#page=p2', 'p1', 'p1')).toBe('');
  });
});

describe('a page link to a page that no longer exists (review of #26)', () => {
  it('falls back to the first page, and the address loses the stale id', () => {
    const spec = { pages: [{ id: 'p1', title: 'One', layouts: { lg: [] } }, { id: 'p2', title: 'Two', layouts: { lg: [] } }] };
    expect(pageFromHash('#page=gone&f.territory=[Markets].[EMEA]', spec)).toBeNull();
    // the dashboard then shows p1, and the URL is rewritten from that choice
    expect(withPageInHash('#page=gone&f.territory=[Markets].[EMEA]', 'p1', 'p1')).toBe('#f.territory=[Markets].[EMEA]');
  });
});
