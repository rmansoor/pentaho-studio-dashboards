/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { beforeAll, describe, expect, it, vi } from 'vitest';

const SERVER = 'https://helix.example.com';

type Element = HTMLElement & { setParameters(p: unknown): void; refresh(): void };

beforeAll(async () => {
  // @ts-expect-error a plain script, no types
  await import('../public/sdk/studio-dashboard.js');
});

function make(attrs: Record<string, string>) {
  const el = document.createElement('studio-dashboard') as Element;
  for (const [k, v] of Object.entries(attrs)) el.setAttribute(k, v);
  document.body.appendChild(el);
  const frame = el.querySelector('iframe')!;
  const post = vi.spyOn(frame.contentWindow!, 'postMessage');
  const send = (data: unknown, origin = SERVER, source: unknown = frame.contentWindow) =>
    window.dispatchEvent(Object.assign(new Event('message'), { data, origin, source }));
  return { el, frame, post, send };
}

describe('<studio-dashboard> (CWBA-156)', () => {
  it('frames the dashboard view with its parameters in the address', () => {
    const { frame } = make({ server: `${SERVER}/pentaho/`, path: '/public/Sales/Q1 Overview.xboard', parameters: '{"territory":["[Markets].[EMEA]"],"year":[]}' });
    expect(frame.getAttribute('src')).toBe(`${SERVER}/pentaho/api/repos/:public:Sales:Q1%20Overview.xboard/xboard.view#f.territory=%5BMarkets%5D.%5BEMEA%5D&f.year=`);
  });

  it('says hello to the server origin only, never to "*", until the dashboard answers', () => {
    vi.useFakeTimers();
    try {
      const { frame, post, send } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
      frame.dispatchEvent(new Event('load'));
      vi.advanceTimersByTime(1000);
      expect(post.mock.calls.length).toBe(5);
      send({ type: 'helix:ready', parameters: {} });
      vi.advanceTimersByTime(1000);
      expect(post.mock.calls.length).toBe(5);
      for (const c of post.mock.calls) expect(c).toEqual([{ type: 'helix:hello' }, SERVER]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('stops saying hello after 30 seconds without an answer', () => {
    vi.useFakeTimers();
    try {
      const { frame, post } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
      frame.dispatchEvent(new Event('load'));
      vi.advanceTimersByTime(60_000);
      expect(post.mock.calls.length).toBe(120);
    } finally {
      vi.useRealTimers();
    }
  });

  it('holds commands until the dashboard is ready, then sends them to the server origin', () => {
    const { el, post, send } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
    const ready = vi.fn();
    el.addEventListener('ready', ready);
    el.setParameters({ territory: ['[Markets].[NA]'] });
    el.refresh();
    expect(post).not.toHaveBeenCalled();
    send({ type: 'helix:ready', parameters: { territory: [] } });
    expect(ready).toHaveBeenCalledTimes(1);
    expect(post).toHaveBeenCalledWith({ type: 'helix:setParameters', parameters: { territory: ['[Markets].[NA]'] } }, SERVER);
    expect(post).toHaveBeenCalledWith({ type: 'helix:refresh' }, SERVER);
  });

  it('passes on parameter changes and widget clicks as events', () => {
    const { el, send } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
    const changes = vi.fn();
    const clicks = vi.fn();
    el.addEventListener('parameterschange', (e) => changes((e as CustomEvent).detail));
    el.addEventListener('widgetclick', (e) => clicks((e as CustomEvent).detail));
    send({ type: 'helix:parametersChanged', parameters: { territory: ['[Markets].[EMEA]'] } });
    send({ type: 'helix:widgetClick', widget: 'w1', parameter: 'territory', values: ['[Markets].[EMEA]'] });
    expect(changes).toHaveBeenCalledWith({ parameters: { territory: ['[Markets].[EMEA]'] } });
    expect(clicks).toHaveBeenCalledWith({ widget: 'w1', parameter: 'territory', values: ['[Markets].[EMEA]'] });
  });

  it('ignores messages from another origin or another window', () => {
    const { el, frame, send } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
    const any = vi.fn();
    for (const t of ['ready', 'parameterschange', 'widgetclick']) el.addEventListener(t, any);
    send({ type: 'helix:ready' }, 'https://evil.example.net');
    send({ type: 'helix:parametersChanged', parameters: {} }, 'https://helix.example.com.evil.net');
    send({ type: 'helix:widgetClick', widget: 'w' }, SERVER, window);
    send({ type: 'helix:resize', height: 5000 }, 'https://evil.example.net');
    expect(any).not.toHaveBeenCalled();
    expect(frame.style.height).toBe('600px');
  });

  it('follows the dashboard height unless one is set', () => {
    const { frame, send } = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard' });
    send({ type: 'helix:resize', height: 812 });
    expect(frame.style.height).toBe('812px');
    const fixed = make({ server: `${SERVER}/pentaho`, path: '/public/a.xboard', height: '300px' });
    fixed.send({ type: 'helix:resize', height: 812 });
    expect(fixed.frame.style.height).toBe('300px');
  });
});

describe('<studio-dashboard mode="token"> in another site (CWBA-715)', () => {
  function token() {
    const el = document.createElement('studio-dashboard') as Element;
    el.setAttribute('mode', 'token');
    el.setAttribute('server', `${SERVER}/pentaho/`);
    el.setAttribute('path', '/public/Sales.xboard');
    document.body.appendChild(el);
    const popup = { closed: false };
    const open = vi.spyOn(window, 'open').mockReturnValue(popup as unknown as Window);
    const send = (data: unknown, source: unknown, origin = SERVER) =>
      window.dispatchEvent(Object.assign(new Event('message'), { data, origin, source }));
    const allow = () => {
      el.querySelector('button')!.click();
      const url = new URL(open.mock.calls.at(-1)![0] as string);
      return url.searchParams.get('nonce')!;
    };
    return { el, popup, open, send, allow };
  }

  it('asks in a window of the server, opened by a click, with this page as the site and a fresh nonce', () => {
    const { el, open, allow } = token();
    expect(el.querySelector('iframe')).toBeNull();
    const nonce = allow();
    const url = new URL(open.mock.calls[0][0] as string);
    expect(url.origin + url.pathname).toBe(`${SERVER}/pentaho/plugin/studio-dashboards/api/embed/authorize`);
    expect(url.searchParams.get('path')).toBe('/public/Sales.xboard');
    expect(url.searchParams.get('origin')).toBe(window.location.origin);
    expect(nonce).toMatch(/^[0-9a-f]{36}$/);
    open.mockRestore();
  });

  it('takes the token only from its own window, with its nonce, from the server, and hands it to its frame only', () => {
    const { el, popup, open, send, allow } = token();
    const nonce = allow();
    send({ type: 'helix-embed-launch', token: 'T', nonce: 'other' }, popup);
    send({ type: 'helix-embed-launch', token: 'T', nonce }, popup, 'https://evil.example.net');
    send({ type: 'helix-embed-launch', token: 'T', nonce }, window);
    expect(el.querySelector('iframe')).toBeNull();
    send({ type: 'helix-embed-launch', token: 'T', nonce }, popup);
    const frame = el.querySelector('iframe')!;
    expect(frame.getAttribute('src')).toBe(`${SERVER}/pentaho/plugin/studio-dashboards/api/embed/view`);
    expect(frame.referrerPolicy).toBe('no-referrer');
    const post = vi.spyOn(frame.contentWindow!, 'postMessage');
    send({ type: 'helix-embed-ready' }, window); // not the frame
    expect(post).not.toHaveBeenCalled();
    send({ type: 'helix-embed-ready' }, frame.contentWindow);
    expect(post).toHaveBeenCalledWith({ type: 'helix-embed-launch', token: 'T', nonce }, SERVER);
    // handed over once, not kept
    send({ type: 'helix-embed-ready' }, frame.contentWindow);
    expect(post).toHaveBeenCalledTimes(1);
    open.mockRestore();
  });

  it('says when it is shown, and brings the button back when the token ends', () => {
    const { el, popup, open, send, allow } = token();
    const ready = vi.fn();
    const ended = vi.fn();
    el.addEventListener('ready', ready);
    el.addEventListener('embedend', ended);
    const nonce = allow();
    send({ type: 'helix-embed-launch', token: 'T', nonce }, popup);
    const frame = el.querySelector('iframe')!;
    send({ type: 'helix-embed-started', nonce }, frame.contentWindow);
    expect(ready).toHaveBeenCalledTimes(1);
    send({ type: 'helix-embed-ended', nonce }, frame.contentWindow);
    expect(ended).toHaveBeenCalledTimes(1);
    expect(el.querySelector('iframe')).toBeNull();
    expect(el.querySelector('button')).not.toBeNull();
    open.mockRestore();
  });

  it('reports a refusal in the window', () => {
    const { el, popup, open, send, allow } = token();
    const denied = vi.fn();
    el.addEventListener('embeddenied', denied);
    const nonce = allow();
    send({ type: 'helix-embed-denied', nonce }, popup);
    expect(denied).toHaveBeenCalledTimes(1);
    expect(el.querySelector('iframe')).toBeNull();
    open.mockRestore();
  });
});
