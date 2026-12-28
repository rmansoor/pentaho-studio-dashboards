/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect } from 'react';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { previewState } from './preview';

/**
 * Dashboard usage (CWBA-164): what an open dashboard records for the administrators' usage report. Views with their
 * load time, each widget's load time, widget actions (drill, details, export), filters used (the parameter's name
 * and how many values were picked; never the values) and pages shown. Records go to the server in batches, every
 * {@link FLUSH_MS} and when the page is hidden. Nothing is recorded while an administrator previews as a role.
 */
export const USAGE_URL = `${CONTEXT}/plugin/studio-dashboards/api/usage`;
export const FLUSH_MS = 15_000;
export const MAX_QUEUE = 200;

export type UsageEvent =
  | { type: 'view'; ms?: number }
  | { type: 'load'; widget: string; ms: number }
  | { type: 'action'; widget: string; action: string }
  | { type: 'filter'; parameter: string; count: number; widget?: string }
  | { type: 'page'; page: string };

export interface UsageRecorder {
  record: (e: UsageEvent) => void;
  flush: () => void;
  stop: () => void;
}

export interface RecorderOptions {
  post?: (body: string) => void;
  every?: number;
}

const defaultPost = (body: string) => {
  void send('POST', USAGE_URL, { body, headers: { 'Content-Type': 'application/json' } }).catch(() => undefined);
};

/**
 * A recorder for one dashboard view: queues events and posts them in batches. The view itself is sent with the
 * first batch; its load time is the slowest first load of a widget seen by then (the dashboard is ready when its
 * last widget is).
 */
export function createUsageRecorder(path: string, opts: RecorderOptions = {}): UsageRecorder {
  const post = opts.post ?? defaultPost;
  let queue: UsageEvent[] = [];
  let viewSent = false;
  const firstLoads = new Map<string, number>();
  const flush = () => {
    if (!viewSent && !previewState()) {
      viewSent = true;
      const ms = firstLoads.size ? Math.max(...firstLoads.values()) : undefined;
      queue.unshift(ms === undefined ? { type: 'view' } : { type: 'view', ms });
    }
    if (!queue.length) return;
    const events = queue.slice(0, MAX_QUEUE);
    queue = [];
    post(JSON.stringify({ path, events }));
  };
  const timer = setInterval(flush, opts.every ?? FLUSH_MS);
  return {
    record: (e) => {
      if (previewState()) return; // an administrator's preview isn't the role's usage
      if (e.type === 'view') return; // sent with the first batch
      if (e.type === 'load' && !firstLoads.has(e.widget)) firstLoads.set(e.widget, e.ms);
      queue.push(e);
      if (queue.length >= MAX_QUEUE - 1) flush();
    },
    flush,
    stop: () => {
      clearInterval(timer);
      flush();
    },
  };
}

let current: UsageRecorder | null = null;

/** Records an event on the open dashboard, if there is one. */
export function recordUsage(e: UsageEvent) {
  current?.record(e);
}

/** Records the open, saved dashboard's usage while it is shown in view mode (a view per opening). */
export function useUsageRecorder(path: string | null, active: boolean) {
  useEffect(() => {
    if (!path || !active || !path.endsWith('.xboard')) return;
    if (previewState()) return;
    const rec = createUsageRecorder(path);
    current = rec;
    const onHide = () => {
      if (document.visibilityState === 'hidden') rec.flush();
    };
    document.addEventListener('visibilitychange', onHide);
    return () => {
      document.removeEventListener('visibilitychange', onHide);
      if (current === rec) current = null;
      rec.stop();
    };
  }, [path, active]);
}

/** Widget load times: the first data after a widget starts loading, once per load. */
export function widgetLoaded(widget: string, startedAt: number, now = Date.now()) {
  const ms = Math.max(0, Math.min(3_600_000, Math.round(now - startedAt)));
  recordUsage({ type: 'load', widget, ms });
}

export interface UsageWidget {
  id: string;
  title: string;
  type: string;
  loads: number;
  actions: number;
  medianMs: number | null;
  p95Ms: number | null;
  neverShown: boolean;
  neverUsed: boolean;
  removed?: boolean;
}

export interface UsageDashboard {
  path: string;
  title?: string;
  missing?: boolean;
  views: number;
  viewers: number;
  medianMs: number | null;
  p95Ms: number | null;
  filters: Record<string, number>;
  widgets: UsageWidget[];
  unused: number;
}

export interface UsageReport {
  days: number;
  dashboards: UsageDashboard[];
  previews: { at: number; admin: string; role: string; path: string }[];
}

export const usageApi = {
  report: (days: number) => getJson<UsageReport>(`${USAGE_URL}/report?days=${days}`),
  roles: () => getJson<{ roles: string[] }>(`${USAGE_URL}/roles`),
};
