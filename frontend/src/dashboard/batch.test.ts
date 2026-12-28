/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { beforeEach, describe, expect, it, vi } from 'vitest';

const api = vi.hoisted(() => {
  class ApiError extends Error {
    status: number;
    constructor(status: number, message: string) {
      super(message);
      this.status = status;
    }
  }
  return { ApiError, olap: vi.fn(), meta: vi.fn() };
});
vi.mock('@studio/common/lib/api', () => ({
  ApiError: api.ApiError,
  CONTEXT: '/pentaho',
  directQuery: { olap: api.olap, meta: api.meta },
  send: vi.fn(),
}));

const { createBatcher, BATCH_URL, cachedAtOf, wantFresh, FRESH_WINDOW_MS } = await import('./batch');

/** A streamed NDJSON response, delivered in the given chunks (which may split lines). */
function ndjson(chunks: string[], status = 200) {
  const enc = new TextEncoder();
  const body = new ReadableStream<Uint8Array>({
    start(c) {
      chunks.forEach((x) => c.enqueue(enc.encode(x)));
      c.close();
    },
  });
  return new Response(body, { status, headers: { 'Content-Type': 'application/x-ndjson' } });
}

beforeEach(() => vi.clearAllMocks());

describe('createBatcher', () => {
  it('sends queries issued together as one request and settles each from its own streamed line', async () => {
    const post = vi.fn(async () =>
      ndjson(['{"id":"q2","status":200,"result":{"rows":[["Lyon"]]}}\n{"id":"q1","sta', 'tus":200,"result":{"rows":[],"cells":[[[1,"1"]]]}}\n']),
    );
    const sizes: number[] = [];
    const b = createBatcher({ post, onBatch: (n) => sizes.push(n) });
    const [a, m] = await Promise.all([b.olap!('SteelWheels', 'SELECT 1'), b.meta!({ domain: 'd' })]);
    expect(post).toHaveBeenCalledTimes(1);
    expect(sizes).toEqual([2]);
    const [url, init] = post.mock.calls[0] as unknown as [string, { body: string }];
    expect(url).toBe(BATCH_URL);
    expect(JSON.parse(init.body)).toEqual({
      queries: [
        { id: 'q1', kind: 'olap', request: { catalog: 'SteelWheels', mdx: 'SELECT 1' } },
        { id: 'q2', kind: 'meta', request: { domain: 'd' } },
      ],
    });
    expect(a).toEqual({ rows: [], cells: [[[1, '1']]] });
    expect(m).toEqual({ rows: [['Lyon']] });
    expect(api.olap).not.toHaveBeenCalled();
  });

  it('fails only the query whose line is an error, with its status and message', async () => {
    const post = vi.fn(async () => ndjson(['{"id":"q1","status":500,"error":"Mondrian said no"}\n{"id":"q2","status":200,"result":{"ok":1}}\n']));
    const b = createBatcher({ post });
    const [bad, good] = await Promise.allSettled([b.olap!('c', 'SELECT bad'), b.olap!('c', 'SELECT good')]);
    expect(bad).toMatchObject({ status: 'rejected', reason: { status: 500, message: 'Mondrian said no' } });
    expect(good).toEqual({ status: 'fulfilled', value: { ok: 1 } });
  });

  it('sends a query on its own when no plugin batches its kind (501), and keeps the others batched', async () => {
    api.meta.mockResolvedValue({ rows: [['direct']] });
    const post = vi.fn(async () => ndjson(['{"id":"q2","status":501,"error":"No installed plugin answers xtable.query"}\n{"id":"q1","status":200,"result":{"b":1}}\n']));
    const b = createBatcher({ post });
    const [o, m] = await Promise.all([b.olap!('c', 'SELECT'), b.meta!({ domain: 'd' })]);
    expect(o).toEqual({ b: 1 });
    expect(m).toEqual({ rows: [['direct']] });
    expect(api.meta).toHaveBeenCalledWith({ domain: 'd' }, undefined);
  });

  it('goes back to one request per query, for good, when the server has no batch endpoint', async () => {
    api.olap.mockImplementation(async (_c: string, mdx: string) => ({ mdx }));
    const post = vi.fn(async () => new Response('Not found', { status: 404 }));
    const b = createBatcher({ post });
    expect(await Promise.all([b.olap!('c', 'A'), b.olap!('c', 'B')])).toEqual([{ mdx: 'A' }, { mdx: 'B' }]);
    expect(await Promise.all([b.olap!('c', 'C'), b.olap!('c', 'D')])).toEqual([{ mdx: 'C' }, { mdx: 'D' }]);
    expect(post).toHaveBeenCalledTimes(1);
    expect(api.olap).toHaveBeenCalledTimes(4);
  });

  it('sends a lone query directly, as before', async () => {
    api.olap.mockResolvedValue({ one: 1 });
    const post = vi.fn();
    expect(await createBatcher({ post }).olap!('c', 'SELECT')).toEqual({ one: 1 });
    expect(post).not.toHaveBeenCalled();
  });

  it('fails every query of a batch the server refused, and rejects one that never got a line', async () => {
    const refused = createBatcher({ post: async () => new Response('{"error":"Send at least one query"}', { status: 400 }) });
    const r = await Promise.allSettled([refused.olap!('c', 'A'), refused.olap!('c', 'B')]);
    expect(r.map((x) => x.status === 'rejected' && (x.reason as Error).message)).toEqual(['Send at least one query', 'Send at least one query']);
    const short = createBatcher({ post: async () => ndjson(['{"id":"q1","status":200,"result":1}\n']) });
    const s = await Promise.allSettled([short.olap!('c', 'A'), short.olap!('c', 'B')]);
    expect(s[0]).toEqual({ status: 'fulfilled', value: 1 });
    expect(s[1]).toMatchObject({ status: 'rejected', reason: { status: 500 } });
  });

  it('cancels one query without touching the rest, and aborts the request only when all are cancelled', async () => {
    let seen: AbortSignal | undefined;
    let release: () => void = () => {};
    const post = vi.fn(async (_u: string, init: { signal: AbortSignal }) => {
      seen = init.signal;
      await new Promise<void>((r) => (release = r));
      return ndjson(['{"id":"q1","status":200,"result":"a"}\n{"id":"q2","status":200,"result":"b"}\n']);
    });
    const b = createBatcher({ post });
    const c1 = new AbortController();
    const c2 = new AbortController();
    const p1 = b.olap!('c', 'A', c1.signal);
    const p2 = b.olap!('c', 'B', c2.signal);
    b.flush();
    await vi.waitFor(() => expect(post).toHaveBeenCalled());
    c1.abort();
    await expect(p1).rejects.toMatchObject({ name: 'AbortError' });
    expect(seen!.aborted).toBe(false);
    release();
    await expect(p2).resolves.toBe('b');

    const b2 = createBatcher({ post });
    const d1 = new AbortController();
    const d2 = new AbortController();
    const q = [b2.olap!('c', 'A', d1.signal), b2.olap!('c', 'B', d2.signal)];
    b2.flush();
    await vi.waitFor(() => expect(post).toHaveBeenCalledTimes(2));
    d1.abort();
    d2.abort();
    expect(seen!.aborted).toBe(true);
    await Promise.allSettled(q);
    release();
  });

  it('never sends a query cancelled while waiting for the batch, and stops listening once a query settles', async () => {
    const post = vi.fn(async () => ndjson(['{"id":"q1","status":200,"result":"b"}\n{"id":"q2","status":200,"result":"c"}\n']));
    const b = createBatcher({ post });
    const gone = new AbortController();
    const kept = new AbortController();
    const off = vi.spyOn(kept.signal, 'removeEventListener');
    const p0 = b.olap!('c', 'A', gone.signal);
    const p1 = b.olap!('c', 'B', kept.signal);
    const p2 = b.olap!('c', 'C');
    gone.abort(); // within the wait, before the batch goes out
    await expect(p0).rejects.toMatchObject({ name: 'AbortError' });
    b.flush();
    await expect(p1).resolves.toBe('b');
    await expect(p2).resolves.toBe('c');
    const sent = JSON.parse((post.mock.calls[0] as unknown as [string, { body: string }])[1].body);
    expect(sent.queries.map((q: { request: { mdx: string } }) => q.request.mdx)).toEqual(['B', 'C']);
    expect(off).toHaveBeenCalledWith('abort', expect.any(Function));
  });

  it('marks queries queued by a refresh as fresh, and only those (CWBA-161)', async () => {
    const post = vi.fn(async (_u: string, init: { body: string }) =>
      ndjson(JSON.parse(init.body).queries.map((q: { id: string }) => `{"id":"${q.id}","status":200,"result":{}}\n`)),
    );
    const b = createBatcher({ post });
    wantFresh();
    await Promise.all([b.olap!('C', 'A'), b.olap!('C', 'B')]);
    wantFresh(Date.now() - FRESH_WINDOW_MS - 1);
    await Promise.all([b.olap!('C', 'A'), b.olap!('C', 'B')]);
    const bodies = post.mock.calls.map((c) => JSON.parse((c as unknown as [string, { body: string }])[1].body));
    expect(bodies[0].queries.map((q: { fresh?: boolean }) => q.fresh)).toEqual([true, true]);
    expect(bodies[1].queries.map((q: { fresh?: boolean }) => q.fresh)).toEqual([undefined, undefined]);
  });

  it("keeps the time a cached result was computed on the result, for the freshness badge (CWBA-161)", async () => {
    const post = vi.fn(async () => ndjson(['{"id":"q1","status":200,"cachedAt":1700000000000,"result":{"rows":[]}}\n{"id":"q2","status":200,"result":{"rows":[]}}\n']));
    const b = createBatcher({ post });
    const [cached, ran] = await Promise.all([b.meta!({ domain: 'd' }), b.meta!({ domain: 'e' })]);
    expect(cachedAtOf(cached)).toBe(1700000000000);
    expect(cachedAtOf(ran)).toBeUndefined();
    expect(cachedAtOf(null)).toBeUndefined();
  });
});
