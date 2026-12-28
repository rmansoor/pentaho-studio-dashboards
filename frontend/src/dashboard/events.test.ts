/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { EVENT_SETTLE_MS, createEventBus, eventPlan, onEventNames, useDashboardEvents, useLiveSeries, type EventSourceLike } from './events';
import { sparkPath } from './LiveTile';

/** A fake EventSource: records its URL and listeners; `emit` delivers an event. */
class FakeSource implements EventSourceLike {
  static all: FakeSource[] = [];
  listeners = new Map<string, ((e: MessageEvent) => void)[]>();
  closed = false;
  constructor(public url: string) {
    FakeSource.all.push(this);
  }
  addEventListener(type: string, fn: (e: MessageEvent) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]);
  }
  close() {
    this.closed = true;
  }
  emit(topic: string, data: unknown, id = '1') {
    this.listeners.get(topic)?.forEach((fn) => fn({ data: JSON.stringify(data), lastEventId: id } as MessageEvent));
  }
}

const open = (u: string) => new FakeSource(u);
const live = () => FakeSource.all.filter((s) => !s.closed);

beforeEach(() => {
  FakeSource.all = [];
  vi.useFakeTimers();
});
afterEach(() => vi.useRealTimers());

const w = (id: string, extra: Partial<DashboardWidget>): DashboardWidget => ({ id, type: 'analysis', title: id, showTitle: true, ...extra });

describe('event bus (CWBA-159)', () => {
  it('carries every subscribed topic on one stream, reopened when the set changes, from the last event seen', () => {
    const bus = createEventBus({ url: '/ev', open, delay: 10 });
    const got: unknown[] = [];
    const offA = bus.subscribe('etl:nightly', (d) => got.push(d));
    bus.subscribe('olap:flush', () => got.push('flush'));
    vi.advanceTimersByTime(10);
    expect(live().map((s) => s.url)).toEqual(['/ev?topic=etl%3Anightly&topic=olap%3Aflush']);
    live()[0].emit('etl:nightly', { at: 5 }, '7');
    live()[0].emit('olap:flush', {}, '8');
    expect(got).toEqual([{ at: 5 }, 'flush']);
    offA();
    vi.advanceTimersByTime(10);
    expect(live().map((s) => s.url)).toEqual(['/ev?topic=olap%3Aflush&lastEventId=8']);
    expect(FakeSource.all[0].closed).toBe(true);
  });

  it('closes the stream when nobody listens', () => {
    const bus = createEventBus({ url: '/ev', open, delay: 10 });
    const off = bus.subscribe('etl:x', () => {});
    vi.advanceTimersByTime(10);
    off();
    vi.advanceTimersByTime(10);
    expect(live()).toEqual([]);
  });
});

describe('eventPlan', () => {
  const widgets = [
    w('cube', { path: '/public/a.xview' }),
    w('kpi', { type: 'kpi', query: { kind: 'analysis', spec: {} } as DashboardWidget['query'] }),
    w('report', { type: 'report', query: { kind: 'report', spec: { domain: 'orders' } } as DashboardWidget['query'] }),
    w('chart', { query: { kind: 'chart', spec: { source: { domain: 'orders', model: 'm' } } } as DashboardWidget['query'] }),
    w('saved', { type: 'report', path: '/public/b.xtable' }),
    w('text', { type: 'text' }),
  ];

  it('listens only when the dashboard names an event, and maps each topic to the widgets it concerns', () => {
    expect(eventPlan({ widgets, refresh: { seconds: 60 } }).size).toBe(0);
    const p = eventPlan({ widgets, refresh: { onEvent: 'nightly-load, bad name, nightly-load' } });
    expect(Object.fromEntries(p)).toEqual({
      'etl:nightly-load': 'all',
      'olap:flush': ['cube', 'kpi'],
      'file:/public/a.xview': ['cube'],
      'meta:orders': ['report', 'chart'],
      'file:/public/b.xtable': ['saved'],
    });
    expect(onEventNames(' a ,b,,a ')).toEqual(['a', 'b']);
  });
});

describe('useDashboardEvents', () => {
  it('refreshes the widgets a source change concerns, everything on a named event, once for a burst', () => {
    const bus = createEventBus({ url: '/ev', open, delay: 0 });
    const spec: Pick<DashboardSpec, 'widgets' | 'refresh'> = { widgets: [w('cube', { path: '/public/a.xview' }), w('other', { path: '/public/b.xview' })], refresh: { onEvent: 'nightly' } };
    const all = vi.fn();
    const some = vi.fn();
    const { unmount } = renderHook(() => useDashboardEvents(spec, all, some, true, () => bus));
    act(() => vi.advanceTimersByTime(1));
    const s = live()[0];
    act(() => {
      s.emit('file:/public/a.xview', {});
      s.emit('file:/public/a.xview', {});
      vi.advanceTimersByTime(EVENT_SETTLE_MS);
    });
    expect(some).toHaveBeenCalledTimes(1);
    expect(some).toHaveBeenCalledWith(['cube']);
    act(() => {
      s.emit('olap:flush', {});
      s.emit('etl:nightly', {});
      vi.advanceTimersByTime(EVENT_SETTLE_MS);
    });
    expect(all).toHaveBeenCalledTimes(1);
    expect(some).toHaveBeenCalledTimes(1);
    unmount();
    act(() => vi.advanceTimersByTime(1));
    expect(live()).toEqual([]);
  });
});

describe('live tiles', () => {
  it('append each point and keep only the latest ones, however long the tile is open', () => {
    const bus = createEventBus({ url: '/ev', open, delay: 0 });
    const { result } = renderHook(() => useLiveSeries('orders', 3, () => bus));
    act(() => vi.advanceTimersByTime(1));
    const s = live()[0];
    expect(s.url).toBe('/ev?topic=live%3Aorders');
    act(() => {
      for (let i = 1; i <= 3600; i++) s.emit('live:orders', { value: i, at: i });
      s.emit('live:orders', { value: 'x' });
    });
    expect(result.current).toEqual([{ value: 3598, at: 3598 }, { value: 3599, at: 3599 }, { value: 3600, at: 3600 }]);
  });

  it('draws a sparkline across the tile', () => {
    expect(sparkPath([{ value: 1, at: 0 }], 100, 10)).toBe('');
    expect(sparkPath([{ value: 0, at: 0 }, { value: 10, at: 1 }, { value: 5, at: 2 }], 100, 10)).toBe('M0.0,10.0 L50.0,0.0 L100.0,5.0');
  });
});
