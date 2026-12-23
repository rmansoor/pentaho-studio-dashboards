import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

/** CWBA-715: the page the server frames in another site (backend/.../embed/app.js, a plain script). */
const SITE = 'https://portal.example.com';

interface View {
  start(win: unknown, doc: Document, fetchFn: unknown): void;
  text: Record<string, string>;
}
let view: View;

beforeAll(() => {
  const file = resolve(process.cwd(), '../backend/src/main/resources/org/pentaho/studio/dashboards/embed/app.js');
  (window as unknown as Record<string, unknown>).__HELIX_EMBED_NO_AUTOSTART__ = true;
  new Function(readFileSync(file, 'utf8')).call(window);
  view = (window as unknown as { HelixEmbedView: View }).HelixEmbedView;
});

afterEach(() => {
  document.body.innerHTML = '';
});

const reply = (status: number, body?: unknown) => ({
  ok: status >= 200 && status < 300,
  status,
  json: async () => body,
  blob: async () => new Blob(['%PDF'], { type: 'application/pdf' }),
});

function frame(opts: { topLevel?: boolean; replies?: Record<string, ReturnType<typeof reply>[]> } = {}) {
  document.body.innerHTML = '<main id="helix-embed"></main>';
  const listeners: ((e: unknown) => void)[] = [];
  const parent = { postMessage: vi.fn() };
  const timers: (() => void)[] = [];
  const win: Record<string, unknown> = {
    parent,
    addEventListener: (_: string, f: (e: unknown) => void) => listeners.push(f),
    setTimeout: vi.fn((f: () => void) => timers.push(f)),
    clearTimeout: vi.fn(),
    URL: { createObjectURL: vi.fn(() => 'blob:pdf'), revokeObjectURL: vi.fn() },
  };
  if (opts.topLevel) win.parent = win;
  const queue = { session: [reply(200, { token: 'VIEW1', expiresIn: 600, title: 'Sales', origin: SITE })], dashboard: [reply(200)], refresh: [reply(200, { token: 'VIEW2', expiresIn: 600, origin: SITE })], ...opts.replies };
  const fetchFn = vi.fn(async (path: keyof typeof queue) => (queue[path].length > 1 ? queue[path].shift()! : queue[path][0]));
  view.start(win, document, fetchFn);
  const send = (data: unknown, origin = SITE, source: unknown = win.parent) => listeners.forEach((f) => f({ data, origin, source }));
  const main = document.getElementById('helix-embed')!;
  return { win, parent, fetchFn, send, timers, main };
}

const flush = () => new Promise((r) => setTimeout(r, 0));
const launch = { type: 'helix-embed-launch', token: 'LAUNCH', nonce: 'N1' };

describe('the embedded view (CWBA-715)', () => {
  it('refuses to run when opened on its own, not in a frame', () => {
    const f = frame({ topLevel: true });
    expect(f.main.textContent).toBe(view.text.topLevel);
    expect(f.fetchFn).not.toHaveBeenCalled();
  });

  it('says it is ready, carrying nothing, and waits for its parent', () => {
    const f = frame();
    expect(f.parent.postMessage).toHaveBeenCalledWith({ type: 'helix-embed-ready' }, '*');
    expect(f.main.textContent).toBe(view.text.waiting);
  });

  it('takes the launch token from its parent frame only', async () => {
    const f = frame();
    f.send(launch, SITE, { postMessage() {} }); // another window
    f.send({ type: 'helix-embed-launch' }); // no token
    f.send('LAUNCH');
    await flush();
    expect(f.fetchFn).not.toHaveBeenCalled();
  });

  it('exchanges the token without cookies, tells the parent, and shows the dashboard', async () => {
    const f = frame();
    f.send(launch);
    await flush();
    await flush();
    await flush();
    const [path, init] = f.fetchFn.mock.calls[0] as unknown as [string, RequestInit & { headers: Record<string, string> }];
    expect(path).toBe('session');
    expect(init.credentials).toBe('omit');
    expect(init.headers).toEqual({ 'X-Helix-Embed': 'LAUNCH', 'X-Helix-Embed-Parent': SITE });
    expect(f.parent.postMessage).toHaveBeenCalledWith({ type: 'helix-embed-started', nonce: 'N1' }, SITE);
    const [p2, i2] = f.fetchFn.mock.calls[1] as unknown as [string, { headers: Record<string, string> }];
    expect(p2).toBe('dashboard');
    expect(i2.headers['X-Helix-Embed']).toBe('VIEW1');
    expect((f.main.querySelector('object') as HTMLObjectElement).data).toContain('blob:pdf');
    expect(document.title).toBe('Sales');
    // a second token is not taken
    f.send({ ...launch, token: 'OTHER' });
    await flush();
    expect(f.fetchFn).toHaveBeenCalledTimes(2);
  });

  it('renews its token a minute before it ends', async () => {
    const f = frame();
    f.send(launch);
    for (let i = 0; i < 4; i++) await flush();
    expect(f.win.setTimeout).toHaveBeenCalledWith(expect.any(Function), 540_000);
    f.timers[0]();
    await flush();
    const last = f.fetchFn.mock.calls.at(-1) as unknown as [string, { headers: Record<string, string> }];
    expect(last[0]).toBe('refresh');
    expect(last[1].headers['X-Helix-Embed']).toBe('VIEW1');
  });

  it('ends, and tells its parent, when the server refuses the token', async () => {
    const f = frame({ replies: { session: [reply(401)] } });
    f.send(launch);
    for (let i = 0; i < 3; i++) await flush();
    expect(f.main.textContent).toBe(view.text.ended);
    expect(f.parent.postMessage).toHaveBeenCalledWith({ type: 'helix-embed-ended', nonce: 'N1' }, SITE);
  });

  it('ends when the server names another site than its parent', async () => {
    const f = frame({ replies: { session: [reply(200, { token: 'VIEW1', expiresIn: 600, origin: 'https://evil.example.net' })] } });
    f.send(launch);
    for (let i = 0; i < 3; i++) await flush();
    expect(f.main.textContent).toBe(view.text.ended);
    expect(f.fetchFn).toHaveBeenCalledTimes(1);
  });
});
