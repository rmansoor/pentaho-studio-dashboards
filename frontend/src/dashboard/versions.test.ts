/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DashboardSpec } from '@studio/common/lib/types';
import { addPage, moveToPage, renamePage } from './pages';
import { addWidget, newDashboard, removeWidget, setLayout } from './spec';
import { canonical, diffDashboards, versionsApi } from './versions';

/* CWBA-163: what changed between two saved versions of a dashboard. */

/** Version 1 as a designer saves it: a chart and a filter on one page. */
function v1(): DashboardSpec {
  let s = { ...newDashboard(), title: 'Sales' };
  s = addWidget(s, { type: 'analysis', title: 'Sales by territory', showTitle: true, path: '/public/sales.xview' }, { w: 6, h: 8 }, s.pages[0].id).spec;
  s = addWidget(s, { type: 'prompt', title: 'Territory', showTitle: true, prompt: { parameter: 'territory', control: 'buttons', multi: false, source: { type: 'static', values: ['EMEA', 'APAC'] } } }, { w: 3, h: 3 }, s.pages[0].id).spec;
  return { ...s, parameters: [{ name: 'territory', label: 'Territory', type: 'members', defaults: [] }] };
}
const idOf = (s: DashboardSpec, title: string) => s.widgets.find((w) => w.title === title)!.id;
const texts = (a: DashboardSpec, b: DashboardSpec) => diffDashboards(a, b).map((c) => c.text);

describe('diffDashboards (CWBA-163)', () => {
  it('tells nothing for the same dashboard, whatever order its keys are in and whatever snapshot it saved', () => {
    const a = v1();
    const b = JSON.parse(JSON.stringify({ ...a, exec: { widgets: { x: { mdx: 'SELECT' } } } }));
    expect(diffDashboards(a, b)).toEqual([]);
    expect(canonical({ b: 1, a: [2, { d: 3, c: undefined }] })).toBe(canonical({ a: [2, { d: 3 }], b: 1 }));
  });

  it('follows three edits, one version each: add, move and resize, reconfigure', () => {
    const one = v1();
    // edit 1: a KPI widget is added
    const two = addWidget(one, { type: 'kpi', title: 'Revenue', showTitle: true }, { w: 6, h: 4 }, one.pages[0].id).spec;
    // edit 2: the chart is moved down and made wider
    const chart = idOf(two, 'Sales by territory');
    const lg = two.pages[0].layouts.lg.map((it) => (it.i === chart ? { ...it, y: it.y + 4, w: 12 } : it));
    const three = setLayout(two, two.pages[0].id, 'lg', lg);
    // edit 3: the filter becomes a dropdown, the parameter gets a default, and the theme changes
    const filter = idOf(three, 'Territory');
    const four: DashboardSpec = {
      ...three,
      theme: 'dark',
      widgets: three.widgets.map((w) => (w.id === filter ? { ...w, prompt: { ...w.prompt!, control: 'dropdown' } } : w)),
      parameters: three.parameters.map((p) => ({ ...p, defaults: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] })),
    };

    expect(diffDashboards(one, two)).toEqual([{ kind: 'added', widgetId: idOf(two, 'Revenue'), text: '“Revenue” added on Page 1' }]);
    expect(diffDashboards(two, three).map((c) => [c.kind, c.text])).toEqual([
      ['moved', '“Sales by territory” moved'],
      ['resized', '“Sales by territory” resized from 6×8 to 12×8'],
    ]);
    expect(diffDashboards(three, four).map((c) => [c.kind, c.text])).toEqual([
      ['theme', 'Theme Light → Dark'],
      ['reconfigured', '“Territory” changed: filter control'],
      ['parameter', 'Parameter “Territory”: default values changed'],
    ]);
  });

  it('tells removed widgets, renames, pages and moves between pages', () => {
    const one = v1();
    const { spec: paged, pageId } = addPage(one);
    const chart = idOf(one, 'Sales by territory');
    let two = moveToPage(paged, chart, pageId);
    two = renamePage(two, pageId, 'Detail');
    two = removeWidget(two, idOf(one, 'Territory'));
    two = { ...two, title: 'Sales 2027', widgets: two.widgets.map((w) => (w.id === chart ? { ...w, title: 'Sales by region' } : w)), parameters: [] };
    expect(texts(one, two)).toEqual([
      'Title “Sales” → “Sales 2027”',
      'Page “Detail” added',
      '“Territory” removed',
      '“Sales by region” moved to Detail',
      '“Sales by territory” renamed “Sales by region”',
      'Parameter “Territory” removed',
    ]);
    expect(texts(two, one)).toContain('Page “Detail” removed');
    expect(texts(two, one)).toContain('Parameter “Territory” added');
  });

  it('tells a page rename, page order, phone layouts and dashboard settings', () => {
    const { spec: one } = addPage(v1());
    const two: DashboardSpec = {
      ...one,
      pages: [{ ...one.pages[1], title: 'Second' }, { ...one.pages[0], layouts: { ...one.pages[0].layouts, sm: [] } }],
      refresh: { seconds: 60 },
      applyFilters: 'button',
    };
    expect(texts(one, two)).toEqual([
      'Page “Page 2” renamed “Second”',
      'Pages put in another order',
      'Tablet or phone layout changed',
      'When filters apply changed',
      'Auto refresh changed',
    ]);
  });

  it('tells a parameter’s label, type and cascading changes', () => {
    const one = v1();
    const two: DashboardSpec = { ...one, parameters: [{ ...one.parameters[0], label: 'Region', type: 'dateRange', dependsOn: ['year'] }] };
    expect(texts(one, two)).toEqual([
      'Parameter “Region”: label “Territory” → “Region”',
      'Parameter “Region”: type members → dateRange',
      'Parameter “Region”: other filters it depends on changed',
    ]);
  });
});

describe('versionsApi (CWBA-163)', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists through the plugin and reads a version upgraded to the current format', async () => {
    const urls: string[] = [];
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      urls.push(url);
      if (url.includes('/versions?')) return new Response(JSON.stringify({ enabled: true, versions: [{ id: '1.1', date: '2026-12-23T10:00:00Z', author: 'admin' }] }), { status: 200 });
      return new Response(JSON.stringify({ version: 1, kind: 'dashboard', title: 'Old', theme: 'light', rowHeight: 40, widgets: [], parameters: [] }), { status: 200 });
    }));
    expect((await versionsApi.list('/public/a b.xboard')).versions[0].id).toBe('1.1');
    const old = await versionsApi.read('/public/a b.xboard', '1.0');
    expect(old.version).toBe(2);
    expect(old.pages).toHaveLength(1);
    expect(urls).toEqual([
      '/pentaho/plugin/studio-dashboards/api/file/versions?path=%2Fpublic%2Fa%20b.xboard',
      '/pentaho/plugin/studio-dashboards/api/file/version?path=%2Fpublic%2Fa%20b.xboard&id=1.0',
    ]);
  });
});
