/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { studioUrl } from '@studio/common/lib/route';
import type { ParamValue, WidgetLink } from '@studio/common/lib/types';
import type { ParamState } from './params';
import { isMemberName } from './cascade';
import { writeUrlParams } from './urlState';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Linked dashboards (CWBA-155): a click on a member or a row opens another dashboard with the clicked value as one
 * of its filters, plus any of this dashboard's filters the link carries. Opened in this tab, the target gets a link
 * back to this dashboard as it was (filters included).
 *
 * The target can also be a Studio report (.xtable, CWBA-201): the value sets one of its prompts, named by the
 * prompt's id, and carried filters set the prompts named like them. Reports read plain values (studio-reporting
 * promptUrl.ts), so member names become their key or caption and typed values lose their d:/n: prefix.
 */

const BACK = 'back';
const BACK_TITLE = 'backTitle';

/** Whether a link opens a Studio report rather than a dashboard. */
export const isReport = (path: string) => /\.xtable$/i.test(path);

/**
 * Whether a link opens a Studio analysis (.xview, CWBA-202): the value sets one of its prompts, named by the prompt's
 * filter id (carried filters set the prompts whose label makes the same name). Analyses read member unique names in
 * the dashboards' own form, and ignore, with a note, anything that isn't a member of the prompt's hierarchy.
 */
export const isAnalysis = (path: string) => /\.xview$/i.test(path);

/** A dashboard's or report's address with a hash: its view perspective, or the dev page's own form when run there. */
export function dashboardUrl(path: string, hash: string, here: Pick<Location, 'origin' | 'pathname'> = window.location): string {
  const extra = hash.replace(/^#/, '');
  // an analysis always opens in its own app (the dev page only runs dashboards)
  if (isAnalysis(path)) return `${here.origin}${studioUrl('analysis', path, 'view')}${extra ? `#${extra}` : ''}`;
  if (/\/api\/repos\//.test(here.pathname)) return `${here.origin}${studioUrl(isReport(path) ? 'report' : 'dashboard', path, 'view')}${extra ? `#${extra}` : ''}`;
  return `${here.origin}${here.pathname}#type=${isReport(path) ? 'report' : 'dashboard'}&mode=view&path=${encodeURIComponent(path)}${extra ? `&${extra}` : ''}`;
}

/** The plain value a report prompt takes for a dashboard value; null when it has none (a relative period). */
export function reportValue(v: ParamValue): string | null {
  if (v.key !== undefined) return v.key;
  if (isMemberName(v.u)) return v.c;
  if (v.u.startsWith('rel:')) return null;
  if (/^[dn]:/.test(v.u)) return v.u.slice(2);
  return v.u;
}

/** Report prompt values as a hash: "f.<prompt>=<value>", repeated for several. */
function reportHash(pass: ParamState): string {
  const hs = new URLSearchParams();
  for (const [name, vals] of Object.entries(pass)) {
    const plain = vals.map(reportValue).filter((x): x is string => x !== null);
    for (const v of plain) hs.append(`f.${name}`, v);
  }
  return hs.toString().replace(/%3A/gi, ':');
}

/** Where a click opens: the target with the clicked value (and carried filters), and a way back when in this tab. */
export function linkUrl(link: WidgetLink, value: ParamValue, params: ParamState, from?: { href: string; title: string }): string {
  const pass: ParamState = {};
  for (const n of link.carry ?? []) if (n !== link.parameter && params[n]?.length) pass[n] = params[n];
  pass[link.parameter] = [value];
  let hash = isReport(link.path) ? reportHash(pass) : writeUrlParams('', pass, {}).replace(/^#/, '');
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
  return { href, title: (hs.get(BACK_TITLE) || t('back.previous')).slice(0, 120) };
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
export const linkLabel = (link: WidgetLink, caption: string) => t('links.open', { file: fileTitle(link.path), value: caption });
