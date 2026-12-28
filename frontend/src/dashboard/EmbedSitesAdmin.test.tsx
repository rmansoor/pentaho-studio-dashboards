/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const io = vi.hoisted(() => ({ getJson: vi.fn(), send: vi.fn() }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), getJson: io.getJson, send: io.send }));

const { EmbedSitesAdmin } = await import('./EmbedSitesAdmin');

const SERVER = ['https://portal.example.com', 'https://intranet.example.com'];
const settings = (more: object = {}) => ({ broken: false, server: SERVER, restricted: [], dashboards: [], ...more });

/** CWBA-821: the administrators' sites per dashboard. */
describe('the sites per dashboard', () => {
  let root: ReturnType<typeof createRoot>;
  let host: HTMLElement;
  const settle = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
  const show = async (path: string | null) => {
    await act(async () => root.render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><EmbedSitesAdmin path={path} /></QueryClientProvider>));
    await settle();
    await settle();
  };
  const button = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;
  const click = async (el: Element) => {
    await act(async () => { (el as HTMLElement).click(); });
    await settle();
  };

  beforeEach(() => {
    (globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
    vi.clearAllMocks();
    host = document.body.appendChild(document.createElement('div'));
    root = createRoot(host);
    io.send.mockImplementation(async (_m: string, _u: string, init: { body: string }) => new Response(JSON.stringify(settings(JSON.parse(init.body))), { status: 200 }));
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    host.remove();
  });

  it('says plainly when the file is broken, instead of showing empty lists', async () => {
    io.getJson.mockResolvedValue(settings({ broken: true }));
    await show('/public/Sales.xboard');
    expect(host.querySelector('[data-testid="embed-sites-broken"]')?.textContent).toContain('can’t be read');
    expect(host.querySelector('[data-testid="embed-sites-admin"]')).toBeNull();
    expect(host.querySelectorAll('input[type="checkbox"]').length).toBe(0);
  });

  it('adds the open dashboard with every server site, and saves a narrower list', async () => {
    io.getJson.mockResolvedValue(settings());
    await show('/public/Sales.xboard');
    await click(button('Add this dashboard'));
    const boxes = [...host.querySelectorAll('tbody input[type="checkbox"]')] as HTMLInputElement[];
    expect(boxes.map((b) => b.checked)).toEqual([true, true]);
    await click(boxes[0]);
    await click(button('Save'));
    expect(io.send).toHaveBeenCalledTimes(1);
    const [method, , init] = io.send.mock.calls[0];
    expect(method).toBe('PUT');
    expect(JSON.parse(init.body)).toEqual({ restricted: [], dashboards: [{ path: '/public/Sales.xboard', origins: ['https://intranet.example.com'] }] });
  });

  it('keeps a site to the listed dashboards, and never saves a site the server no longer lists', async () => {
    io.getJson.mockResolvedValue(settings({
      dashboards: [{ fileId: 'id-1', path: '/public/Sales.xboard', exists: false, origins: ['https://old.example.org', 'https://portal.example.com'] }],
    }));
    await show(null);
    expect(host.textContent).toContain('(dashboard deleted)');
    expect(host.textContent).toContain('is no longer allowed by the server');
    const onlyListed = host.querySelector('ul input[type="checkbox"]') as HTMLInputElement;
    await click(onlyListed);
    await click(button('Save'));
    expect(JSON.parse(io.send.mock.calls[0][2].body)).toEqual({
      restricted: ['https://portal.example.com'],
      dashboards: [{ fileId: 'id-1', origins: ['https://portal.example.com'] }],
    });
  });

  it('shows the server’s refusal', async () => {
    io.getJson.mockResolvedValue(settings());
    io.send.mockResolvedValue(new Response(JSON.stringify({ error: 'There’s no dashboard at /x.xboard' }), { status: 400 }));
    await show('/x.xboard');
    await click(button('Add this dashboard'));
    await click(button('Save'));
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('There’s no dashboard at /x.xboard');
  });
});
