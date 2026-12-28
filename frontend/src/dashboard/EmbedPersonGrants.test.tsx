/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const io = vi.hoisted(() => ({ getJson: vi.fn(), send: vi.fn() }));
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), getJson: io.getJson, send: io.send }));

const { EmbedPersonGrants } = await import('./EmbedPersonGrants');

const DAY = 24 * 3600 * 1000;
const REQUESTED = Date.UTC(2026, 11, 1);
const day = (ms: number) => new Date(ms).toLocaleDateString();
const grant = (more: object = {}) => ({
  id: 'aaaaaaaaaaaa', standing: 'requested', requestedBy: 'admin', requested: REQUESTED, lapses: REQUESTED + 14 * DAY,
  approved: null, ended: null, endedReason: null,
  sites: [{ origin: 'https://portal.example.com', host: 'portal.example.com', ascii: null },
    { origin: 'https://xn--bcher-kva.example:8443', host: 'bücher.example', ascii: 'xn--bcher-kva.example' }],
  dashboards: [{ path: '/public/Sales.xboard', title: 'Sales' }, { path: null, title: null }],
  maxHours: 4, expires: Date.now() + 30 * DAY, ips: ['203.0.113.7'], endsSoon: false, lastUsed: null, lastIp: null, seen: 'abc123', ...more,
});
const ok = (grants: object[]) => new Response(JSON.stringify({ grants }), { status: 200 });

/** CWBA-836 step 4: the person's own requests, in Sites that show your dashboards. */
describe('requests to show your dashboards as you', () => {
  let root: ReturnType<typeof createRoot>;
  let host: HTMLElement;
  const settle = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
  const show = async () => {
    await act(async () => root.render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><EmbedPersonGrants /></QueryClientProvider>));
    await settle();
    await settle();
  };
  const button = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text);
  const click = async (el: Element) => {
    await act(async () => { (el as HTMLElement).click(); });
    await settle();
  };
  const type = async (el: HTMLInputElement, value: string) => {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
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

  it('shows nothing when nobody asked', async () => {
    io.getJson.mockResolvedValue({ grants: [] });
    await show();
    expect(host.textContent).toBe('');
  });

  it('shows who asked, the sites with the host in bold and its ASCII form, the dashboards and what it means', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()] });
    await show();
    expect(host.textContent).toContain('Requests to show your dashboards as you');
    expect(host.textContent).toContain(`admin asked on ${day(REQUESTED)}`);
    expect(host.querySelector('[data-testid="my-grant-state"]')?.textContent).toBe(`Waiting for you (the request lapses on ${day(REQUESTED + 14 * DAY)})`);
    const bold = [...host.querySelectorAll('strong')].map((b) => b.textContent);
    expect(bold).toEqual(['portal.example.com', 'bücher.example']);
    expect(host.textContent).toContain('(xn--bcher-kva.example)');
    expect(host.textContent).toContain(':8443');
    const link = host.querySelector('a')!;
    expect(link.getAttribute('target')).toBe('_blank');
    expect(link.getAttribute('rel')).toContain('noopener');
    expect(host.textContent).toContain('A dashboard you can’t open any more');
    expect(host.textContent).toContain('for up to 30 days');
    expect(host.textContent).toContain('They will only ever show data you can see yourself.');
    expect(host.textContent).toContain('203.0.113.7');
  });

  it('approves with the password in the request body only, then forgets it', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()] });
    io.send.mockResolvedValue(ok([grant({ standing: 'approved', approved: REQUESTED + DAY, lapses: null })]));
    await show();
    const pw = host.querySelector('input[type="password"]') as HTMLInputElement;
    expect(pw.getAttribute('autocomplete')).toBe('current-password');
    await type(pw, 'correct horse');
    await act(async () => { host.querySelector('form')!.requestSubmit(); });
    await settle();
    const [method, url, init] = io.send.mock.calls[0];
    expect(method).toBe('POST');
    expect(url).toMatch(/\/embed\/mine\/aaaaaaaaaaaa\/approve$/);
    expect(url).not.toContain('correct');
    expect(JSON.parse(init.body)).toEqual({ seen: 'abc123', password: 'correct horse', page: `${window.location.pathname}${window.location.search}` });
    expect(host.querySelector('[data-testid="my-grant-state"]')?.textContent).toBe(`You approved this on ${day(REQUESTED + DAY)}`);
    expect(host.querySelector('input[type="password"]')).toBeNull();
    expect(button('End')).toBeTruthy();
  });

  it('shows the server’s refusal and empties the password field', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()] });
    io.send.mockResolvedValue(new Response(JSON.stringify({ error: 'The password isn’t right.' }), { status: 403 }));
    await show();
    const pw = host.querySelector('input[type="password"]') as HTMLInputElement;
    await type(pw, 'wrong');
    await act(async () => { host.querySelector('form')!.requestSubmit(); });
    await settle();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe('The password isn’t right.');
    expect((host.querySelector('input[type="password"]') as HTMLInputElement).value).toBe('');
  });

  it('declines without a password', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()] });
    io.send.mockResolvedValue(ok([grant({ standing: 'declined', ended: REQUESTED + DAY, lapses: null })]));
    await show();
    await click(button('Decline')!);
    expect(io.send.mock.calls[0][1]).toMatch(/\/embed\/mine\/aaaaaaaaaaaa\/decline$/);
    expect(io.send.mock.calls[0][2]).toEqual({});
    expect(host.querySelector('[data-testid="my-grant-state"]')?.textContent).toBe(`You declined this on ${day(REQUESTED + DAY)}`);
    expect(button('Approve')).toBeUndefined();
  });

  it('ends an approved grant, and reminds when it ends soon', async () => {
    io.getJson.mockResolvedValue({ grants: [grant({ standing: 'approved', approved: REQUESTED, lapses: null, endsSoon: true, lastUsed: REQUESTED + DAY, lastIp: '203.0.113.7' })] });
    io.send.mockResolvedValue(ok([grant({ standing: 'ended', ended: REQUESTED + 2 * DAY, endedReason: 'ended by the person', lapses: null })]));
    await show();
    expect(host.querySelector('[data-testid="my-grant-ends-soon"]')?.textContent).toContain('ask your administrator for a new grant');
    expect(host.textContent).toContain('Last used');
    expect(button('Approve')).toBeUndefined();
    await click(button('End')!);
    expect(io.send.mock.calls[0][1]).toMatch(/\/embed\/mine\/aaaaaaaaaaaa\/end$/);
    expect(host.querySelector('[data-testid="my-grant-state"]')?.textContent).toBe(`Ended on ${day(REQUESTED + 2 * DAY)}: ended by the person`);
    expect(button('End')).toBeUndefined();
  });

  /* step 4b: single sign-on accounts approve after a fresh sign-in at their identity provider */
  it('asks a single sign-on user for no password, and offers a fresh sign-in when the server wants one', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()], signIn: 'sso' });
    io.send.mockResolvedValue(new Response(JSON.stringify({
      error: 'To approve, sign in again at your identity provider. You’ll come back here; then approve within 5 minutes.',
      signInAgain: '/pentaho/oauth2/authorization/kc?reauth=1&return=%2Fpentaho%2Fx',
    }), { status: 403 }));
    await show();
    expect(host.querySelector('input[type="password"]')).toBeNull();
    await act(async () => { host.querySelector('form')!.requestSubmit(); });
    await settle();
    expect(JSON.parse(io.send.mock.calls[0][2].body)).toEqual({ seen: 'abc123', page: `${window.location.pathname}${window.location.search}` });
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('sign in again at your identity provider');
    const again = [...host.querySelectorAll('a')].find((a) => a.textContent === 'Sign in again')!;
    expect(again.getAttribute('href')).toBe('/pentaho/oauth2/authorization/kc?reauth=1&return=%2Fpentaho%2Fx');
  });

  it('never follows a fresh sign-in address that leaves this server', async () => {
    io.getJson.mockResolvedValue({ grants: [grant()], signIn: 'sso' });
    io.send.mockResolvedValue(new Response(JSON.stringify({ error: 'no', signInAgain: 'https://evil.example/' }), { status: 403 }));
    await show();
    await act(async () => { host.querySelector('form')!.requestSubmit(); });
    await settle();
    expect([...host.querySelectorAll('a')].find((a) => a.textContent === 'Sign in again')).toBeUndefined();
  });
});

