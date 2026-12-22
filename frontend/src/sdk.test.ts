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
