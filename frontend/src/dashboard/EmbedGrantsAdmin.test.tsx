import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const io = vi.hoisted(() => ({ getJson: vi.fn(), send: vi.fn() }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), getJson: io.getJson, send: io.send }));

const { EmbedGrantsAdmin } = await import('./EmbedGrantsAdmin');

const SERVER = ['https://portal.example.com', 'https://intranet.example.com'];
const KEY = 'hxe_0123456789ab_' + 'A'.repeat(43);
const grant = (more: object = {}) => ({
  id: 'aaaaaaaaaaaa', identity: 'kiosk', identityProblem: null, dashboards: [{ fileId: 'id-1', path: '/public/Sales.xboard', exists: true }],
  origins: [SERVER[0]], maxHours: 4, expires: Date.UTC(2027, 2, 1), expired: false, ips: [], createdBy: 'admin',
  keys: [{ id: '0123456789ab', created: 0, expires: Date.UTC(2027, 2, 1), retireAt: null, live: true, lastUsed: null, lastIp: null }], ...more,
});
const list = (grants: object[] = [], more: object = {}) => ({ broken: false, pepperMissing: false, server: SERVER, maxHours: 8, grants, ...more });

/** CWBA-819: the administrators' service identities and API keys. */
describe('the embed grants', () => {
  let root: ReturnType<typeof createRoot>;
  let host: HTMLElement;
  const settle = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
  const show = async (path: string | null) => {
    await act(async () => root.render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><EmbedGrantsAdmin path={path} /></QueryClientProvider>));
    await settle();
    await settle();
  };
  const button = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;
  const click = async (el: Element) => {
    await act(async () => { (el as HTMLElement).click(); });
    await settle();
  };
  const type = async (el: HTMLInputElement | HTMLTextAreaElement, value: string) => {
    await act(async () => {
      const set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value')!.set!;
      set.call(el, value);
      el.dispatchEvent(new Event('input', { bubbles: true }));
    });
  };

  beforeEach(() => {
    (globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
    vi.clearAllMocks();
    host = document.body.appendChild(document.createElement('div'));
    root = createRoot(host);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    host.remove();
  });

  it('shows "no IP limit" in red for a grant without addresses, and the addresses otherwise', async () => {
    io.getJson.mockResolvedValue(list([grant(), grant({ id: 'bbbbbbbbbbbb', identity: 'wall', ips: ['203.0.113.0/24'] })]));
    await show(null);
    const warnings = host.querySelectorAll('[data-testid="no-ip-limit"]');
    expect(warnings.length).toBe(1);
    expect(warnings[0].className).toContain('text-danger');
    expect(host.textContent).toContain('203.0.113.0/24');
    // a key is only ever shown by its id
    expect(host.textContent).toContain('hxe_0123456789ab_…');
  });

  it('makes a grant for the open dashboard with the chosen site and addresses', async () => {
    io.getJson.mockResolvedValue(list());
    io.send.mockResolvedValue(new Response(JSON.stringify(list([grant()])), { status: 200 }));
    await show('/public/Sales.xboard');
    await click(button('Add a service identity'));
    expect(host.textContent).toContain('Everyone on these sites sees what this identity sees');
    const form = host.querySelector('form')!;
    await type(form.querySelector('input')!, 'kiosk');
    await click([...form.querySelectorAll('input[type="checkbox"]')][0]);
    await type(form.querySelectorAll('textarea')[1], '203.0.113.7\n203.0.113.0/24');
    await act(async () => { form.requestSubmit(); });
    await settle();
    const [method, url, init] = io.send.mock.calls[0];
    expect(method).toBe('POST');
    expect(url).toMatch(/\/embed\/grants$/);
    expect(JSON.parse(init.body)).toEqual({
      identity: 'kiosk', dashboards: ['/public/Sales.xboard'], origins: [SERVER[0]], maxHours: 4, days: 90, ips: ['203.0.113.7', '203.0.113.0/24'],
    });
  });

  it('shows a new key once, and forgets it when done', async () => {
    io.getJson.mockResolvedValue(list([grant()]));
    io.send.mockResolvedValue(new Response(JSON.stringify({ key: KEY, keyId: '0123456789ab' }), { status: 200 }));
    await show(null);
    await click(button('New API key'));
    expect(io.send.mock.calls[0][0]).toBe('POST');
    expect(io.send.mock.calls[0][1]).toMatch(/\/embed\/grants\/aaaaaaaaaaaa\/keys$/);
    const shown = host.querySelector('[data-testid="new-key"] input') as HTMLInputElement;
    expect(shown.value).toBe(KEY);
    expect(host.textContent).toContain('shown only once');
    await click(button('Done'));
    expect(host.querySelector('[data-testid="new-key"]')).toBeNull();
    expect(host.innerHTML).not.toContain(KEY.slice(17));
  });

  it('says plainly when no key can work', async () => {
    io.getJson.mockResolvedValue(list([grant()], { pepperMissing: true }));
    await show(null);
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('embed-api-pepper');
  });

  it('shows the server’s refusal', async () => {
    io.getJson.mockResolvedValue(list());
    io.send.mockResolvedValue(new Response(JSON.stringify({ error: 'kiosk isn’t a service identity.' }), { status: 400 }));
    await show(null);
    await click(button('Add a service identity'));
    const form = host.querySelector('form')!;
    await type(form.querySelector('input')!, 'kiosk');
    await type(form.querySelector('textarea')!, '/public/Sales.xboard');
    await click([...form.querySelectorAll('input[type="checkbox"]')][0]);
    await act(async () => { form.requestSubmit(); });
    await settle();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('kiosk isn’t a service identity.');
  });
});
