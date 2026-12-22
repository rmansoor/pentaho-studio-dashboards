import { ApiError, CONTEXT, directQuery, send, type QueryTransport } from '@studio/common/lib/api';
import type { CellSetJson, MetaQueryResult } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Batched widget queries (CWBA-140). Queries issued within a few milliseconds of each other (one dashboard refresh,
 * one filter change) go to the server as one request, POST studio-dashboards/api/query. The answer streams back as
 * NDJSON, one line per query as each finishes, and each widget's promise settles from its own line, so widgets still
 * render as their data arrives.
 *
 * Falls back to one request per query for a lone query, for a kind no installed plugin batches (501), and for good
 * when the server has no batch endpoint (an older studio-dashboards).
 */
export const BATCH_URL = `${CONTEXT}/plugin/studio-dashboards/api/query`;
/** How long the batcher waits for more queries before sending. */
export const BATCH_WAIT_MS = 8;

type Kind = 'olap' | 'meta';
interface Pending {
  kind: Kind;
  request: unknown;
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
    return p.direct().then((v) => settle(p, true, v), (e) => settle(p, false, e));
  };

  async function send_(batch: Pending[]) {
    const live = batch.filter((p) => !p.settled);
    if (!live.length) return;
    if (unsupported || live.length === 1) {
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
        body: JSON.stringify({ queries: [...byId].map(([id, p]) => ({ id, kind: p.kind, request: p.request })) }),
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
      let a: { id: string; status: number; result?: unknown; error?: string };
      try {
        a = JSON.parse(text);
      } catch {
        return;
      }
      const p = byId.get(a.id);
      if (!p) return;
      if (a.status === 200) settle(p, true, a.result);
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
      const p: Pending = { kind, request, signal, resolve: resolve as (v: unknown) => void, reject, settled: false, direct };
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
