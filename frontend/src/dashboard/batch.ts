/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { ApiError, CONTEXT, directQuery, send, type QueryTransport } from '@studio/common/lib/api';
import type { CellSetJson, MetaQueryResult } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';
import { previewFields, previewState } from './preview';

/**
 * Batched widget queries (CWBA-140). Queries issued within a few milliseconds of each other (one dashboard refresh,
 * one filter change) go to the server as one request, POST studio-dashboards/api/query. The answer streams back as
 * NDJSON, one line per query as each finishes, and each widget's promise settles from its own line, so widgets still
 * render as their data arrives.
 *
 * Falls back to one request per query for a lone query, for a kind no installed plugin batches (501), and for good
 * when the server has no batch endpoint (an older studio-dashboards). Never in a preview as role (CWBA-164): the
 * direct endpoints would run as the administrator, so a query that can't be batched fails instead.
 */
export const BATCH_URL = `${CONTEXT}/plugin/studio-dashboards/api/query`;
/** How long the batcher waits for more queries before sending. */
export const BATCH_WAIT_MS = 8;

/**
 * Server result cache (CWBA-161). Queries queued within this long of {@link wantFresh} (a widget's manual or timed
 * refresh) are sent with `fresh: true`, so the server runs them instead of answering from its cache.
 */
export const FRESH_WINDOW_MS = 1000;
let freshUntil = 0;

/** The next queries are a refresh: the server must run them, not answer from its result cache. */
export function wantFresh(now = Date.now()) {
  freshUntil = now + FRESH_WINDOW_MS;
}

/** When the server computed a result it answered from its cache (ms), or undefined for a result it just ran. */
export function cachedAtOf(result: unknown): number | undefined {
  const at = result && typeof result === 'object' ? (result as { cachedAt?: unknown }).cachedAt : undefined;
  return typeof at === 'number' && at > 0 ? at : undefined;
}

const previewKey = (p?: { role: string; path?: string }) => (p ? JSON.stringify([p.role, p.path ?? null]) : '');

type Kind = 'olap' | 'meta';
interface Pending {
  kind: Kind;
  request: unknown;
  /** Queued by a refresh: the server must run it (CWBA-161). */
  fresh: boolean;
  signal?: AbortSignal;
  resolve: (v: unknown) => void;
  reject: (e: unknown) => void;
  settled: boolean;
  /** Sent on its own instead (lone query, kind not batched, no batch endpoint). */
  handedOff?: boolean;
  direct: () => Promise<unknown>;
  /** Set while the query is in a sent batch: aborts the request once every query in it is cancelled. */
  onAbort?: () => void;
  /** Removes the abort listener once the query has settled. */
  cleanup?: () => void;
  /** The preview as role it was queued in (CWBA-164). */
  preview?: { role: string; path?: string };
}

export interface BatcherOptions {
  wait?: number;
  /** The POST used for the batch (common's `send`, with CSRF); injectable for tests. */
  post?: (url: string, init: { body: string; headers: Record<string, string>; signal: AbortSignal }) => Promise<Response>;
  /** Called with the number of queries each batch request carried, for tests and diagnostics. */
  onBatch?: (size: number) => void;
}

const abortError = () => new DOMException(t('query.cancelled'), 'AbortError');

export function createBatcher(opts: BatcherOptions = {}): QueryTransport & { flush: () => void } {
  const wait = opts.wait ?? BATCH_WAIT_MS;
  const post = opts.post ?? ((url, init) => send('POST', url, init));
  let queue: Pending[] = [];
  let timer: ReturnType<typeof setTimeout> | null = null;
  let unsupported = false;

  const settle = (p: Pending, ok: boolean, v: unknown) => {
    if (p.settled) return;
    p.settled = true;
    p.cleanup?.();
    (ok ? p.resolve : p.reject)(v);
  };
  const runDirect = (p: Pending) => {
    p.handedOff = true;
    if (p.preview) {
      settle(p, false, new ApiError(501, t('preview.unavailable')));
      return Promise.resolve();
    }
    return p.direct().then((v) => settle(p, true, v), (e) => settle(p, false, e));
  };

  async function send_(batch: Pending[]) {
    const live = batch.filter((p) => !p.settled);
    if (!live.length) return;
    // a preview's queries are always batched: the batch endpoint is the one that runs them as the role
    const preview = live[0].preview;
    const group = previewKey(preview);
    if (live.some((p) => previewKey(p.preview) !== group)) {
      // the preview changed while these were queued: send each group on its own
      void send_(live.filter((p) => previewKey(p.preview) === group));
      void send_(live.filter((p) => previewKey(p.preview) !== group));
      return;
    }
    if (unsupported || (live.length === 1 && !preview)) {
      live.forEach(runDirect);
      return;
    }
    opts.onBatch?.(live.length);
    const ctl = new AbortController();
    const byId = new Map(live.map((p, i) => [`q${i + 1}`, p]));
    // cancel the request only when every query in it has been cancelled
    for (const p of live) {
      p.onAbort = () => {
        if (live.every((x) => x.settled)) ctl.abort();
      };
    }
    let res: Response;
    try {
      res = await post(BATCH_URL, {
        body: JSON.stringify({
          queries: [...byId].map(([id, p]) => ({ id, kind: p.kind, request: p.request, ...(p.fresh ? { fresh: true } : {}) })),
          ...(preview ? { previewRole: preview.role, ...(preview.path ? { previewPath: preview.path } : {}) } : {}),
        }),
        headers: { 'Content-Type': 'application/json', Accept: 'application/x-ndjson' },
        signal: ctl.signal,
      });
    } catch (e) {
      live.forEach((p) => settle(p, false, e));
      return;
    }
    if (res.status === 404 || res.status === 405) {
      unsupported = true; // no batch endpoint on this server
      live.forEach(runDirect);
      return;
    }
    if (!res.ok || !res.body) {
      const text = await res.text().catch(() => '');
      let msg = text;
      try {
        msg = JSON.parse(text).error ?? text;
      } catch {
        /* plain text */
      }
      if (res.status === 401) msg = t('query.expired');
      if (!msg || msg.startsWith('<')) msg = `${res.status} ${res.statusText}`;
      live.forEach((p) => settle(p, false, new ApiError(res.status, msg)));
      return;
    }
    const line = (text: string) => {
      if (!text.trim()) return;
      let a: { id: string; status: number; result?: unknown; error?: string; cachedAt?: number };
      try {
        a = JSON.parse(text);
      } catch {
        return;
      }
      const p = byId.get(a.id);
      if (!p) return;
      if (a.status === 200) {
        // a result from the server's cache says when it was computed, for the freshness badge (CWBA-161)
        if (typeof a.cachedAt === 'number' && a.result && typeof a.result === 'object') {
          (a.result as { cachedAt?: number }).cachedAt = a.cachedAt;
        }
        settle(p, true, a.result);
      }
      else if (a.status === 501) runDirect(p);
      else settle(p, false, new ApiError(a.status, a.error || t('query.failed', { status: String(a.status) })));
    };
    const reader = res.body.getReader();
    const dec = new TextDecoder();
    let buf = '';
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        buf += dec.decode(value, { stream: true });
        let nl: number;
        while ((nl = buf.indexOf('\n')) >= 0) {
          line(buf.slice(0, nl));
          buf = buf.slice(nl + 1);
        }
      }
      line(buf + dec.decode());
    } catch (e) {
      live.forEach((p) => settle(p, false, e));
      return;
    }
    live.filter((p) => !p.handedOff).forEach((p) => settle(p, false, new ApiError(500, t('query.noAnswer'))));
  }

  function flush() {
    if (timer) clearTimeout(timer);
    timer = null;
    const batch = queue;
    queue = [];
    void send_(batch);
  }

  function enqueue<T>(kind: Kind, request: unknown, direct: () => Promise<T>, signal?: AbortSignal): Promise<T> {
    if (signal?.aborted) return Promise.reject(abortError());
    return new Promise<T>((resolve, reject) => {
      const pv = previewFields();
      const p: Pending = { kind, request, fresh: Date.now() < freshUntil, signal, resolve: resolve as (v: unknown) => void, reject, settled: false, direct };
      if (previewState() && pv.previewRole) p.preview = { role: pv.previewRole, ...(pv.previewPath ? { path: pv.previewPath } : {}) };
      if (signal) {
        // listen from the moment it is queued: a query cancelled while waiting for the batch is never sent
        const onAbort = () => {
          settle(p, false, abortError());
          p.onAbort?.();
        };
        signal.addEventListener('abort', onAbort, { once: true });
        p.cleanup = () => signal.removeEventListener('abort', onAbort);
      }
      queue.push(p);
      if (!timer) timer = setTimeout(flush, wait);
    });
  }

  return {
    olap: (catalog: string, mdx: string, signal?: AbortSignal) =>
      enqueue<CellSetJson>('olap', { catalog, mdx }, () => directQuery.olap(catalog, mdx, signal), signal),
    meta: (body: unknown, signal?: AbortSignal) => enqueue<MetaQueryResult>('meta', body, () => directQuery.meta(body, signal), signal),
    flush,
  };
}
