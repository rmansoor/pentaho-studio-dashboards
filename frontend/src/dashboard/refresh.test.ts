/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DashboardWidget } from '@studio/common/lib/types';
import { MIN_REFRESH_SECONDS, refreshLabel, refreshPlan, startRefresh, type RefreshEnv, type RefreshTarget } from './refresh';
import { newDashboard, withDashboardRefresh } from './spec';

const w = (id: string, type: DashboardWidget['type'], refreshSeconds?: number): DashboardWidget => ({ id, type, title: id, showTitle: true, refreshSeconds });

describe('refreshPlan', () => {
  it('keeps each refreshable widget’s own interval and the dashboard interval separately', () => {
    const plan = refreshPlan({
      widgets: [w('a', 'analysis', 30), w('r', 'report', 300), w('k', 'kpi'), w('e', 'embed', 60), w('t', 'text', 30)],
      refresh: { seconds: 900 },
    });
    expect(plan).toEqual({ widgets: { a: 30, r: 300, e: 60 }, dashboard: 900 });
  });

  it('clamps tiny intervals and ignores zero, negative and missing ones', () => {
    const plan = refreshPlan({ widgets: [w('a', 'analysis', 1), w('b', 'analysis', 0), w('c', 'analysis', -5)] });
    expect(plan).toEqual({ widgets: { a: MIN_REFRESH_SECONDS }, dashboard: undefined });
  });
});

describe('startRefresh', () => {
  let hidden = false;
  let visible: (() => void) | null = null;
  const env: RefreshEnv = { isHidden: () => hidden, onVisible: (cb) => ((visible = cb), () => (visible = null)) };
  beforeEach(() => {
    vi.useFakeTimers();
    hidden = false;
  });
  afterEach(() => vi.useRealTimers());

  it('refreshes only the widgets that are due', () => {
    const fired: RefreshTarget[] = [];
    const stop = startRefresh({ widgets: { a: 30, b: 30, c: 60 } }, (t) => fired.push(t), env);
    vi.advanceTimersByTime(30_000);
    expect(fired).toEqual([['a', 'b']]);
    vi.advanceTimersByTime(30_000);
    expect(fired).toHaveLength(3); // both timers fall due at 60 s, in either order
    expect(fired.slice(1)).toEqual(expect.arrayContaining([['a', 'b'], ['c']]));
    stop();
    vi.advanceTimersByTime(120_000);
    expect(fired).toHaveLength(3);
    expect(visible).toBeNull();
  });

  it('runs the dashboard interval as a refresh of everything', () => {
    const fired: RefreshTarget[] = [];
    startRefresh({ widgets: {}, dashboard: 300 }, (t) => fired.push(t), env);
    vi.advanceTimersByTime(299_000);
    expect(fired).toEqual([]);
    vi.advanceTimersByTime(1_000);
    expect(fired).toEqual(['all']);
  });

  it('holds refreshes while the page is hidden and fires them once when it shows again', () => {
    const fired: RefreshTarget[] = [];
    startRefresh({ widgets: { a: 30, c: 60 } }, (t) => fired.push(t), env);
    hidden = true;
    vi.advanceTimersByTime(180_000);
    expect(fired).toEqual([]);
    hidden = false;
    visible!();
    expect(fired).toEqual([['a', 'c']]);
    visible!();
    expect(fired).toHaveLength(1);
  });

  it('collapses held refreshes into one full refresh when the dashboard interval fell due', () => {
    const fired: RefreshTarget[] = [];
    startRefresh({ widgets: { a: 30 }, dashboard: 60 }, (t) => fired.push(t), env);
    hidden = true;
    vi.advanceTimersByTime(60_000);
    hidden = false;
    visible!();
    expect(fired).toEqual(['all']);
  });
});

describe('dashboard refresh setting', () => {
  it('sets, changes and clears the interval without losing an event trigger', () => {
    const d = newDashboard();
    const on = withDashboardRefresh(d, 300);
    expect(on.refresh).toEqual({ seconds: 300 });
    expect(withDashboardRefresh(on, 0)).not.toHaveProperty('refresh');
    const ev = withDashboardRefresh({ ...d, refresh: { seconds: 60, onEvent: 'etl.done' } }, 0);
    expect(ev.refresh).toEqual({ onEvent: 'etl.done' });
  });

  it('labels intervals', () => {
    expect([0, 30, 300, 3600].map(refreshLabel)).toEqual(['Off', 'Every 30 s', 'Every 5 min', 'Every 1 h']);
  });
});
