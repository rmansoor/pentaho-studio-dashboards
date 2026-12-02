import { createContext, useContext, useEffect, useState, useSyncExternalStore } from 'react';

/**
 * Data freshness (CWBA-143). Each data widget reports when its data was fetched; its card shows "as of <time>" and,
 * when the dashboard sets a staleness threshold, a warning once the data is older than that.
 */

/** Thresholds offered in the dashboard menu, in minutes (0 = off). */
export const STALE_CHOICES = [0, 5, 15, 60, 240, 1440];

export function staleLabel(minutes: number): string {
  if (!(minutes > 0)) return 'Off';
  if (minutes < 60) return `${minutes} min`;
  if (minutes < 1440) return `${minutes / 60} h`;
  return `${minutes / 1440} day${minutes === 1440 ? '' : 's'}`;
}

export interface Freshness {
  /** "as of 14:03", or "as of Dec 1, 14:03" for data from another day. */
  label: string;
  /** The full time, for the tooltip. */
  title: string;
  stale: boolean;
  /** How old the data is, e.g. "3 h". */
  age: string;
}

const age = (ms: number) => {
  const m = Math.floor(ms / 60_000);
  if (m < 1) return 'less than a minute';
  if (m < 60) return `${m} min`;
  const h = Math.floor(m / 60);
  if (h < 48) return `${h} h`;
  return `${Math.floor(h / 24)} days`;
};

/** The badge for data fetched at `updatedAt` (ms), seen at `now`; null before the first result. */
export function freshness(updatedAt: number | undefined, now: number, staleAfterMinutes?: number): Freshness | null {
  if (!updatedAt) return null;
  const d = new Date(updatedAt);
  const sameDay = new Date(now).toDateString() === d.toDateString();
  const time = d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
  const label = `as of ${sameDay ? time : `${d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' })}, ${time}`}`;
  // a missing, zero or negative threshold (a hand-edited spec) means no stale warning
  const stale = staleAfterMinutes !== undefined && staleAfterMinutes > 0 && now - updatedAt > staleAfterMinutes * 60_000;
  return { label, title: `Data fetched ${d.toLocaleString()}`, stale, age: age(Math.max(0, now - updatedAt)) };
}

/** Where widgets report their fetch times: one store per dashboard view. */
export interface FreshnessStore {
  set(id: string, updatedAt: number): void;
  get(id: string): number | undefined;
  subscribe(fn: () => void): () => void;
}

export function createFreshnessStore(): FreshnessStore {
  const times = new Map<string, number>();
  const subs = new Set<() => void>();
  return {
    set(id, updatedAt) {
      if (!updatedAt || times.get(id) === updatedAt) return;
      times.set(id, updatedAt);
      subs.forEach((f) => f());
    },
    get: (id) => times.get(id),
    subscribe(fn) {
      subs.add(fn);
      return () => subs.delete(fn);
    },
  };
}

export const FreshnessContext = createContext<FreshnessStore | null>(null);

/** A widget reports the time its shown data was fetched (TanStack Query's dataUpdatedAt). */
export function useReportFreshness(id: string, updatedAt: number | undefined) {
  const store = useContext(FreshnessContext);
  useEffect(() => {
    if (store && updatedAt) store.set(id, updatedAt);
  }, [store, id, updatedAt]);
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
