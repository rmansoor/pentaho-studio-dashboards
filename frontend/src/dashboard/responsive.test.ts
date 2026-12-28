/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardLayoutItem, DashboardPage, DashboardWidget } from '@studio/common/lib/types';
import { autoLayout, barPrompts, breakpointFor, isCustomLayout, isFilterBar, layoutFor, oneRow, resetLayout, sheetFilters } from './responsive';

// a 6-widget desktop page: filter bar on top, two KPIs and a chart, then a table and a report
const LG: DashboardLayoutItem[] = [
  { i: 'f', x: 0, y: 0, w: 12, h: 2 },
  { i: 'k1', x: 0, y: 2, w: 3, h: 3 },
  { i: 'k2', x: 3, y: 2, w: 3, h: 3 },
  { i: 'c', x: 6, y: 2, w: 6, h: 6 },
  { i: 't', x: 6, y: 8, w: 6, h: 5 },
  { i: 'r', x: 0, y: 8, w: 6, h: 5 },
];
const types: Record<string, string> = { f: 'prompt', k1: 'kpi', k2: 'kpi', c: 'analysis', t: 'analysis', r: 'report' };
const widgets = Object.entries(types).map(([id, type]) => ({ id, type, title: id, showTitle: true }) as DashboardWidget);
const page = (layouts: Partial<DashboardPage['layouts']> = {}): DashboardPage => ({ id: 'p1', title: 'Page 1', layouts: { lg: LG, ...layouts } });

describe('responsive layouts (CWBA-149)', () => {
  it('picks the device from the width', () => {
    expect(breakpointFor(390)).toBe('sm');
    expect(breakpointFor(768)).toBe('md');
    expect(breakpointFor(1280)).toBe('lg');
  });

  it('phone: one widget per row, full width, in reading order', () => {
    const sm = autoLayout(LG, 'sm');
    expect(sm.map((it) => it.i)).toEqual(['f', 'k1', 'k2', 'c', 'r', 't']);
    expect(sm.every((it) => it.x === 0 && it.w === 2)).toBe(true);
    expect(sm.map((it) => it.y)).toEqual([0, 2, 5, 8, 14, 19]);
  });

  it('tablet: half the desktop width, at least half the screen, filled left to right', () => {
    const md = autoLayout(LG, 'md');
    expect(md).toEqual([
      { i: 'f', x: 0, y: 0, w: 6, h: 2 },
      { i: 'k1', x: 0, y: 2, w: 3, h: 3 },
      { i: 'k2', x: 3, y: 2, w: 3, h: 3 },
      { i: 'c', x: 0, y: 5, w: 3, h: 6 },
      { i: 'r', x: 3, y: 5, w: 3, h: 5 },
      { i: 't', x: 0, y: 11, w: 3, h: 5 },
    ]);
  });

  it('a phone leaves filters out of the grid; desktop and tablet keep them', () => {
    expect(layoutFor({ widgets }, page(), 'sm').map((it) => it.i)).not.toContain('f');
    expect(layoutFor({ widgets }, page(), 'md').map((it) => it.i)).toContain('f');
    expect(layoutFor({ widgets }, page(), 'lg')).toBe(LG);
  });

  it("uses the designer's phone layout, with widgets added since placed below it", () => {
    const mine: DashboardLayoutItem[] = [
      { i: 'c', x: 0, y: 0, w: 2, h: 4 },
      { i: 'k1', x: 0, y: 4, w: 1, h: 3 },
      { i: 'k2', x: 1, y: 4, w: 1, h: 3 },
    ];
    const out = layoutFor({ widgets }, page({ sm: mine }), 'sm');
    expect(out.slice(0, 3)).toEqual(mine);
    expect(out.slice(3).map((it) => [it.i, it.y])).toEqual([['r', 7], ['t', 12]]);
    // a widget that no longer exists drops out
    expect(layoutFor({ widgets: widgets.filter((w) => w.id !== 'k2') }, page({ sm: mine }), 'sm').map((it) => it.i)).not.toContain('k2');
  });

  it('goes back to the automatic layout', () => {
    const spec = { version: 2, kind: 'dashboard', title: 'x', rowHeight: 40, widgets, parameters: [], pages: [page({ sm: [{ i: 'c', x: 0, y: 0, w: 2, h: 4 }] })] } as never;
    expect(isCustomLayout(page({ sm: [{ i: 'c', x: 0, y: 0, w: 2, h: 4 }] }), 'sm')).toBe(true);
    const back = resetLayout(spec, 'p1', 'sm') as { pages: DashboardPage[] };
    expect(back.pages[0].layouts.sm).toBeUndefined();
    expect(isCustomLayout(back.pages[0], 'sm')).toBe(false);
    expect(isCustomLayout(back.pages[0], 'lg')).toBe(true);
  });
});

describe('filter bars (CWBA-849)', () => {
  const prompt = (id: string, inline = true) => ({ id, type: 'prompt', title: id, showTitle: false, prompt: { parameter: id, control: 'dropdown', multi: true, source: { type: 'static', values: [] }, ...(inline ? { inline: true } : {}) } }) as DashboardWidget;
  const bar = (layout: DashboardLayoutItem[], style: 'card' | 'tabs' = 'card') =>
    ({ id: 'bar', type: 'container', title: 'Filters', showTitle: false, container: { style, tabs: [{ id: 't1', title: 'Filters', layout }] } }) as DashboardWidget;
  const inner = [{ i: 'b', x: 4, y: 0, w: 4, h: 1 }, { i: 'a', x: 0, y: 0, w: 4, h: 1 }];
  const map = (...ws: DashboardWidget[]) => new Map(ws.map((w) => [w.id, w]));

  it('is a card container holding only filters with their label beside the box', () => {
    expect(isFilterBar(bar(inner), map(prompt('a'), prompt('b')))).toBe(true);
    expect(isFilterBar(bar(inner), map(prompt('a'), prompt('b', false)))).toBe(false);
    expect(isFilterBar(bar(inner, 'tabs'), map(prompt('a'), prompt('b')))).toBe(false);
    expect(isFilterBar(bar([]), map())).toBe(false);
    expect(isFilterBar(bar([...inner, { i: 'k', x: 8, y: 0, w: 4, h: 1 }]), map(prompt('a'), prompt('b'), { id: 'k', type: 'kpi', title: 'k', showTitle: true } as DashboardWidget))).toBe(false);
  });

  it('lists its filters in reading order, and may be one row high', () => {
    const byId = map(prompt('a'), prompt('b'));
    expect(barPrompts(bar(inner), byId).map((x) => x.widget.id)).toEqual(['a', 'b']);
    expect(oneRow(bar(inner), byId)).toBe(true);
    expect(oneRow(prompt('a'), byId)).toBe(true);
    expect(oneRow(prompt('c', false), byId)).toBe(false);
  });

  it('on a phone, leaves the grid and puts its filters in the filter sheet', () => {
    const ws = [...widgets.filter((w) => w.id !== 'f'), prompt('a'), prompt('b'), bar(inner)];
    const pg: DashboardPage = { id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'bar', x: 0, y: 0, w: 12, h: 1 }, ...LG.filter((it) => it.i !== 'f')] } };
    expect(layoutFor({ widgets: ws }, pg, 'sm').map((it) => it.i)).not.toContain('bar');
    expect(layoutFor({ widgets: ws }, pg, 'md').map((it) => it.i)).toContain('bar');
    const byId = map(...ws);
    expect(sheetFilters(bar(inner), byId).map((w) => w.id)).toEqual(['a', 'b']);
    expect(sheetFilters(byId.get('k1')!, byId)).toEqual([]);
  });
});

