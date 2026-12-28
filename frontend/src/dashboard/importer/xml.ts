/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { dashboardTexts as t } from '../../i18n/dashboard';

/** Small namespace-agnostic DOM helpers for the Dashboard Designer and Analyzer XML formats (CWBA-144). */

export function parseXml(text: string): Document {
  const doc = new DOMParser().parseFromString(text, 'application/xml');
  const err = doc.getElementsByTagName('parsererror')[0];
  if (err) throw new Error(t('importer.badXml', { error: (err.textContent ?? '').trim().split('\n')[0] }));
  return doc;
}

/** Direct children named `name`, whatever their namespace. */
export const kids = (el: Element | null | undefined, name?: string): Element[] =>
  el ? Array.from(el.children).filter((c) => !name || c.localName === name) : [];

/** The first child named `name`. */
export const kid = (el: Element | null | undefined, name: string): Element | undefined => kids(el, name)[0];

/** Text of the first child named `name` ('' when missing). */
export const text = (el: Element | null | undefined, name: string): string => kid(el, name)?.textContent?.trim() ?? '';

/** Every descendant named `name`. */
export const all = (el: Element | Document | null | undefined, name: string): Element[] =>
  el ? Array.from(el.getElementsByTagNameNS('*', name)) : [];

/** An attribute in any namespace (Dashboard Designer writes pho:title). */
export function attr(el: Element, name: string): string | null {
  if (el.hasAttribute(name)) return el.getAttribute(name);
  for (const a of Array.from(el.attributes)) if (a.localName === name) return a.value;
  return null;
}

/** [Markets].[Territory] → { hierarchy: [Markets], caption: Territory }. */
export function splitLevel(level: string): { hierarchy: string; caption: string } {
  const parts = level.match(/\[(?:[^\]]|\]\])*\]/g) ?? [level];
  return { hierarchy: parts[0], caption: (parts[parts.length - 1] ?? level).slice(1, -1).replace(/\]\]/g, ']') };
}
