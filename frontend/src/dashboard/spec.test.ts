/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec, DashboardSpecV1 } from '@studio/common/lib/types';
import { addWidget, duplicateWidget, migrateDashboard, newDashboard, pageOf, placedWidgets, removeWidget, setLayout } from './spec';

/** A version 1 document as the previous build saved it (shape copied from a saved .xboard). */
const v1: DashboardSpecV1 = {
  version: 1,
  kind: 'dashboard',
  title: 'Sales overview',
  description: 'Quarterly view',
  theme: 'slate',
  rowHeight: 40,
  widgets: [
    { id: 'w-kpi', type: 'kpi', title: 'KPIs', showTitle: true, x: 0, y: 0, w: 12, h: 4, path: '/home/admin/kpi.xview' },
    {
      id: 'w-chart',
      type: 'analysis',
      title: 'Sales by territory',
      showTitle: true,
      x: 0,
      y: 4,
      w: 6,
      h: 8,
      path: '/home/admin/terr.xview',
      linkParameter: 'territory',
      bindings: [{ parameter: 'line', target: { kind: 'olapLevel', level: '[Product].[Line]', hierarchy: '[Product]', caption: 'Product › Line' } }],
    },
    { id: 'w-prompt', type: 'prompt', title: 'Line', showTitle: false, x: 6, y: 4, w: 3, h: 3, prompt: { parameter: 'line', control: 'buttons', multi: true, source: { type: 'static', values: ['Ships', 'Trains'] } } },
  ],
  parameters: [
    { name: 'line', label: 'Product line', defaults: [{ u: 'Ships', c: 'Ships' }] },
    { name: 'territory', label: 'territory', defaults: [] },
  ],
  exec: { widgets: { 'w-chart': { mdx: 'SELECT …' } } },
};

describe('migrateDashboard', () => {
  it('turns a version 1 file into one page whose lg layout is the old grid', () => {
    const s = migrateDashboard(structuredClone(v1));
    expect(s.version).toBe(2);
    expect(s.pages).toHaveLength(1);
    expect(s.pages[0].layouts.lg).toEqual([
      { i: 'w-kpi', x: 0, y: 0, w: 12, h: 4 },
      { i: 'w-chart', x: 0, y: 4, w: 6, h: 8 },
      { i: 'w-prompt', x: 6, y: 4, w: 3, h: 3 },
    ]);
    expect(s.pages[0].layouts.md).toBeUndefined();
  });

  it('keeps every widget setting but drops positions from widgets', () => {
    const s = migrateDashboard(structuredClone(v1));
    const chart = s.widgets.find((w) => w.id === 'w-chart')!;
    expect(chart).not.toHaveProperty('x');
    expect(chart).not.toHaveProperty('h');
    expect(chart.linkParameter).toBe('territory');
    expect(chart.bindings).toEqual(v1.widgets[1].bindings);
    expect(s.widgets.find((w) => w.id === 'w-prompt')!.prompt).toEqual(v1.widgets[2].prompt);
  });

  it('keeps title, description, theme, row height and the exec snapshot, and types parameters as members', () => {
    const s = migrateDashboard(structuredClone(v1));
    expect(s).toMatchObject({ title: 'Sales overview', description: 'Quarterly view', theme: 'slate', rowHeight: 40, exec: v1.exec });
    expect(s.parameters).toEqual([
      { name: 'line', label: 'Product line', type: 'members', defaults: [{ u: 'Ships', c: 'Ships' }] },
      { name: 'territory', label: 'territory', type: 'members', defaults: [] },
    ]);
  });

  it('treats a file without a version as version 1', () => {
    const { version: _v, ...noVersion } = structuredClone(v1);
    expect(migrateDashboard(noVersion).pages[0].layouts.lg).toHaveLength(3);
  });

  it('is idempotent on its own output', () => {
    const once = migrateDashboard(structuredClone(v1));
    expect(migrateDashboard(structuredClone(once))).toEqual(once);
  });

  it('repairs version 2 documents: stray, duplicate and missing placements', () => {
    const broken: DashboardSpec = {
      ...newDashboard(),
      widgets: [
        { id: 'a', type: 'text', title: 'A', showTitle: true },
        { id: 'b', type: 'text', title: 'B', showTitle: true },
        { id: 'c', type: 'text', title: 'C', showTitle: true },
      ],
      pages: [
        { id: 'p1', title: 'One', layouts: { lg: [{ i: 'a', x: 0, y: 0, w: 4, h: 3 }, { i: 'ghost', x: 4, y: 0, w: 4, h: 3 }], sm: [{ i: 'a', x: 0, y: 0, w: 12, h: 3 }, { i: 'b', x: 0, y: 3, w: 12, h: 3 }] } },
        { id: 'p2', title: 'Two', layouts: { lg: [{ i: 'b', x: 0, y: 0, w: 6, h: 3 }, { i: 'a', x: 6, y: 0, w: 6, h: 3 }] } },
      ],
    };
    const s = migrateDashboard(broken);
    expect(s.pages[0].layouts.lg.map((it) => it.i)).toEqual(['a', 'c']); // ghost dropped, c added
    expect(s.pages[0].layouts.lg[1]).toMatchObject({ x: 0, y: 3 }); // below a
    expect(s.pages[1].layouts.lg.map((it) => it.i)).toEqual(['b']); // a stays on page 1 only
    expect(s.pages[0].layouts.sm!.map((it) => it.i)).toEqual(['a']); // b lives on page 2
  });

  it('gives a version 2 document with no pages a first page holding every widget', () => {
    const s = migrateDashboard({ ...newDashboard(), pages: [], widgets: [{ id: 'a', type: 'text', title: 'A', showTitle: true }] });
    expect(s.pages).toHaveLength(1);
    expect(s.pages[0].layouts.lg.map((it) => it.i)).toEqual(['a']);
  });

  it('refuses files from a newer build and files that are not dashboards', () => {
    expect(() => migrateDashboard({ ...newDashboard(), version: 3 })).toThrow(/newer version/);
    expect(() => migrateDashboard({ kind: 'report', version: 1 })).toThrow(/not a Studio dashboard/);
    expect(() => migrateDashboard(null)).toThrow(/not a Studio dashboard/);
  });
});

describe('layout helpers', () => {
  const base = () => migrateDashboard(structuredClone(v1));

  it('adds a widget at the bottom of the page', () => {
    const { spec, widget } = addWidget(base(), { type: 'text', title: 'Note', showTitle: false }, { w: 4, h: 3 });
    expect(spec.widgets.at(-1)).toBe(widget);
    expect(spec.pages[0].layouts.lg.at(-1)).toEqual({ i: widget.id, x: 0, y: 12, w: 4, h: 3 });
    expect(pageOf(spec, widget.id)?.id).toBe('p1');
  });

  it('duplicates a widget just below the original', () => {
    const spec = duplicateWidget(base(), 'w-chart');
    expect(spec.widgets).toHaveLength(4);
    const copy = spec.widgets.at(-1)!;
    expect(copy).toMatchObject({ type: 'analysis', title: 'Sales by territory' });
    expect(copy.id).not.toBe('w-chart');
    expect(spec.pages[0].layouts.lg.at(-1)).toEqual({ i: copy.id, x: 0, y: 12, w: 6, h: 8 });
  });

  it('removes a widget from the widget list and from every breakpoint', () => {
    const s0 = base();
    s0.pages[0].layouts.sm = [{ i: 'w-chart', x: 0, y: 0, w: 12, h: 8 }];
    const s = removeWidget(s0, 'w-chart');
    expect(s.widgets.map((w) => w.id)).toEqual(['w-kpi', 'w-prompt']);
    expect(s.pages[0].layouts.lg.map((it) => it.i)).toEqual(['w-kpi', 'w-prompt']);
    expect(s.pages[0].layouts.sm).toEqual([]);
  });

  it('returns the same object when a layout change moves nothing (no empty undo steps)', () => {
    const s = base();
    expect(setLayout(s, 'p1', 'lg', s.pages[0].layouts.lg.map((it) => ({ ...it })))).toBe(s);
    const moved = setLayout(s, 'p1', 'lg', s.pages[0].layouts.lg.map((it) => (it.i === 'w-kpi' ? { ...it, h: 5 } : it)));
    expect(moved).not.toBe(s);
    expect(moved.pages[0].layouts.lg[0].h).toBe(5);
  });

  it('lists placed widgets; a phone without its own layout gets one worked out from desktop, without filters', () => {
    const s = base();
    expect(placedWidgets(s, 'p1').map(({ widget }) => widget.id)).toEqual(['w-kpi', 'w-chart', 'w-prompt']);
    expect(placedWidgets(s, 'p1', 'sm').map(({ widget }) => widget.id).sort()).toEqual(['w-chart', 'w-kpi']);
    expect(placedWidgets(s, 'p1', 'sm').every(({ item }) => item.x === 0 && item.w === 2)).toBe(true);
  });
});
