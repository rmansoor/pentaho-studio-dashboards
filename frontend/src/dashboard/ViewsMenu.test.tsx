/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { dashboard } from './testFixtures';

const io = vi.hoisted(() => ({ load: vi.fn(), save: vi.fn() }));
vi.mock('./views', async (orig) => {
  const real = await orig<typeof import('./views')>();
  return { ...real, viewsApi: { load: io.load, save: io.save } };
});
// Radix (the real menu and dialog) loads its own React copy under the test runner; plain stand-ins suffice here
vi.mock('@studio/common/components/ui', async (orig) => {
  const real = await orig<Record<string, unknown>>();
  return {
    ...real,
    Menu: ({ trigger, items }: { trigger: React.ReactNode; items: { label?: string; icon?: React.ReactNode }[] }) => (
      <>
        {trigger}
        <ul>{items.filter((it) => it.label).map((it) => <li key={it.label}>{it.icon}{it.label}</li>)}</ul>
      </>
    ),
    Modal: ({ open, children }: { open: boolean; children: React.ReactNode }) => (open ? <div role="dialog">{children}</div> : null),
  };
});
const { ViewsMenu } = await import('./ViewsMenu');

afterEach(cleanup);

const spec = {
  ...dashboard([], [{ name: 'territory', label: 'Territory', type: 'members', defaults: [] }]),
  pages: [{ id: 'p1', title: 'One', layouts: { lg: [] } }, { id: 'p2', title: 'Two', layouts: { lg: [] } }],
};
const PATH = '/home/suzy/Sales.xboard';
const STORE = { path: PATH, views: [{ id: 'v1', name: 'EMEA', filters: 'f.territory=[Markets].[EMEA]', page: 'p2' }], defaultId: 'v1' };

function show(hash: string) {
  window.history.replaceState(null, '', `/pentaho/api/repos/x/xboard.view${hash}`);
  const setAll = vi.fn();
  const setPage = vi.fn();
  render(
    <QueryClientProvider client={new QueryClient()}>
      <ViewsMenu path={PATH} spec={spec} params={{ territory: [] }} setAll={setAll} pageId="p1" setPage={setPage} />
    </QueryClientProvider>,
  );
  return { setAll, setPage };
}

describe('ViewsMenu (CWBA-154)', () => {
  beforeEach(() => {
    io.load.mockReset().mockResolvedValue(STORE);
  });

  it('opens the dashboard with the user’s default view', async () => {
    const { setAll, setPage } = show('');
    await waitFor(() => expect(setAll).toHaveBeenCalledWith({ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }));
    expect(setPage).toHaveBeenCalledWith('p2');
    expect(io.load).toHaveBeenCalledWith(PATH);
  });

  it('marks the view showing now in the menu', async () => {
    show('#f.territory=[Markets].[EMEA]&page=p2');
    const row = await screen.findByText('EMEA (default)');
    expect(row.querySelector('[aria-label="Showing now"]')).toBeNull(); // the page differs: p1 is showing
    cleanup();
    render(
      <QueryClientProvider client={new QueryClient()}>
        <ViewsMenu path={PATH} spec={spec} params={{ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }} setAll={vi.fn()} pageId="p2" setPage={vi.fn()} />
      </QueryClientProvider>,
    );
    expect((await screen.findByText('EMEA (default)')).querySelector('[aria-label="Showing now"]')).not.toBeNull();
  });

  it('leaves a shared link’s filters alone', async () => {
    const { setAll } = show('#f.territory=[Markets].[APAC]');
    await waitFor(() => expect(io.load).toHaveBeenCalled());
    await screen.findByRole('button', { name: 'Saved views' });
    expect(setAll).not.toHaveBeenCalled();
  });

  it('does nothing without a default', async () => {
    io.load.mockResolvedValue({ ...STORE, defaultId: null });
    const { setAll } = show('');
    await waitFor(() => expect(io.load).toHaveBeenCalled());
    expect(setAll).not.toHaveBeenCalled();
  });
});
