/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FreshnessBadge } from './FreshnessBadge';
import { FreshnessContext, createFreshnessStore, freshness, parseLoadTime, sourceLoadQuery, staleLabel, useReportFreshness, withStaleAfter } from './freshness';

const T = new Date(2026, 11, 2, 14, 3).getTime();
const MIN = 60_000;

describe('source load time (CWBA-189)', () => {
  const LOADED = new Date(2026, 11, 2, 6, 0).getTime();

  it('adds "loaded <time>" to the badge and the tooltip', () => {
    const f = freshness(T, T + 5 * MIN, undefined, { at: LOADED })!;
    expect(f.label).toMatch(/^as of \d{1,2}:03( [AP]M)? · loaded 0?6:00/);
    expect(f.title).toMatch(/^Data fetched .*; source loaded /);
    expect(freshness(T, T + 5 * MIN, undefined, { at: undefined })!.label).not.toContain('loaded');
  });

  it('names the year of a load time from another year, and says years for very old data', () => {
    const old = new Date(2005, 4, 31).getTime();
    const f = freshness(T, T + 5 * MIN, 60, { at: old, staleFromLoad: true })!;
    expect(f.label).toMatch(/loaded \w+ 31, 2005, /);
    expect(f.age).toBe('21 years');
  });

  it('measures staleness from the load when asked, and from the fetch while the load time is unknown', () => {
    // fetched 5 min ago, loaded 8 h ago, threshold 60 min
    expect(freshness(T, T + 5 * MIN, 60, { at: LOADED })!.stale).toBe(false);
    const byLoad = freshness(T, T + 5 * MIN, 60, { at: LOADED, staleFromLoad: true })!;
    expect(byLoad.stale).toBe(true);
    expect(byLoad.age).toBe('8 h');
    expect(freshness(T, T + 5 * MIN, 60, { staleFromLoad: true })!.stale).toBe(false);
  });

  it('reads the load time from a query cell: the server’s local date-time, a date, or ms', () => {
    expect(parseLoadTime('2026-12-02T06:00:00')).toBe(LOADED);
    expect(parseLoadTime('2026-12-02')).toBe(new Date(2026, 11, 2).getTime());
    expect(parseLoadTime(LOADED)).toBe(LOADED);
    expect([parseLoadTime(null), parseLoadTime('n/a'), parseLoadTime(0), parseLoadTime(true)]).toEqual([undefined, undefined, undefined, undefined]);
  });

  it('asks the report model for the column’s latest value', () => {
    expect(sourceLoadQuery({ domain: 'audit.xmi', model: 'BV_AUDIT', column: 'LOAD_TS' })).toEqual({
      domain: 'audit.xmi', model: 'BV_AUDIT', columns: [{ column: 'LOAD_TS', aggregation: 'MAXIMUM' }], limit: 1,
    });
  });

  it('changing the stale threshold keeps the source load settings', () => {
    const src = { domain: 'd', model: 'm', column: 'c' };
    expect(withStaleAfter({ staleAfterMinutes: 15, sourceLoad: src, staleFrom: 'loaded' }, 0)).toEqual({ sourceLoad: src, staleFrom: 'loaded' });
    expect(withStaleAfter({ sourceLoad: src }, 60)).toEqual({ sourceLoad: src, staleAfterMinutes: 60 });
    expect(withStaleAfter({ staleAfterMinutes: 15 }, 0)).toBeUndefined();
    expect(withStaleAfter(undefined, 5)).toEqual({ staleAfterMinutes: 5 });
  });
});

describe('freshness', () => {
  it('reads "as of <time>" for today, with the date for an older day; nothing before the first result', () => {
    expect(freshness(T, T + 5 * MIN)?.label).toMatch(/^as of \d{1,2}:03/);
    expect(freshness(T, T + 26 * 60 * MIN)?.label).toMatch(/^as of \w+ 2, /);
    expect(freshness(0, T)).toBeNull();
    expect(freshness(undefined, T)).toBeNull();
  });

  it('is stale only past the threshold, and never without a positive one', () => {
    expect(freshness(T, T + 14 * MIN, 15)?.stale).toBe(false);
    expect(freshness(T, T + 16 * MIN, 15)?.stale).toBe(true);
    expect(freshness(T, T + 600 * MIN)?.stale).toBe(false);
    expect(freshness(T, T + 600 * MIN, 0)?.stale).toBe(false);
    expect(freshness(T, T + 600 * MIN, -5)?.stale).toBe(false);
  });

  it('says how old the data is', () => {
    expect(freshness(T, T + 20_000)?.age).toBe('less than a minute');
    expect(freshness(T, T + 7 * MIN)?.age).toBe('7 min');
    expect(freshness(T, T + 180 * MIN)?.age).toBe('3 h');
    expect(freshness(T, T + 3 * 24 * 60 * MIN)?.age).toBe('3 days');
  });

  it('labels the menu choices', () => {
    expect([0, 5, 60, 240, 1440, 2880].map(staleLabel)).toEqual(['Off', '5 min', '1 h', '4 h', '1 day', '2 days']);
  });

  it('the store keeps the latest time per widget and only notifies on a change', () => {
    const s = createFreshnessStore();
    const fn = vi.fn();
    const off = s.subscribe(fn);
    s.set('a', T);
    s.set('a', T);
    s.set('b', 0);
    expect(s.get('a')).toBe(T);
    expect(s.get('b')).toBeUndefined();
    expect(fn).toHaveBeenCalledTimes(1);
    off();
    s.set('a', T + 1);
    expect(fn).toHaveBeenCalledTimes(1);
  });
});

describe('FreshnessBadge', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    vi.setSystemTime(T);
  });
  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  function Widget({ at }: { at: number }) {
    useReportFreshness('w1', at);
    return null;
  }

  it('shows the fetch time a widget reports, and turns into a warning once older than the threshold', () => {
    const store = createFreshnessStore();
    render(
      <FreshnessContext.Provider value={store}>
        <Widget at={T} />
        <FreshnessBadge widgetId="w1" staleAfterMinutes={15} />
      </FreshnessContext.Provider>,
    );
    const badge = () => document.querySelector('[data-freshness]') as HTMLElement;
    expect(badge().dataset.freshness).toBe('fresh');
    expect(badge().textContent).toMatch(/^as of /);
    act(() => {
      vi.setSystemTime(T + 16 * MIN);
      vi.advanceTimersByTime(30_000);
    });
    expect(badge().dataset.freshness).toBe('stale');
    expect(badge().textContent).toMatch(/^Stale · as of /);
    expect(screen.getByLabelText(/16 min old, more than the dashboard’s 15 min limit/)).toBeTruthy();
  });

  it('with the stale warning on the source load, says the source is old, not the fetch', () => {
    const store = createFreshnessStore();
    render(
      <FreshnessContext.Provider value={store}>
        <Widget at={T} />
        <FreshnessBadge widgetId="w1" staleAfterMinutes={60} load={{ at: T - 8 * 60 * MIN, staleFromLoad: true }} />
      </FreshnessContext.Provider>,
    );
    const badge = document.querySelector('[data-freshness]') as HTMLElement;
    expect(badge.dataset.freshness).toBe('stale');
    expect(badge.textContent).toMatch(/^Stale · as of .* · loaded /);
    expect(screen.getByLabelText(/the source was loaded 8 h ago, more than the dashboard’s 60 min limit/)).toBeTruthy();
  });

  it('says when data came from the server cache, with the time it was computed (CWBA-161)', () => {
    const store = createFreshnessStore();
    function Cached({ cachedAt }: { cachedAt?: number }) {
      useReportFreshness('w1', T, cachedAt);
      return null;
    }
    const { rerender } = render(
      <FreshnessContext.Provider value={store}>
        <Cached cachedAt={T - 20 * MIN} />
        <FreshnessBadge widgetId="w1" staleAfterMinutes={15} />
      </FreshnessContext.Provider>,
    );
    const badge = () => document.querySelector('[data-freshness]') as HTMLElement;
    expect(store.get('w1')).toBe(T - 20 * MIN);
    expect(badge().dataset.cached).toBe('true');
    expect(badge().dataset.freshness).toBe('stale');
    expect(badge().textContent).toMatch(/^Stale · as of .* · cached$/);
    expect(badge().title).toMatch(/result cache/);
    // a refresh brings data the server just ran
    rerender(
      <FreshnessContext.Provider value={store}>
        <Cached />
        <FreshnessBadge widgetId="w1" staleAfterMinutes={15} />
      </FreshnessContext.Provider>,
    );
    expect(badge().dataset.cached).toBeUndefined();
    expect(badge().textContent).toMatch(/^as of [^·]*$/);
  });

  it('shows nothing before data arrives, or outside a dashboard', () => {
    render(<FreshnessContext.Provider value={createFreshnessStore()}><FreshnessBadge widgetId="none" /></FreshnessContext.Provider>);
    render(<FreshnessBadge widgetId="w1" />);
    expect(document.querySelector('[data-freshness]')).toBeNull();
  });
});
