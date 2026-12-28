/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it, vi } from 'vitest';
import { contentHeight, createBridge, fromHost, toHost } from './hostBridge';
import type { ParamState } from './params';

const PORTAL = 'https://portal.example.com';

function setup(origins = [PORTAL]) {
  const self = new EventTarget();
  const host = { postMessage: vi.fn() };
  const other = { postMessage: vi.fn() };
  const setParameters = vi.fn();
  const refresh = vi.fn();
  const current: ParamState = { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] };
  const bridge = createBridge({
    origins,
    self: self as unknown as Window,
    host: host as unknown as Window,
    known: ['territory', 'year'],
    setParameters,
    refresh,
    current: () => current,
  });
  const send = (data: unknown, origin = PORTAL, source: unknown = host) =>
    self.dispatchEvent(Object.assign(new Event('message'), { data, origin, source }));
  return { bridge, host, other, setParameters, refresh, send };
}

describe('the dashboard view and the page embedding it (CWBA-156)', () => {
  it('answers a listed page that says hello, only at its own origin', () => {
    const t = setup();
    t.send({ type: 'helix:hello' });
    expect(t.bridge.origin()).toBe(PORTAL);
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:ready', parameters: { territory: ['[Markets].[EMEA]'] } }, PORTAL);
    for (const call of t.host.postMessage.mock.calls) expect(call[1]).not.toBe('*');
  });

  it('ignores a page whose origin is not listed', () => {
    const t = setup();
    t.send({ type: 'helix:hello' }, 'https://evil.example.net');
    t.send({ type: 'helix:setParameters', parameters: { territory: ['[Markets].[APAC]'] } }, 'https://evil.example.net');
    t.send({ type: 'helix:refresh' }, 'https://evil.example.net');
    // near misses of a listed origin are other origins
    for (const o of ['https://portal.example.com.evil.net', 'http://portal.example.com', 'https://portal.example.com:444', 'null'])
      t.send({ type: 'helix:hello' }, o);
    expect(t.bridge.origin()).toBeNull();
    expect(t.host.postMessage).not.toHaveBeenCalled();
    expect(t.setParameters).not.toHaveBeenCalled();
    expect(t.refresh).not.toHaveBeenCalled();
  });

  it('ignores messages from any window but the one framing the view', () => {
    const t = setup();
    t.send({ type: 'helix:hello' }, PORTAL, t.other);
    expect(t.bridge.origin()).toBeNull();
    t.send({ type: 'helix:hello' });
    t.send({ type: 'helix:refresh' }, PORTAL, t.other);
    expect(t.refresh).not.toHaveBeenCalled();
  });

  it('with nothing listed, nobody is answered', () => {
    const t = setup([]);
    t.send({ type: 'helix:hello' });
    expect(t.host.postMessage).not.toHaveBeenCalled();
  });

  it('says nothing before the hello, and acts on commands only after it', () => {
    const t = setup();
    t.bridge.parametersChanged({});
    t.bridge.widgetClick('w1', 'territory', []);
    t.bridge.resize(400);
    t.send({ type: 'helix:refresh' });
    t.send({ type: 'helix:setParameters', parameters: { year: ['n:2004'] } });
    expect(t.host.postMessage).not.toHaveBeenCalled();
    expect(t.refresh).not.toHaveBeenCalled();
    expect(t.setParameters).not.toHaveBeenCalled();
  });

  it('a second listed origin cannot take over the conversation', () => {
    const t = setup([PORTAL, 'https://intranet.example.com']);
    t.send({ type: 'helix:hello' });
    t.send({ type: 'helix:refresh' }, 'https://intranet.example.com');
    t.send({ type: 'helix:hello' }, 'https://intranet.example.com');
    expect(t.bridge.origin()).toBe(PORTAL);
    expect(t.refresh).not.toHaveBeenCalled();
    t.send({ type: 'helix:refresh' });
    expect(t.refresh).toHaveBeenCalledTimes(1);
  });

  it('sets parameters, refreshes, and reports changes, clicks and its height to the page', () => {
    const t = setup();
    t.send({ type: 'helix:hello' });
    t.send({ type: 'helix:setParameters', parameters: { territory: ['[Markets].[APAC]'], year: ['n:2004'], unknown: ['x'] } });
    expect(t.setParameters).toHaveBeenCalledWith({
      territory: [{ u: '[Markets].[APAC]', c: 'APAC' }],
      year: [expect.objectContaining({ u: 'n:2004' })],
    });
    t.send({ type: 'helix:refresh' });
    expect(t.refresh).toHaveBeenCalledTimes(1);
    t.bridge.parametersChanged({ territory: [] });
    t.bridge.widgetClick('sales-by-region', 'territory', [{ u: '[Markets].[NA]', c: 'NA' }]);
    t.bridge.resize(812.4);
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:parametersChanged', parameters: { territory: [] } }, PORTAL);
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:widgetClick', widget: 'sales-by-region', parameter: 'territory', values: ['[Markets].[NA]'] }, PORTAL);
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:resize', height: 813 }, PORTAL);
  });

  it('tells the page its height once it says hello, then only when it changes', () => {
    const t = setup();
    t.bridge.resize(700);
    t.send({ type: 'helix:hello' });
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:resize', height: 700 }, PORTAL);
    t.host.postMessage.mockClear();
    t.bridge.resize(700);
    expect(t.host.postMessage).not.toHaveBeenCalled();
    t.bridge.resize(900);
    expect(t.host.postMessage).toHaveBeenCalledWith({ type: 'helix:resize', height: 900 }, PORTAL);
  });

  it('counts what the dashboard area hides when measuring', () => {
    document.body.innerHTML = '<div data-embed-scroll></div>';
    const area = document.querySelector('[data-embed-scroll]') as HTMLElement;
    Object.defineProperty(document.documentElement, 'scrollHeight', { configurable: true, value: 600 });
    Object.defineProperty(area, 'clientHeight', { configurable: true, value: 500 });
    Object.defineProperty(area, 'scrollHeight', { configurable: true, value: 1200 });
    expect(contentHeight(document)).toBe(1300);
    document.body.innerHTML = '';
    expect(contentHeight(document)).toBe(600);
  });

  it('stops listening when closed', () => {
    const t = setup();
    t.bridge.close();
    t.send({ type: 'helix:hello' });
    expect(t.host.postMessage).not.toHaveBeenCalled();
  });
});

describe('parameters from a page are read like a shared link', () => {
  it('drops unknown names, non-strings and malformed member names (they would reach MDX)', () => {
    expect(fromHost({ territory: ['[Markets].[EMEA]', 5, '[bad'], other: ['x'] }, ['territory'])).toEqual({ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] });
    expect(fromHost({ territory: [] }, ['territory'])).toEqual({ territory: [] });
    expect(fromHost('territory=x', ['territory'])).toEqual({});
    expect(fromHost(null, ['territory'])).toEqual({});
    expect(fromHost(['x'], ['territory'])).toEqual({});
  });

  it('round-trips through what the page is told', () => {
    const p: ParamState = { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], year: [] };
    expect(fromHost(toHost(p), ['territory', 'year'])).toEqual(p);
  });
});
