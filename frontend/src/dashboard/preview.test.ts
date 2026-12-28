/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';

const api = vi.hoisted(() => {
  class ApiError extends Error {
    status: number;
    constructor(status: number, message: string) {
      super(message);
      this.status = status;
    }
  }
  return { ApiError, olap: vi.fn(), meta: vi.fn(), send: vi.fn() };
});
vi.mock('@studio/common/lib/api', () => ({
  ApiError: api.ApiError,
  CONTEXT: '/pentaho',
  directQuery: { olap: api.olap, meta: api.meta },
  send: api.send,
  getJson: vi.fn(),
  postJson: vi.fn(),
}));

const { createBatcher } = await import('./batch');
const { previewFields, setPreview, withPreview } = await import('./preview');
const { createUsageRecorder } = await import('./usage');

const ok = (lines: string) => new Response(lines, { status: 200, headers: { 'Content-Type': 'application/x-ndjson' } });

afterEach(() => {
  setPreview(null);
  vi.clearAllMocks();
});

describe('preview as role (CWBA-164)', () => {
  it('adds the role to builder requests only while previewing', () => {
    expect(withPreview({ a: 1 })).toEqual({ a: 1 });
    setPreview({ role: 'Sales EMEA', path: '/public/d.xboard' });
    expect(withPreview({ a: 1 })).toEqual({ a: 1, previewRole: 'Sales EMEA', previewPath: '/public/d.xboard' });
    setPreview({ role: '', path: null });
    expect(previewFields()).toEqual({});
  });

  it('sends even a lone query through the batch endpoint, with the role, and never directly', async () => {
    setPreview({ role: 'Sales EMEA', path: '/public/d.xboard' });
    const post = vi.fn(async () => ok('{"id":"q1","status":200,"result":{"rows":[]}}\n'));
    const b = createBatcher({ post });
    await expect(b.meta!({ domain: 'd' })).resolves.toEqual({ rows: [] });
    expect(api.meta).not.toHaveBeenCalled();
    const body = JSON.parse((post.mock.calls[0] as unknown as [string, { body: string }])[1].body);
    expect(body.previewRole).toBe('Sales EMEA');
    expect(body.previewPath).toBe('/public/d.xboard');
  });

  it('fails a query the batch endpoint can not run instead of running it as the administrator', async () => {
    setPreview({ role: 'Sales EMEA', path: null });
    const post = vi.fn(async () => ok('{"id":"q1","status":501,"error":"no"}\n'));
    const b = createBatcher({ post });
    await expect(b.olap!('C', 'SELECT 1')).rejects.toMatchObject({ status: 501 });
    const old = vi.fn(async () => new Response('', { status: 404 }));
    await expect(createBatcher({ post: old }).olap!('C', 'SELECT 1')).rejects.toMatchObject({ status: 501 });
    expect(api.olap).not.toHaveBeenCalled();
  });

  it('keeps queries from before and during a preview in separate requests', async () => {
    const post = vi.fn(async (_u: string, init: { body: string }) => {
      const ids = (JSON.parse(init.body).queries as { id: string }[]).map((q) => `{"id":"${q.id}","status":200,"result":{"n":1}}`);
      return ok(ids.join('\n') + '\n');
    });
    api.meta.mockResolvedValue({ n: 0 });
    const b = createBatcher({ post, wait: 50 });
    const first = b.meta!({ domain: 'a' });
    setPreview({ role: 'R', path: null });
    const second = b.meta!({ domain: 'b' });
    const third = b.meta!({ domain: 'c' });
    await Promise.all([first, second, third]);
    const bodies = post.mock.calls.map((c) => JSON.parse((c as unknown as [string, { body: string }])[1].body));
    // the lone query from before goes directly, as usual; the preview's two go together with the role
    expect(api.meta).toHaveBeenCalledTimes(1);
    expect(bodies).toHaveLength(1);
    expect(bodies[0].previewRole).toBe('R');
    expect(bodies[0].queries).toHaveLength(2);
  });
});

describe('usage recorder (CWBA-164)', () => {
  it('sends the view with the slowest first widget load, then batches; never while previewing', () => {
    vi.useFakeTimers();
    try {
      const posts: unknown[] = [];
      const r = createUsageRecorder('/public/d.xboard', { post: (b) => posts.push(JSON.parse(b)), every: 1000 });
      r.record({ type: 'load', widget: 'a', ms: 300 });
      r.record({ type: 'load', widget: 'b', ms: 900 });
      r.record({ type: 'load', widget: 'a', ms: 50 });
      r.record({ type: 'filter', parameter: 'Region', count: 2 });
      vi.advanceTimersByTime(1000);
      expect(posts).toEqual([
        {
          path: '/public/d.xboard',
          events: [
            { type: 'view', ms: 900 },
            { type: 'load', widget: 'a', ms: 300 },
            { type: 'load', widget: 'b', ms: 900 },
            { type: 'load', widget: 'a', ms: 50 },
            { type: 'filter', parameter: 'Region', count: 2 },
          ],
        },
      ]);
      setPreview({ role: 'R', path: null });
      r.record({ type: 'action', widget: 'a', action: 'drill' });
      vi.advanceTimersByTime(1000);
      expect(posts).toHaveLength(1);
      setPreview(null);
      r.record({ type: 'action', widget: 'a', action: 'drill' });
      r.stop();
      expect(posts).toHaveLength(2);
      vi.advanceTimersByTime(5000);
      expect(posts).toHaveLength(2);
    } finally {
      vi.useRealTimers();
    }
  });
});
