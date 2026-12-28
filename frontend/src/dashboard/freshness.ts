/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { metaApi } from '@studio/common/lib/api';
import type { DashboardSpec, ModelLoadRef, SourceLoadRef } from '@studio/common/lib/types';
import { loadQueriesApi } from './loadQueries';
import { widgetLoaded } from './usage';
import { currentLocale } from '@studio/common/lib/i18n';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Data freshness (CWBA-143). Each data widget reports when its data was fetched; its card shows "as of <time>" and,
 * when the dashboard sets a staleness threshold, a warning once the data is older than that.
 */

/** Thresholds offered in the dashboard menu, in minutes (0 = off). */
export const STALE_CHOICES = [0, 5, 15, 60, 240, 1440];

export function staleLabel(minutes: number): string {
  if (!(minutes > 0)) return t('freshness.off');
  if (minutes < 60) return t('freshness.min', { n: minutes });
  if (minutes < 1440) return t('freshness.h', { n: minutes / 60 });
  return t('freshness.days', { count: minutes / 1440 });
}

export interface Freshness {
  /** "as of 14:03", or "as of Dec 1, 14:03" for data from another day; "· loaded 06:00" with a source load time. */
  label: string;
  /** The full time, for the tooltip. */
  title: string;
  stale: boolean;
  /** How old the data is, e.g. "3 h". */
  age: string;
}

const age = (ms: number) => {
  const m = Math.floor(ms / 60_000);
  if (m < 1) return t('freshness.underMinute');
  if (m < 60) return t('freshness.min', { n: m });
  const h = Math.floor(m / 60);
  if (h < 48) return t('freshness.h', { n: h });
  const days = Math.floor(h / 24);
  return days < 730 ? t('freshness.days', { count: days }) : t('freshness.years', { count: Math.floor(days / 365) });
};

/** "14:03" today, "Dec 1, 14:03" on another day this year, "May 31, 2005, 00:00" in another year. */
const when = (ms: number, now: number) => {
  const d = new Date(ms);
  const n = new Date(now);
  const time = d.toLocaleTimeString(currentLocale(), { hour: '2-digit', minute: '2-digit' });
  if (n.toDateString() === d.toDateString()) return time;
  const year = n.getFullYear() === d.getFullYear() ? {} : { year: 'numeric' as const };
  return `${d.toLocaleDateString(currentLocale(), { month: 'short', day: 'numeric', ...year })}, ${time}`;
};

/** The source's last load (CWBA-189), when the dashboard names one. */
export interface SourceLoad {
  /** The load time (ms), or undefined when the query found none or failed. */
  at?: number;
  /** Whether the stale warning measures the load instead of the fetch. */
  staleFromLoad?: boolean;
}

/**
 * The badge for data fetched at `updatedAt` (ms), seen at `now`; null before the first result. With `load`, the label
 * adds the source's load time, and the stale warning can follow it (falling back to the fetch time while it's unknown).
 */
export function freshness(updatedAt: number | undefined, now: number, staleAfterMinutes?: number, load?: SourceLoad): Freshness | null {
  if (!updatedAt) return null;
  const loadedAt = load?.at;
  const label = loadedAt ? t('freshness.asOfLoaded', { time: when(updatedAt, now), loaded: when(loadedAt, now) }) : t('freshness.asOf', { time: when(updatedAt, now) });
  const at = (ms: number) => new Date(ms).toLocaleString(currentLocale());
  const title = loadedAt ? t('freshness.titleLoaded', { time: at(updatedAt), loaded: at(loadedAt) }) : t('freshness.title', { time: at(updatedAt) });
  const from = load?.staleFromLoad && loadedAt ? loadedAt : updatedAt;
  // a missing, zero or negative threshold (a hand-edited spec) means no stale warning
  const stale = staleAfterMinutes !== undefined && staleAfterMinutes > 0 && now - from > staleAfterMinutes * 60_000;
  return { label, title, stale, age: age(Math.max(0, now - from)) };
}

/** The query for a model source's load time: the latest value of its date column. */
export function sourceLoadQuery(src: ModelLoadRef) {
  return { domain: src.domain, model: src.model, columns: [{ column: src.column, aggregation: 'MAXIMUM' }], limit: 1 };
}

/**
 * A load time from a query result cell: ms since 1970, or the reporting plugin's "yyyy-MM-ddTHH:mm:ss" (server local
 * time, read as the browser's local time). Anything else is undefined.
 */
export function parseLoadTime(v: unknown): number | undefined {
  if (typeof v === 'number') return Number.isFinite(v) && v > 0 ? v : undefined;
  if (typeof v !== 'string' || !/^\d{4}-\d{2}-\d{2}/.test(v)) return undefined;
  const ms = new Date(v.length === 10 ? `${v}T00:00:00` : v).getTime();
  return Number.isFinite(ms) ? ms : undefined;
}

/** Whether a load-time source is fully set: a model column, or an administrator's query. */
export const sourceLoadReady = (src: SourceLoadRef | undefined): src is SourceLoadRef =>
  !!src && (src.kind === 'sql' ? !!src.query : !!src.column);

/** A load-time source's name for menus: the column's or the query's caption, else its id. */
export const sourceLoadLabel = (src: SourceLoadRef) => src.caption ?? (src.kind === 'sql' ? src.query : src.column);

/** Reads a source's load time (ms), or null when it has none. */
export async function readSourceLoad(src: SourceLoadRef, signal?: AbortSignal): Promise<number | null> {
  if (src.kind === 'sql') return parseLoadTime((await loadQueriesApi.run(src.query, signal)).loadedAt) ?? null;
  return parseLoadTime((await metaApi.query(sourceLoadQuery(src), signal)).rows[0]?.[0]) ?? null;
}

/** The dashboard's source load time, re-read every 5 minutes; undefined without a configured source. */
export function useSourceLoad(src: SourceLoadRef | undefined, staleFrom: 'fetched' | 'loaded' | undefined): SourceLoad | undefined {
  const ready = sourceLoadReady(src);
  const q = useQuery({
    queryKey: ['source-load', src],
    queryFn: ({ signal }) => readSourceLoad(src!, signal),
    enabled: ready,
    staleTime: 60_000,
    refetchInterval: 5 * 60_000,
    retry: false,
  });
  if (!ready) return undefined;
  return { at: q.data ?? undefined, staleFromLoad: staleFrom === 'loaded' };
}

/** Where widgets report their fetch times: one store per dashboard view. */
export interface FreshnessStore {
  /** `cached`: the data came from the server's result cache, computed at `updatedAt` (CWBA-161). */
  set(id: string, updatedAt: number, cached?: boolean): void;
  get(id: string): number | undefined;
  cached(id: string): boolean;
  subscribe(fn: () => void): () => void;
}

export function createFreshnessStore(): FreshnessStore {
  const times = new Map<string, number>();
  const fromCache = new Set<string>();
  const subs = new Set<() => void>();
  return {
    set(id, updatedAt, cached = false) {
      if (!updatedAt || (times.get(id) === updatedAt && fromCache.has(id) === cached)) return;
      times.set(id, updatedAt);
      if (cached) fromCache.add(id);
      else fromCache.delete(id);
      subs.forEach((f) => f());
    },
    get: (id) => times.get(id),
    cached: (id) => fromCache.has(id),
    subscribe(fn) {
      subs.add(fn);
      return () => subs.delete(fn);
    },
  };
}

export const FreshnessContext = createContext<FreshnessStore | null>(null);

/**
 * A widget reports the time its shown data was fetched (TanStack Query's dataUpdatedAt), or, for data the server
 * answered from its result cache, when that data was computed (`cachedAt`, CWBA-161).
 */
export function useReportFreshness(id: string, updatedAt: number | undefined, cachedAt?: number) {
  const store = useContext(FreshnessContext);
  useEffect(() => {
    if (store && (cachedAt || updatedAt)) store.set(id, cachedAt || updatedAt!, !!cachedAt);
  }, [store, id, updatedAt, cachedAt]);
  // usage (CWBA-164): the widget's load time, from showing it to its first data
  const shownAt = useRef(Date.now());
  const loaded = useRef(false);
  useEffect(() => {
    if (loaded.current || !updatedAt) return;
    loaded.current = true;
    widgetLoaded(id, shownAt.current);
  }, [id, updatedAt]);
}

/** Whether a widget's shown data came from the server's result cache. */
export function useFromCache(id: string): boolean {
  const store = useContext(FreshnessContext);
  return useSyncExternalStore(store?.subscribe ?? (() => () => {}), () => store?.cached(id) ?? false);
}

/** A card reads its widget's fetch time. */
export function useFetchedAt(id: string): number | undefined {
  const store = useContext(FreshnessContext);
  return useSyncExternalStore(store?.subscribe ?? (() => () => {}), () => store?.get(id));
}

/** The current time, ticking every `ms`, so badges turn stale without anything else changing. */
export function useNow(ms = 30_000): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const t = window.setInterval(() => setNow(Date.now()), ms);
    return () => window.clearInterval(t);
  }, [ms]);
  return now;
}

/** The freshness settings with a new stale threshold (0 = off), keeping the source load settings. */
export function withStaleAfter(f: DashboardSpec['freshness'], minutes: number): DashboardSpec['freshness'] {
  const { staleAfterMinutes: _old, ...rest } = f ?? {};
  const next = minutes ? { ...rest, staleAfterMinutes: minutes } : rest;
  return Object.keys(next).length ? next : undefined;
}
