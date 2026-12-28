/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';
import { useDashboardEvents } from './events';
import { wantFresh } from './batch';

/** Widgets whose content comes from a query or another page, so refreshing them means something. */
const REFRESHABLE = new Set<DashboardWidget['type']>(['analysis', 'kpi', 'report', 'embed', 'prompt']);
/** Shortest interval honoured, so a hand-edited file can't hammer the server. */
export const MIN_REFRESH_SECONDS = 10;

export interface RefreshPlan {
  /** widget id -> seconds, for widgets with their own interval */
  widgets: Record<string, number>;
  /** whole-dashboard interval in seconds, if any */
  dashboard?: number;
}

const clamp = (s: number | undefined) => (s && s > 0 && Number.isFinite(s) ? Math.max(MIN_REFRESH_SECONDS, s) : undefined);

export function refreshPlan(spec: Pick<DashboardSpec, 'widgets' | 'refresh'>): RefreshPlan {
  const widgets: Record<string, number> = {};
  for (const w of spec.widgets) {
    const s = clamp(w.refreshSeconds);
    if (s && REFRESHABLE.has(w.type)) widgets[w.id] = s;
  }
  return { widgets, dashboard: clamp(spec.refresh?.seconds) };
}

export type RefreshTarget = string[] | 'all';

export interface RefreshEnv {
  isHidden: () => boolean;
  onVisible: (cb: () => void) => () => void;
}

const browserEnv: RefreshEnv = {
  isHidden: () => typeof document !== 'undefined' && document.hidden,
  onVisible: (cb) => {
    const h = () => !document.hidden && cb();
    document.addEventListener('visibilitychange', h);
    return () => document.removeEventListener('visibilitychange', h);
  },
};

/**
 * Starts one timer per distinct interval. Widgets sharing an interval refresh together; the dashboard interval
 * refreshes everything. While the page is hidden nothing fires; what fell due is fired once when it shows again.
 * Returns a stop function.
 */
export function startRefresh(plan: RefreshPlan, fire: (t: RefreshTarget) => void, env: RefreshEnv = browserEnv): () => void {
  const groups = new Map<number, string[]>();
  for (const [id, s] of Object.entries(plan.widgets)) groups.set(s, [...(groups.get(s) ?? []), id]);
  let pendingAll = false;
  const pending = new Set<string>();
  const run = (t: RefreshTarget) => {
    if (env.isHidden()) {
      if (t === 'all') pendingAll = true;
      else t.forEach((id) => pending.add(id));
      return;
    }
    fire(t);
  };
  const timers = [...groups].map(([s, ids]) => setInterval(() => run(ids), s * 1000));
  if (plan.dashboard) timers.push(setInterval(() => run('all'), plan.dashboard * 1000));
  const off = env.onVisible(() => {
    if (pendingAll) fire('all');
    else if (pending.size) fire([...pending]);
    pendingAll = false;
    pending.clear();
  });
  return () => {
    timers.forEach(clearInterval);
    off();
  };
}

/** A key that changes only for an intended refresh of this widget. */
export type RefreshKeys = (id: string) => number;

/**
 * Refresh state for the board: a per-widget key that the widget watches (see {@link useRefetchOn}), plus
 * manual refresh of one widget or all of them.
 */
export function useDashboardRefresh(spec: Pick<DashboardSpec, 'widgets' | 'refresh'>, active = true) {
  const [all, setAll] = useState(0);
  const [ticks, setTicks] = useState<Record<string, number>>({});
  const refreshAll = useCallback(() => setAll((n) => n + 1), []);
  const refreshWidgets = useCallback((ids: string[]) => setTicks((t) => {
    const next = { ...t };
    for (const id of ids) next[id] = (next[id] ?? 0) + 1;
    return next;
  }), []);
  const plan = useMemo(() => refreshPlan(spec), [spec]);
  const planKey = JSON.stringify(plan);
  useEffect(() => {
    if (!active) return;
    return startRefresh(JSON.parse(planKey) as RefreshPlan, (t) => (t === 'all' ? refreshAll() : refreshWidgets(t)));
  }, [planKey, active, refreshAll, refreshWidgets]);
  // event-driven refresh (CWBA-159): named events refresh everything, source changes only the widgets concerned
  useDashboardEvents(spec, refreshAll, refreshWidgets, active);
  const keyFor = useCallback<RefreshKeys>((id) => all + (ticks[id] ?? 0), [all, ticks]);
  return { keyFor, refreshAll, refreshWidget: (id: string) => refreshWidgets([id]), plan };
}

/**
 * Calls refetch whenever the key changes after the first render (the first render fetches anyway). A refresh wants
 * new data, so its queries skip the server's result cache (CWBA-161).
 */
export function useRefetchOn(key: number, refetch: () => unknown) {
  const last = useRef(key);
  const fn = useRef(refetch);
  fn.current = refetch;
  useEffect(() => {
    if (last.current === key) return;
    last.current = key;
    wantFresh();
    void fn.current();
  }, [key]);
}

export const REFRESH_CHOICES = [0, 30, 60, 300, 900, 3600];
export const refreshLabel = (n: number) =>
  !n ? t('refresh.off') : n >= 3600 ? t('refresh.h', { n: n / 3600 }) : n >= 60 ? t('refresh.min', { n: n / 60 }) : t('refresh.s', { n });
