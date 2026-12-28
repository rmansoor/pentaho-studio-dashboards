/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const io = vi.hoisted(() => ({ getJson: vi.fn(), postJson: vi.fn() }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), getJson: io.getJson, postJson: io.postJson }));
// As the other dialog tests: the kit's Modal (Radix) would bring the linked kit's own React
vi.mock('@studio/common/components/ui', async (orig) => ({
  ...(await orig<typeof import('@studio/common/components/ui')>()),
  Modal: ({ open, title, children, footer }: { open: boolean; title: string; children: React.ReactNode; footer?: React.ReactNode }) =>
    open ? <div role="dialog" aria-label={title}>{children}{footer}</div> : null,
}));

const { LOAD_QUERIES, SettingsRestoreBar, dashboardShows } = await import('./SettingsRestoreBar');

const QUERIES = { name: LOAD_QUERIES, preview: { queries: [{ name: 'Nightly load', connection: 'dw', sql: 'select max(loaded) from etl' }] } };
const BUILDER = { name: 'dashboard-builder.json', preview: { onlyCertified: true } };

/** CWBA-1025: the saved load-time queries are offered only where a dashboard reads one. */
describe('the settings restore bar', () => {
  let root: ReturnType<typeof createRoot>;
  let host: HTMLElement;
  const settle = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
  const show = async (shows?: (name: string) => boolean) => {
    await act(async () => root.render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><SettingsRestoreBar shows={shows} /></QueryClientProvider>));
    await settle();
    await settle();
  };
  const region = () => host.querySelector('[role="region"]');

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    io.getJson.mockResolvedValue({ pending: [QUERIES, BUILDER] });
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
  });

  it('shows everything waiting when nothing is picked', async () => {
    await show();
    expect(region()?.textContent).toMatch(/Load-time queries.*Dashboard builder settings/);
  });

  it('leaves the load-time queries out where they don’t belong', async () => {
    await show((name) => name !== LOAD_QUERIES);
    expect(region()?.textContent).toContain('Dashboard builder settings');
    expect(region()?.textContent).not.toContain('Load-time queries');
  });

  it('shows nothing when nothing that belongs here waits', async () => {
    io.getJson.mockResolvedValue({ pending: [QUERIES] });
    await show((name) => name !== LOAD_QUERIES);
    expect(region()).toBeNull();
  });

  it('shows only the load-time queries where they are chosen', async () => {
    await show((name) => name === LOAD_QUERIES);
    expect(region()?.textContent).toContain('Load-time queries');
    expect(region()?.textContent).not.toContain('Dashboard builder settings');
  });

  it('on a dashboard, offers the load-time queries only if it reads one', () => {
    expect(dashboardShows(undefined)(LOAD_QUERIES)).toBe(false); // a new dashboard
    expect(dashboardShows({ kind: undefined })(LOAD_QUERIES)).toBe(false); // a model's date column
    expect(dashboardShows({ kind: 'sql' })(LOAD_QUERIES)).toBe(true);
    expect(dashboardShows(undefined)('dashboard-builder.json')).toBe(true);
  });
});
