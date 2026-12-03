import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FreshnessBadge } from './FreshnessBadge';
import { FreshnessContext, createFreshnessStore, freshness, staleLabel, useReportFreshness } from './freshness';

const T = new Date(2026, 11, 2, 14, 3).getTime();
const MIN = 60_000;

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

  it('shows nothing before data arrives, or outside a dashboard', () => {
    render(<FreshnessContext.Provider value={createFreshnessStore()}><FreshnessBadge widgetId="none" /></FreshnessContext.Provider>);
    render(<FreshnessBadge widgetId="w1" />);
    expect(document.querySelector('[data-freshness]')).toBeNull();
  });
});
