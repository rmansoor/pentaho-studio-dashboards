import { studioUrl } from '@studio/common/lib/route';
import type { ParamValue, WidgetLink } from '@studio/common/lib/types';
import type { ParamState } from './params';
import { writeUrlParams } from './urlState';

/**
 * Linked dashboards (CWBA-155): a click on a member or a row opens another dashboard with the clicked value as one
 * of its filters, plus any of this dashboard's filters the link carries. Opened in this tab, the target gets a link
 * back to this dashboard as it was (filters included).
 */

const BACK = 'back';
const BACK_TITLE = 'backTitle';

/** A dashboard's address with a hash: the plugin's view perspective, or the dev page's own form when run there. */
export function dashboardUrl(path: string, hash: string, here: Pick<Location, 'origin' | 'pathname'> = window.location): string {
  const extra = hash.replace(/^#/, '');
  if (/\/api\/repos\//.test(here.pathname)) return `${here.origin}${studioUrl('dashboard', path, 'view')}${extra ? `#${extra}` : ''}`;
  return `${here.origin}${here.pathname}#type=dashboard&mode=view&path=${encodeURIComponent(path)}${extra ? `&${extra}` : ''}`;
}

/** Where a click opens: the target with the clicked value (and carried filters), and a way back when in this tab. */
export function linkUrl(link: WidgetLink, value: ParamValue, params: ParamState, from?: { href: string; title: string }): string {
  const pass: ParamState = {};
  for (const n of link.carry ?? []) if (n !== link.parameter && params[n]?.length) pass[n] = params[n];
  pass[link.parameter] = [value];
  let hash = writeUrlParams('', pass, {}).replace(/^#/, '');
  if (from && (link.open ?? 'same') === 'same') {
    const b = new URLSearchParams();
    b.set(BACK, from.href);
    b.set(BACK_TITLE, from.title);
    hash = `${hash}${hash ? '&' : ''}${b.toString()}`;
  }
  return dashboardUrl(link.path, hash);
}

/** The way back named in this dashboard's address, if it leads to a page on this server. */
export function backLink(hash: string, origin: string = window.location.origin): { href: string; title: string } | null {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  const href = hs.get(BACK);
  if (!href) return null;
  try {
    const u = new URL(href);
    if (u.origin !== origin || !/^https?:$/.test(u.protocol)) return null;
  } catch {
    return null;
  }
  return { href, title: (hs.get(BACK_TITLE) || 'the previous dashboard').slice(0, 120) };
}

/**
 * Goes to another dashboard in this tab. Two dashboards can share a page and differ only in the hash (the dev page),
 * which the browser treats as the same document: reload then, so the app reads the new address.
 */
export function go(url: string, loc: Pick<Location, 'pathname' | 'search' | 'assign' | 'reload'> = window.location): void {
  const u = new URL(url, window.location.href);
  const samePage = u.pathname === loc.pathname && u.search === loc.search;
  loc.assign(url);
  if (samePage) loc.reload();
}

/** A file's name without its folder and extension, for menus. */
export const fileTitle = (path: string) => path.split('/').pop()!.replace(/\.[^.]+$/, '');

/** The click menu's entry for a link. */
export const linkLabel = (link: WidgetLink, caption: string) => `Open ${fileTitle(link.path)} for ${caption}`;
