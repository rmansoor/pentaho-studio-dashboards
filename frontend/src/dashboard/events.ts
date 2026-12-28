/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useRef, useState } from 'react';
import { CONTEXT } from '@studio/common/lib/api';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';

/**
 * Event-driven refresh and live tiles (CWBA-159). The server streams dashboard events over server-sent events
 * (GET studio-dashboards/api/events?topic=...). Topics:
 *   etl:<name>        a named event, such as the nightly load finishing (a PDI job posts it): `refresh.onEvent`
 *   olap:flush        Mondrian's cache was flushed: cube widgets run again
 *   meta:<domain>     a metadata model changed: widgets on it run again
 *   file:<path>       a widget's saved analysis or report changed: that widget runs again
 *   live:<channel>    one point for a live tile: {value, at}
 * One stream carries every topic the page listens to; it reconnects by itself (with Last-Event-ID, so nothing is
 * missed). When the server refuses it (too many streams, nothing allowed), the dashboard keeps its timers.
 */
export const EVENTS_URL = `${CONTEXT}/plugin/studio-dashboards/api/events`;
/** Events arriving this close together refresh once. */
export const EVENT_SETTLE_MS = 300;

export interface EventSourceLike {
  addEventListener(type: string, fn: (e: MessageEvent) => void): void;
  close(): void;
}

type Handler = (data: unknown, topic: string) => void;

export interface EventBus {
  subscribe(topic: string, fn: Handler): () => void;
  /** The topics the stream currently carries (tests, diagnostics). */
  topics(): string[];
}

/** One stream over the union of subscribed topics, reopened (after `delay` ms) when that set changes. */
export function createEventBus(opts: { url?: string; open?: (url: string) => EventSourceLike; delay?: number } = {}): EventBus {
  const url = opts.url ?? EVENTS_URL;
  const open = opts.open ?? ((u: string) => new EventSource(u, { withCredentials: true }));
  const delay = opts.delay ?? 50;
  const subs = new Map<string, Set<Handler>>();
  let es: EventSourceLike | null = null;
  let current: string[] = [];
  let lastId = '';
  let timer: ReturnType<typeof setTimeout> | null = null;

  const reopen = () => {
    timer = null;
    const topics = [...subs.keys()].sort();
    if (topics.join('\n') === current.join('\n')) return;
    es?.close();
    es = null;
    current = topics;
    if (!topics.length) return;
    const q = topics.map((t) => `topic=${encodeURIComponent(t)}`).join('&') + (lastId ? `&lastEventId=${encodeURIComponent(lastId)}` : '');
    const s = open(`${url}?${q}`);
    for (const t of topics) {
      s.addEventListener(t, (e: MessageEvent) => {
        if (e.lastEventId) lastId = e.lastEventId;
        let data: unknown = null;
        try {
          data = JSON.parse(e.data);
        } catch {
          /* not JSON */
        }
        subs.get(t)?.forEach((fn) => fn(data, t));
      });
    }
    es = s;
  };
  const schedule = () => {
    if (!timer) timer = setTimeout(reopen, delay);
  };
  return {
    subscribe(topic, fn) {
      const set = subs.get(topic) ?? new Set<Handler>();
      set.add(fn);
      subs.set(topic, set);
      schedule();
      return () => {
        set.delete(fn);
        if (!set.size) subs.delete(topic);
        schedule();
      };
    },
    topics: () => current,
  };
}

let shared: EventBus | null = null;
/** The page's bus (one stream per page). */
export function eventBus(): EventBus {
  if (!shared) shared = createEventBus();
  return shared;
}

const NAME = /^[A-Za-z0-9._-]{1,64}$/;

/** The named events in `refresh.onEvent`: comma-separated, e.g. "nightly-load, hourly-load". */
export function onEventNames(onEvent: string | undefined): string[] {
  return [...new Set((onEvent ?? '').split(',').map((s) => s.trim()).filter((s) => NAME.test(s)))];
}

const CUBE_TYPES = new Set<DashboardWidget['type']>(['analysis', 'kpi']);
const isCube = (w: DashboardWidget) => CUBE_TYPES.has(w.type) && (w.path?.endsWith('.xview') || w.query?.kind === 'analysis');
const domainOf = (w: DashboardWidget): string | undefined =>
  w.query?.kind === 'report' ? (w.query.spec as { domain?: string }).domain : w.query?.kind === 'chart' ? w.query.spec.source?.domain : undefined;

/**
 * What a dashboard listens for, and which widgets each topic refreshes ('all' for named events). Nothing unless the
 * dashboard's `refresh.onEvent` names at least one event: listening holds a stream on the server.
 */
export function eventPlan(spec: Pick<DashboardSpec, 'widgets' | 'refresh'>): Map<string, string[] | 'all'> {
  const plan = new Map<string, string[] | 'all'>();
  const names = onEventNames(spec.refresh?.onEvent);
  if (!names.length) return plan;
  for (const n of names) plan.set(`etl:${n}`, 'all');
  const add = (topic: string, id: string) => {
    const ids = plan.get(topic);
    if (ids === 'all') return;
    plan.set(topic, [...(ids ?? []), id]);
  };
  for (const w of spec.widgets) {
    if (isCube(w)) add('olap:flush', w.id);
    const d = domainOf(w);
    if (d && NAME.test(d)) add(`meta:${d}`, w.id);
    if (w.path?.startsWith('/') && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report')) add(`file:${w.path}`, w.id);
  }
  return plan;
}

/**
 * Listens for the dashboard's events while `active`, refreshing what each one concerns; events arriving together
 * refresh once.
 */
export function useDashboardEvents(
  spec: Pick<DashboardSpec, 'widgets' | 'refresh'>,
  refreshAll: () => void,
  refreshWidgets: (ids: string[]) => void,
  active = true,
  bus: () => EventBus = eventBus,
) {
  const plan = eventPlan(spec);
  const key = JSON.stringify([...plan]);
  const fire = useRef({ refreshAll, refreshWidgets, bus });
  fire.current = { refreshAll, refreshWidgets, bus };
  useEffect(() => {
    if (!active) return;
    const p = new Map<string, string[] | 'all'>(JSON.parse(key) as [string, string[] | 'all'][]);
    if (!p.size) return;
    let all = false;
    const ids = new Set<string>();
    let timer: ReturnType<typeof setTimeout> | null = null;
    const flush = () => {
      timer = null;
      if (all) fire.current.refreshAll();
      else if (ids.size) fire.current.refreshWidgets([...ids]);
      all = false;
      ids.clear();
    };
    const offs = [...p].map(([topic, target]) =>
      fire.current.bus().subscribe(topic, () => {
        if (target === 'all') all = true;
        else target.forEach((id) => ids.add(id));
        if (!timer) timer = setTimeout(flush, EVENT_SETTLE_MS);
      }),
    );
    return () => {
      offs.forEach((off) => off());
      if (timer) clearTimeout(timer);
    };
  }, [key, active]);
}

export interface LivePoint {
  value: number;
  at: number;
}

/** The latest points of a live channel, at most `max` (older ones are dropped, so an open tile never grows). */
export function useLiveSeries(channel: string | undefined, max = 120, bus: () => EventBus = eventBus): LivePoint[] {
  const [points, setPoints] = useState<LivePoint[]>([]);
  const busRef = useRef(bus);
  busRef.current = bus;
  useEffect(() => {
    setPoints((old) => (old.length ? [] : old));
    if (!channel || !NAME.test(channel)) return;
    return busRef.current().subscribe(`live:${channel}`, (d) => {
      const p = d as { value?: unknown; at?: unknown } | null;
      if (typeof p?.value !== 'number' || !Number.isFinite(p.value)) return;
      const point = { value: p.value, at: typeof p.at === 'number' ? p.at : Date.now() };
      setPoints((old) => (old.length >= max ? [...old.slice(old.length - max + 1), point] : [...old, point]));
    });
  }, [channel, max]);
  return points;
}
