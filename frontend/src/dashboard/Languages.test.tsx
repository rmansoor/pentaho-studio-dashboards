/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetLanguage } from '@studio/common/lib/i18n';
import { FilterBar } from './FilterBar';
import { TimeBar } from './TimeBar';
import { toDateValue } from './time';

// Radix (the real menu and dialog) loads its own React copy under the test runner; plain stand-ins suffice here
vi.mock('@studio/common/components/ui', async (orig) => {
  const real = await orig<Record<string, unknown>>();
  return {
    ...real,
    Menu: ({ trigger, items }: { trigger: React.ReactNode; items: { label?: string }[] }) => (
      <>
        {trigger}
        <ul>{items.filter((it) => it.label).map((it) => <li key={it.label}>{it.label}</li>)}</ul>
      </>
    ),
    Modal: ({ open, children }: { open: boolean; children: React.ReactNode }) => (open ? <div role="dialog">{children}</div> : null),
  };
});
const { DashboardApp } = await import('./DashboardApp');

/* CWBA-54: the dashboard page in German and in Simplified Chinese. */

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
beforeEach(() => {
  // nothing on the server: every request is refused, so the page shows only what it has itself
  vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', { status: 404 })));
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  resetLanguage('en');
});

const page = async () => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await act(async () =>
    root.render(
      <QueryClientProvider client={qc}>
        <DashboardApp path={null} mode="edit" />
      </QueryClientProvider>,
    ),
  );
};
const labels = () => [...host.querySelectorAll('[aria-label]')].map((e) => e.getAttribute('aria-label'));

describe('the dashboard page in other languages (CWBA-54)', () => {
  it('a new dashboard in German', async () => {
    resetLanguage('de-DE');
    await page();
    expect(host.textContent).toContain('Ein leeres Dashboard');
    expect(host.textContent).toContain('Widget hinzufügen');
    expect(host.textContent).toContain('Mit Cube oder Modell beginnen');
    expect(labels()).toEqual(expect.arrayContaining(['Rückgängig', 'Mehr', 'Seite hinzufügen', 'Layout: Desktop']));
    // the toolbar menus have text (CWBA-785, DB1)
    for (const menu of ['Daten', 'Design']) expect(host.textContent).toContain(menu);
    expect(host.querySelector('[role="tab"]')?.textContent).toBe('Seite 1');
    // the Add widget menu
    expect(host.textContent).toContain('Analyse (Diagramm oder Pivot)');
    expect(host.textContent).toContain('Filtersteuerung');
  });

  it('a new dashboard in Simplified Chinese', async () => {
    resetLanguage('zh-CN');
    await page();
    expect(host.textContent).toContain('空仪表板');
    expect(host.textContent).toContain('添加组件');
    expect(labels()).toEqual(expect.arrayContaining(['撤销', '更多', '添加页面', '布局：桌面']));
    expect(host.textContent).toContain('数据');
    expect(host.querySelector('[role="tab"]')?.textContent).toBe('第 1 页');
    expect(host.textContent).toContain('分析（图表或透视表）');
  });

  it('stays English by default', async () => {
    await page();
    expect(host.textContent).toContain('An empty dashboard');
    expect(labels()).toEqual(expect.arrayContaining(['More', 'Layout: Desktop']));
    for (const menu of ['Layout', 'Data', 'Theme']) expect(host.textContent).toContain(menu);
  });

  it('the period and filter bars, with plurals and placeholders', async () => {
    resetLanguage('de');
    await act(async () =>
      root.render(
        <>
          <TimeBar time={{ parameter: 'period', compare: 'previous', asOf: '2005-05-31' }} value={[toDateValue('quarter')]} onValue={() => {}} onCompare={() => {}} />
          <FilterBar params={{ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }} parameters={[{ name: 'territory', label: 'Gebiet', type: 'members' } as never]} onClear={() => {}} onClearAll={() => {}} />
        </>,
      ),
    );
    expect(host.textContent).toContain('Quartal bis heute');
    expect(host.textContent).toContain('Vorperiode: ');
    expect(host.textContent).toContain('Gefiltert nach');
    expect(host.textContent).toContain('Gebiet: EMEA');
    expect(labels()).toContain('territory löschen');
  });
});
