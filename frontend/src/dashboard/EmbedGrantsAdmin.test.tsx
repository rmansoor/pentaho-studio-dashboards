/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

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

  /* CWBA-836: grants for a named person, who approves them before any key can be made. */
  const DAY = 24 * 3600 * 1000;
  const REQUESTED = Date.UTC(2026, 11, 1);
  const person = (standing: string, more: object = {}) => grant({
    id: 'cccccccccccc', kind: 'person', identity: 'bob', ips: ['203.0.113.7'], keys: [],
    person: { standing, requested: REQUESTED, lapses: standing === 'requested' ? REQUESTED + 14 * DAY : null,
      approved: standing === 'approved' ? REQUESTED + DAY : null, ended: null, endedReason: null, ...more },
  });
  const day = (ms: number) => new Date(ms).toLocaleDateString();

  it('asks a person for a grant: the addresses are required and the kind is sent', async () => {
    io.getJson.mockResolvedValue(list());
    io.send.mockResolvedValue(new Response(JSON.stringify(list([person('requested')])), { status: 200 }));
    await show('/public/Sales.xboard');
    await click(button('Add a grant for a person'));
    const form = host.querySelector('form')!;
    expect(form.getAttribute('aria-label')).toBe('New grant for a person');
    expect(host.textContent).toContain('Person (user name)');
    expect(form.querySelectorAll('textarea')[1].required).toBe(true);
    await type(form.querySelector('input')!, 'bob');
    await click([...form.querySelectorAll('input[type="checkbox"]')][0]);
    await type(form.querySelectorAll('textarea')[1], '203.0.113.7');
    expect(button('Send the request')).toBeTruthy();
    await act(async () => { form.requestSubmit(); });
    await settle();
    const [method, , init] = io.send.mock.calls[0];
    expect(method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({
      kind: 'person', identity: 'bob', dashboards: ['/public/Sales.xboard'], origins: [SERVER[0]], maxHours: 4, days: 90, ips: ['203.0.113.7'],
    });
  });

  it('shows a waiting request with no keys and no way to make one', async () => {
    io.getJson.mockResolvedValue(list([person('requested')]));
    await show(null);
    expect(host.textContent).toContain('For bob');
    expect(host.querySelector('[data-testid="person-state"]')?.textContent)
      .toBe(`Waiting for bob to approve (the request lapses on ${day(REQUESTED + 14 * DAY)})`);
    expect(button('New API key')).toBeUndefined();
    expect(button('Change')).toBeTruthy();
  });

  it('lets keys be made once the person approved', async () => {
    io.getJson.mockResolvedValue(list([person('approved', {}), grant()]));
    await show(null);
    const states = host.querySelectorAll('[data-testid="person-state"]');
    expect(states).toHaveLength(1);
    expect(states[0].textContent).toBe(`Approved on ${day(REQUESTED + DAY)}`);
    expect([...host.querySelectorAll('button')].filter((b) => b.textContent === 'New API key')).toHaveLength(2);
  });

  it('offers neither keys nor changes once a request was declined, ended or lapsed', async () => {
    const ENDED = REQUESTED + 3 * DAY;
    io.getJson.mockResolvedValue(list([
      person('declined', { ended: ENDED }),
      person('ended', { ended: ENDED, endedReason: 'the person ended it' }),
      person('lapsed'),
    ]));
    await show(null);
    expect([...host.querySelectorAll('[data-testid="person-state"]')].map((e) => e.textContent)).toEqual([
      `Declined on ${day(ENDED)}`,
      `Ended on ${day(ENDED)}: the person ended it`,
      `Lapsed on ${day(REQUESTED + 14 * DAY)}: nobody approved it in time`,
    ]);
    expect(button('New API key')).toBeUndefined();
    expect(button('Change')).toBeUndefined();
  });

  it('keeps a person grant’s end when it is changed, so a narrower change keeps the approval', async () => {
    const expires = Date.now() + 20 * DAY + 3600 * 1000;
    io.getJson.mockResolvedValue(list([person('approved', {}), grant()].map((g, i) => (i === 0 ? { ...g, expires } : g))));
    io.send.mockResolvedValue(new Response(JSON.stringify(list()), { status: 200 }));
    await show(null);
    await click(button('Change'));
    const form = host.querySelector('form')!;
    await act(async () => { form.requestSubmit(); });
    await settle();
    const body = JSON.parse(io.send.mock.calls[0][2].body);
    expect(body.kind).toBe('person');
    expect(body.days).toBe(20);
  });

  it('reminds the administrator when an approved grant ends within ten days', async () => {
    const expires = Date.now() + 5 * DAY;
    io.getJson.mockResolvedValue(list([{ ...person('approved', { endsSoon: true }), expires }]));
    await show(null);
    expect(host.querySelector('[data-testid="person-ends-soon"]')?.textContent)
      .toBe(`Ends on ${day(expires)}. To keep it, ask bob to approve a new grant.`);
  });
});

