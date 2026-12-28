/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useRef } from 'react';
import { CONTEXT } from '@studio/common/lib/api';
import { studioUrl } from '@studio/common/lib/route';

/*
 * Kiosk mode (CWBA-166): a dashboard on a wall screen. The kiosk address (…/xboard.view#kiosk=1&cycle=30&refresh=300)
 * shows it without any chrome, moves to the next page every `cycle` seconds, refreshes the data every `refresh`
 * seconds, and keeps the Pentaho session alive so it can run unattended all day. When the session is lost anyway (a
 * server restart), the page reloads, which shows the login, or signs in again by itself with single sign-on.
 */

export interface KioskOptions {
  /** Seconds on each page; 0 stays on one page. */
  cycle: number;
  /** Seconds between data refreshes; 0 never refreshes. */
  refresh: number;
}
export const KIOSK_DEFAULTS: KioskOptions = { cycle: 30, refresh: 300 };
export const MIN_CYCLE = 5;
export const MIN_REFRESH = 30;
/** How often the session is touched: well inside the shortest usual session timeout (30 minutes, often 10). */
export const KEEP_ALIVE_MS = 4 * 60_000;
/** Failed keep-alives in a row before the page reloads. */
export const RELOAD_AFTER = 2;

const seconds = (raw: string | null, dflt: number, min: number) => {
  if (raw === null || raw === '') return dflt;
  const n = Math.round(Number(raw));
  if (!Number.isFinite(n) || n < 0) return dflt;
  return n === 0 ? 0 : Math.max(min, Math.min(n, 86_400));
};

/** The kiosk options in an address's hash, or null when it isn't a kiosk address. */
export function kioskFromHash(hash: string): KioskOptions | null {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  const on = hs.get('kiosk');
  if (on === null || on === '0' || on === 'false') return null;
  return { cycle: seconds(hs.get('cycle'), KIOSK_DEFAULTS.cycle, MIN_CYCLE), refresh: seconds(hs.get('refresh'), KIOSK_DEFAULTS.refresh, MIN_REFRESH) };
}

/** The kiosk address of a saved dashboard. */
export function kioskUrl(path: string, o: KioskOptions): string {
  const url = new URL(studioUrl(null, path, 'view'), window.location.origin);
  url.hash = `kiosk=1&cycle=${o.cycle}&refresh=${o.refresh}`;
  return url.href;
}

/** The page after `current`, round the end. */
export const nextPage = (ids: string[], current: string) => ids[(ids.indexOf(current) + 1) % ids.length] ?? current;

/** Whether the session is still there: the user's name, not a login page or an error. */
export async function sessionAlive(): Promise<boolean> {
  try {
    const res = await fetch(`${CONTEXT}/api/session/userName`, { credentials: 'same-origin', cache: 'no-store', headers: { Accept: 'text/plain' } });
    if (!res.ok || res.redirected) return false;
    const text = (await res.text()).trim();
    return !!text && !text.startsWith('<');
  } catch {
    return false;
  }
}

/**
 * Runs the kiosk while `options` is set: the page cycle, the data refresh and the keep-alive. Each timer reads the
 * latest values through refs, so re-renders never restart them.
 */
export function useKiosk(
  options: KioskOptions | null,
  pages: string[],
  page: string,
  setPage: (id: string) => void,
  refreshAll: () => void,
  reload: () => void = () => window.location.reload(),
) {
  const latest = useRef({ pages, page, setPage, refreshAll, reload });
  latest.current = { pages, page, setPage, refreshAll, reload };
  const cycle = options?.cycle ?? 0;
  const refresh = options?.refresh ?? 0;
  const on = !!options;
  useEffect(() => {
    if (!on || !cycle) return;
    const id = window.setInterval(() => {
      const l = latest.current;
      if (l.pages.length < 2) return;
      // remembered here too: the next turn must not wait for the page to draw
      l.page = nextPage(l.pages, l.page);
      l.setPage(l.page);
    }, cycle * 1000);
    return () => window.clearInterval(id);
  }, [on, cycle]);
  useEffect(() => {
    if (!on || !refresh) return;
    const id = window.setInterval(() => latest.current.refreshAll(), refresh * 1000);
    return () => window.clearInterval(id);
  }, [on, refresh]);
  useEffect(() => {
    if (!on) return;
    let failures = 0;
    const id = window.setInterval(() => {
      void sessionAlive().then((alive) => {
        failures = alive ? 0 : failures + 1;
        if (failures >= RELOAD_AFTER) latest.current.reload();
      });
    }, KEEP_ALIVE_MS);
    return () => window.clearInterval(id);
  }, [on]);
}
