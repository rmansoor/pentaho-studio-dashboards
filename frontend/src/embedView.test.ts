/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import APP_JS from '../../backend/src/main/resources/com/crosswalkdata/studio/dashboards/embed/app.js?raw';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';

/** CWBA-715: the page the server frames in another site (backend/.../embed/app.js, a plain script). */
const SITE = 'https://portal.example.com';

interface View {
  start(win: unknown, doc: Document, fetchFn: unknown): void;
  text: Record<string, string>;
}
let view: View;

beforeAll(() => {
  (window as unknown as Record<string, unknown>).__HELIX_EMBED_NO_AUTOSTART__ = true;
  new Function(APP_JS).call(window);
  view = (window as unknown as { HelixEmbedView: View }).HelixEmbedView;
});

afterEach(() => {
  document.body.innerHTML = '';
});

const reply = (status: number, body?: unknown) => ({
  ok: status >= 200 && status < 300,
  status,
  headers: { get: (name: string) => (status === 429 && name === 'Retry-After' ? '60' : null) },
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
  const queue: Record<string, ReturnType<typeof reply>[]> = {
    session: [reply(200, { token: 'VIEW1', expiresIn: 600, title: 'Sales', origin: SITE })],
    layout: [reply(404)], // a server without the interactive view (CWBA-820)
    dashboard: [reply(200)],
    refresh: [reply(200, { token: 'VIEW2', expiresIn: 600, origin: SITE })],
    ...opts.replies,
  };
  const fetchFn = vi.fn(async (path: string) => (queue[path].length > 1 ? queue[path].shift()! : queue[path][0]));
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
    expect(f.fetchFn.mock.calls[1][0]).toBe('layout');
    const [p2, i2] = f.fetchFn.mock.calls[2] as unknown as [string, { headers: Record<string, string> }];
    expect(p2).toBe('dashboard'); // no interactive view on this server: the PDF
    expect(i2.headers['X-Helix-Embed']).toBe('VIEW1');
    expect((f.main.querySelector('object') as HTMLObjectElement).data).toContain('blob:pdf');
    expect(document.title).toBe('Sales');
    // a second token is not taken
    f.send({ ...launch, token: 'OTHER' });
    await flush();
    expect(f.fetchFn).toHaveBeenCalledTimes(3);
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

/**
 * CWBA-820: the interactive view in another site's frame, against a mock server. The page only ever sends widget
 * ids, parameter values and drill captions, with the token in a header and no cookies.
 */
describe('the interactive embedded view (CWBA-820)', () => {
  const LAYOUT = {
    title: 'Sales',
    version: 'v1',
    parameters: [
      { name: 'territory', label: 'Territory', type: 'members', defaults: [], fixed: false },
      { name: 'note', label: 'Note', type: 'text', defaults: [{ u: 'saved', c: 'saved' }], fixed: true },
    ],
    pages: [{ title: 'P', widgets: [{ id: 'w1', type: 'analysis', title: 'By territory', drill: true }, { id: 't1', type: 'text', title: 'About', text: 'Figures in USD' }] }],
  };
  const table = (label: string, level: string) => ({
    table: { headers: ['Territory', 'Sales'], labelColumns: 1, rows: [{ kind: 'DATA', cells: [label, '10'] }] },
    levels: [{ level, caption: 'x', drill: true }],
  });

  function interactive(widget: ReturnType<typeof reply>[]) {
    const f = frame({
      replies: {
        layout: [reply(200, LAYOUT)],
        values: [reply(200, { values: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[NA]', c: 'NA' }], more: false })],
        widget,
      },
    });
    const calls = (path: string) =>
      f.fetchFn.mock.calls
        .filter((c) => c[0] === path)
        .map((c) => {
          const init = (c as unknown as [string, RequestInit & { headers: Record<string, string> }])[1];
          return { init, body: init.body ? JSON.parse(String(init.body)) : undefined };
        });
    return { ...f, calls };
  }

  const settle = async () => {
    for (let i = 0; i < 8; i++) await flush();
  };

  it('draws the layout, changes a filter, drills down, and keeps its rows on a 429', async () => {
    const f = interactive([
      reply(200, table('EMEA', '[Markets].[Territory]')),
      reply(200, table('EMEA', '[Markets].[Territory]')),
      reply(200, table('France', '[Markets].[Country]')),
      reply(429, { error: 'Too many requests. Try again shortly.', id: 'abc123abc123' }),
    ]);
    f.send(launch);
    await settle();

    // the layout: the widget's title and rows, the text, and only the filters a reader may change
    expect(f.main.querySelector('h2')!.textContent).toBe('By territory');
    expect(f.main.textContent).toContain('Figures in USD');
    expect(f.main.querySelectorAll('.filter')).toHaveLength(1);
    expect(f.calls('widget')[0].body).toEqual({ widget: 'w1', params: {} });

    // every call: no cookies, the view token in a header, the parent named, nothing else
    for (const c of [...f.calls('layout'), ...f.calls('values'), ...f.calls('widget')]) {
      expect(c.init.credentials).toBe('omit');
      expect(c.init.headers['X-Helix-Embed']).toBe('VIEW1');
      expect(c.init.headers['X-Helix-Embed-Parent']).toBe(SITE);
    }
    expect(f.calls('values')[0].body).toEqual({ param: 'territory', search: '' });

    // a filter: the values the server offered; applied, every widget asks again with them
    const select = f.main.querySelector('select') as HTMLSelectElement;
    expect(Array.from(select.options).map((o) => o.textContent)).toEqual(['EMEA', 'NA']);
    select.options[0].selected = true;
    select.dispatchEvent(new Event('change'));
    (f.main.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit', { cancelable: true }));
    await settle();
    expect(f.calls('widget')[1].body).toEqual({ widget: 'w1', params: { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] } });

    // drill: a click on a row label sends the level and the caption; the server finds the member
    const drill = f.main.querySelector('button.drill') as HTMLButtonElement;
    expect(drill.getAttribute('aria-label')).toContain('EMEA');
    drill.click();
    await settle();
    expect(f.calls('widget')[2].body).toEqual({
      widget: 'w1',
      params: { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] },
      drill: [{ from: { level: '[Markets].[Territory]' }, member: { c: 'EMEA' } }],
    });
    expect(f.main.querySelector('td')!.textContent).toBe('France');
    expect(f.main.querySelector('.crumbs')!.textContent).toContain('EMEA');

    // too many requests: the rows stay, with a note
    (Array.from(f.main.querySelectorAll('.bar button')).find((b) => b.textContent === view.text.refresh) as HTMLButtonElement).click();
    await settle();
    expect(f.main.querySelector('.note')!.textContent).toBe(view.text.tooMany);
    expect(f.main.querySelector('td')!.textContent).toBe('France');
    expect(f.parent.postMessage).not.toHaveBeenCalledWith(expect.objectContaining({ type: 'helix-embed-ended' }), SITE);

    // nothing the page sent named a query, a path or a model
    const sent = JSON.stringify(f.fetchFn.mock.calls.map((c) => (c as unknown as [string, RequestInit])[1].body ?? ''));
    expect(sent).not.toMatch(/mdx|query|path|SteelWheels|\/home\//i);
  });

  it('goes back up a drill', async () => {
    const f = interactive([
      reply(200, table('EMEA', '[Markets].[Territory]')),
      reply(200, table('France', '[Markets].[Country]')),
      reply(200, table('EMEA', '[Markets].[Territory]')),
    ]);
    f.send(launch);
    await settle();
    (f.main.querySelector('button.drill') as HTMLButtonElement).click();
    await settle();
    (f.main.querySelector('.crumbs button') as HTMLButtonElement).click();
    await settle();
    expect(f.calls('widget')[2].body).toEqual({ widget: 'w1', params: {} });
    expect(f.main.querySelector('.crumbs')).toBeNull();
  });

  it('ends when the server refuses the token on a widget', async () => {
    const f = interactive([reply(401, { error: view.text.ended, id: 'abc123abc123' })]);
    f.send(launch);
    await settle();
    expect(f.main.textContent).toBe(view.text.ended);
    expect(f.parent.postMessage).toHaveBeenCalledWith({ type: 'helix-embed-ended', nonce: 'N1' }, SITE);
  });
});

/** CWBA-837: charts drawn on the server, shown as images; filters that depend on others narrowed on the server. */
describe('charts and cascading filters in the embedded view (CWBA-837)', () => {
  const SVG = '<svg xmlns="http://www.w3.org/2000/svg"><rect width="1" height="1"/></svg>';
  const LAYOUT = {
    title: 'Sales',
    version: 'v1',
    parameters: [
      { name: 'territory', label: 'Territory', type: 'members', defaults: [], fixed: false, dependsOn: [] },
      { name: 'country', label: 'Country', type: 'members', defaults: [], fixed: false, dependsOn: ['territory'] },
    ],
    pages: [{ title: 'P', widgets: [{ id: 'w1', type: 'analysis', title: 'By territory', drill: true }] }],
  };
  const answer = {
    table: { headers: ['Territory', 'Sales'], labelColumns: 1, view: 'column', rows: [{ kind: 'DATA', cells: ['EMEA', '10'] }] },
    levels: [{ level: '[Markets].[Territory]', caption: 'Territory', drill: true }],
    chart: SVG,
  };

  function page() {
    const f = frame({
      replies: {
        layout: [reply(200, LAYOUT)],
        values: [reply(200, { values: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[NA]', c: 'NA' }] })],
        widget: [reply(200, answer)],
      },
    });
    const bodies = (path: string) =>
      f.fetchFn.mock.calls.filter((c) => c[0] === path).map((c) => JSON.parse(String((c as unknown as [string, RequestInit])[1].body)));
    return { ...f, bodies };
  }
  const settle = async () => {
    for (let i = 0; i < 8; i++) await flush();
  };

  it('shows a chart as an image drawn on the server, with its rows a click away', async () => {
    const f = page();
    f.send(launch);
    await settle();
    const img = f.main.querySelector('img.chart') as HTMLImageElement;
    expect(img).not.toBeNull();
    expect(img.alt).toBe(view.text.chart + 'By territory');
    const createObjectURL = (f.win.URL as { createObjectURL: ReturnType<typeof vi.fn> }).createObjectURL;
    const blob = createObjectURL.mock.calls.at(-1)![0] as Blob;
    expect(blob.type).toBe('image/svg+xml');
    expect(await blob.text()).toBe(SVG);
    // the rows are in a closed details element, and a row label still drills
    const details = f.main.querySelector('details.data') as HTMLDetailsElement;
    expect(details.open).toBe(false);
    expect(details.querySelector('button.drill')!.textContent).toBe('EMEA');
    expect(f.main.querySelector('svg')).toBeNull(); // never put into the page itself
  });

  it('asks for a dependent filter’s values with its parent’s, and drops choices no longer offered', async () => {
    const f = page();
    f.send(launch);
    await settle();
    expect(f.bodies('values')).toEqual([
      { param: 'territory', search: '' },
      { param: 'country', search: '', parents: { territory: [] } },
    ]);
    const [territory, country] = Array.from(f.main.querySelectorAll('select')) as HTMLSelectElement[];
    country.options[1].selected = true;
    country.dispatchEvent(new Event('change'));
    territory.options[0].selected = true;
    territory.dispatchEvent(new Event('change'));
    await settle();
    expect(f.bodies('values').at(-1)).toEqual({ param: 'country', search: '', parents: { territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] } });
  });

  it('drops a dependent choice the narrowed list no longer offers', async () => {
    const f = frame({
      replies: {
        layout: [reply(200, LAYOUT)],
        values: [
          reply(200, { values: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[NA]', c: 'NA' }] }),
          reply(200, { values: [{ u: '[Markets].[EMEA].[France]', c: 'France' }, { u: '[Markets].[NA].[USA]', c: 'USA' }] }),
          reply(200, { values: [{ u: '[Markets].[EMEA].[France]', c: 'France' }] }),
        ],
        widget: [reply(200, answer)],
      },
    });
    f.send(launch);
    await settle();
    const [territory, country] = Array.from(f.main.querySelectorAll('select')) as HTMLSelectElement[];
    country.options[1].selected = true; // USA
    country.dispatchEvent(new Event('change'));
    territory.options[0].selected = true; // EMEA
    territory.dispatchEvent(new Event('change'));
    await settle();
    expect(Array.from(country.options).map((o) => o.textContent)).toEqual(['France']);
    (f.main.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit', { cancelable: true }));
    await settle();
    const last = f.fetchFn.mock.calls.filter((c) => c[0] === 'widget').at(-1) as unknown as [string, RequestInit];
    expect(JSON.parse(String(last[1].body)).params).toEqual({ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] });
  });
});
