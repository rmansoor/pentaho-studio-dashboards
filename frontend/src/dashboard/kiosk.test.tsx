/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { KEEP_ALIVE_MS, kioskFromHash, kioskUrl, nextPage, sessionAlive, useKiosk, type KioskOptions } from './kiosk';

/* CWBA-166: kiosk mode. */

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('kiosk addresses (CWBA-166)', () => {
  it('reads the options, with defaults and limits', () => {
    expect(kioskFromHash('#f.x=1')).toBeNull();
    expect(kioskFromHash('#kiosk=0')).toBeNull();
    expect(kioskFromHash('#kiosk=1')).toEqual({ cycle: 30, refresh: 300 });
    expect(kioskFromHash('#kiosk&cycle=2&refresh=10')).toEqual({ cycle: 5, refresh: 30 });
    expect(kioskFromHash('#kiosk=1&cycle=0&refresh=0')).toEqual({ cycle: 0, refresh: 0 });
    expect(kioskFromHash('#kiosk=1&cycle=abc&refresh=-4')).toEqual({ cycle: 30, refresh: 300 });
    expect(kioskFromHash('#kiosk=1&cycle=999999')).toEqual({ cycle: 86400, refresh: 300 });
  });

  it('writes the address of a saved dashboard', () => {
    expect(kioskUrl('/public/Ops board.xboard', { cycle: 20, refresh: 600 })).toBe(
      `${window.location.origin}/pentaho/api/repos/:public:Ops%20board.xboard/xboard.view#kiosk=1&cycle=20&refresh=600`,
    );
    expect(nextPage(['a', 'b', 'c'], 'c')).toBe('a');
    expect(nextPage(['a', 'b', 'c'], 'a')).toBe('b');
  });

  it('knows a lost session from a login page or an error', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('admin', { status: 200 })));
    expect(await sessionAlive()).toBe(true);
    vi.stubGlobal('fetch', vi.fn(async () => new Response('<html>Login</html>', { status: 200 })));
    expect(await sessionAlive()).toBe(false);
    vi.stubGlobal('fetch', vi.fn(async () => new Response('', { status: 401 })));
    expect(await sessionAlive()).toBe(false);
    vi.stubGlobal('fetch', vi.fn(async () => Promise.reject(new Error('offline'))));
    expect(await sessionAlive()).toBe(false);
    vi.unstubAllGlobals();
  });
});

describe('useKiosk (CWBA-166)', () => {
  let host: HTMLDivElement;
  let root: Root;
  let alive = true;
  const calls = { fetch: 0 };
  beforeEach(() => {
    vi.useFakeTimers();
    alive = true;
    calls.fetch = 0;
    vi.stubGlobal('fetch', vi.fn(async () => {
      calls.fetch++;
      return alive ? new Response('admin', { status: 200 }) : new Response('', { status: 401 });
    }));
    host = document.body.appendChild(document.createElement('div'));
    root = createRoot(host);
  });
  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  function run(options: KioskOptions | null) {
    const seen: string[] = [];
    const refreshed = { n: 0 };
    const reloaded = { n: 0 };
    function Host() {
      const [page, setPage] = useState('p1');
      useKiosk(options, ['p1', 'p2', 'p3'], page, (id) => { seen.push(id); setPage(id); }, () => refreshed.n++, () => reloaded.n++);
      return null;
    }
    act(() => root.render(<Host />));
    return { seen, refreshed, reloaded };
  }

  it('cycles the pages, refreshes and keeps the session alive for a whole day', async () => {
    const { seen, refreshed, reloaded } = run({ cycle: 30, refresh: 300 });
    for (let minute = 0; minute < 24 * 60; minute++) await act(async () => vi.advanceTimersByTimeAsync(60_000));
    expect(seen.length).toBe(24 * 60 * 2);
    expect(seen.slice(0, 4)).toEqual(['p2', 'p3', 'p1', 'p2']);
    expect(refreshed.n).toBe(24 * 12);
    expect(calls.fetch).toBe(Math.floor((24 * 60 * 60_000) / KEEP_ALIVE_MS));
    expect(reloaded.n).toBe(0);
  });

  it('reloads the page after the session is lost twice in a row', async () => {
    const { reloaded } = run({ cycle: 0, refresh: 0 });
    await act(async () => vi.advanceTimersByTimeAsync(KEEP_ALIVE_MS));
    alive = false;
    await act(async () => vi.advanceTimersByTimeAsync(KEEP_ALIVE_MS));
    expect(reloaded.n).toBe(0);
    await act(async () => vi.advanceTimersByTimeAsync(KEEP_ALIVE_MS));
    expect(reloaded.n).toBe(1);
  });

  it('does nothing when not a kiosk', async () => {
    const { seen, refreshed } = run(null);
    await act(async () => vi.advanceTimersByTimeAsync(3_600_000));
    expect(seen).toEqual([]);
    expect(refreshed.n).toBe(0);
    expect(calls.fetch).toBe(0);
  });
});
