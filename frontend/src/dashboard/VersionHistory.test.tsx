/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DashboardSpec } from '@studio/common/lib/types';
import { addWidget, newDashboard } from './spec';

// Radix (the real dialog) loads its own React copy under the test runner; a plain stand-in suffices here
vi.mock('@studio/common/components/ui', async (orig) => {
  const real = await orig<Record<string, unknown>>();
  return { ...real, Modal: ({ open, children }: { open: boolean; children: React.ReactNode }) => (open ? <div role="dialog">{children}</div> : null) };
});
const { VersionHistory } = await import('./VersionHistory');

/* CWBA-163: the version history dialog. */

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** Version 1.0 and three edits: 1.1 adds a KPI, 1.2 renames the chart, 1.3 changes the theme. */
const V: Record<string, DashboardSpec> = {};
{
  const base = addWidget({ ...newDashboard(), title: 'Sales' }, { type: 'analysis', title: 'Chart', showTitle: true }, { w: 6, h: 8 }, 'p1');
  V['1.0'] = { ...base.spec, pages: base.spec.pages };
  V['1.1'] = addWidget(V['1.0'], { type: 'kpi', title: 'Revenue', showTitle: true }, { w: 6, h: 4 }, V['1.0'].pages[0].id).spec;
  V['1.2'] = { ...V['1.1'], widgets: V['1.1'].widgets.map((w) => (w.title === 'Chart' ? { ...w, title: 'Sales chart' } : w)) };
  V['1.3'] = { ...V['1.2'], theme: 'ocean' };
}
const LIST = ['1.3', '1.2', '1.1', '1.0'].map((id, i) => ({ id, date: `2026-12-2${3 - i}T10:00:00Z`, author: i === 1 ? 'suzy' : 'admin' }));

let host: HTMLDivElement;
let root: Root;
let enabled = true;
beforeEach(() => {
  enabled = true;
  vi.stubGlobal('fetch', vi.fn(async (url: string) => {
    if (url.includes('/versions?')) return new Response(JSON.stringify({ enabled, versions: enabled ? LIST : LIST.slice(0, 1) }), { status: 200 });
    const id = new URL(url, 'http://x').searchParams.get('id')!;
    return new Response(JSON.stringify(V[id]), { status: 200 });
  }));
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const settle = async () => {
  for (let i = 0; i < 6; i++) await act(async () => new Promise((r) => setTimeout(r, 0)));
};
async function show(onPreview = vi.fn(), onRestore = vi.fn()) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await act(async () => root.render(<QueryClientProvider client={qc}><VersionHistory open onClose={() => {}} path="/public/s.xboard" onPreview={onPreview} onRestore={onRestore} /></QueryClientProvider>));
  await settle();
  return { onPreview, onRestore };
}
const changes = () => [...host.querySelectorAll('[data-testid="version-changes"] li')].map((li) => li.textContent);
const pick = async (id: string) => {
  await act(async () => (host.querySelector(`[data-version-id="${id}"]`) as HTMLButtonElement).click());
  await settle();
};
const button = (name: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(name));

describe('VersionHistory (CWBA-163)', () => {
  it('shows each of three edits in its own version, and the first as the first', async () => {
    await show();
    expect(host.querySelectorAll('ol li')).toHaveLength(4);
    expect(host.querySelector('ol li')!.textContent).toContain('Current');
    expect(changes()).toEqual(['Theme Light → Ocean']);
    // the current version can't be restored or previewed: it is what's open
    expect(button('Restore this version')).toBeUndefined();
    await pick('1.2');
    expect(changes()).toEqual(['“Chart” renamed “Sales chart”']);
    expect(host.textContent).toContain('suzy');
    await pick('1.1');
    expect(changes()).toEqual(['“Revenue” added on Page 1']);
    await pick('1.0');
    expect(host.textContent).toContain('The first saved version.');
  });

  it('previews and restores the chosen version', async () => {
    const { onPreview, onRestore } = await show();
    await pick('1.0');
    await act(async () => button('Preview')!.click());
    expect(onPreview).toHaveBeenCalledWith(expect.objectContaining({ id: '1.0' }), expect.objectContaining({ title: 'Sales', theme: 'light' }));
    await act(async () => button('Restore this version')!.click());
    expect(onRestore.mock.calls[0][0].id).toBe('1.0');
    expect(onRestore.mock.calls[0][1].widgets).toHaveLength(1);
  });

  it('says so when the server keeps no versions', async () => {
    enabled = false;
    await show();
    expect(host.textContent).toContain('repository versioning is off');
  });
});
