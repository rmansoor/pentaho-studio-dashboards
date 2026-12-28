/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { ParamValue } from '@studio/common/lib/types';
import { isMemberName } from './cascade';
import { OPEN_DATE, dateValue, numberValue, parseRelative, relativeValue } from './dates';
import type { ParamState } from './params';

/**
 * Filter selections in the address bar, so a filtered view can be bookmarked, shared, or opened from an email.
 * They live in the hash as `f.<parameter>=<value>` (repeated for several values) beside any other hash keys:
 *   …/xboard.view#f.territory=[Markets].[EMEA]&f.when=d:2004-01-01&f.when=d:2004-12-31
 * A value is its unique name; member names that aren't well formed are dropped when read (they would reach MDX). The caption follows after "||" only when it can't be worked out from the unique
 * name (member names use their last [segment]; dates, periods and numbers rebuild their own text).
 * "f.<parameter>=" with no value means "All" (overrides a non-empty default).
 */
export const PREFIX = 'f.';

const lastSegment = (u: string) => /\[((?:[^\]]|\]\])*)\]$/.exec(u)?.[1].replace(/]]/g, ']');

const KEY = '||k:';

export function encodeValue(v: ParamValue): string {
  // a member's key rides along (CWBA-141), so a shared link still filters a report column bound by key
  if (v.key !== undefined) return `${v.u}||${v.c}${KEY}${v.key}`;
  if (v.u.startsWith('d:') || v.u.startsWith('n:') || v.u.startsWith('rel:') || v.u === v.c || lastSegment(v.u) === v.c) return v.u;
  return `${v.u}||${v.c}`;
}

function decodeValue(raw: string): ParamValue | null {
  if (!raw) return null;
  const ki = raw.lastIndexOf(KEY);
  const key = ki >= 0 ? raw.slice(ki + KEY.length) : undefined;
  const s = ki >= 0 ? raw.slice(0, ki) : raw;
  const v = decodePlain(s);
  return v && key !== undefined && isMemberName(v.u) ? { ...v, key } : v;
}

function decodePlain(s: string): ParamValue | null {
  if (!s) return null;
  const i = s.lastIndexOf('||');
  const u = i >= 0 ? s.slice(0, i) : s;
  const c = i >= 0 ? s.slice(i + 2) : null;
  if (u === 'd:') return OPEN_DATE;
  if (u.startsWith('d:')) return /^d:\d{4}-\d{2}-\d{2}$/.test(u) ? dateValue(u.slice(2)) : null;
  if (u.startsWith('n:')) return Number.isFinite(Number(u.slice(2))) && u.length > 2 ? numberValue(Number(u.slice(2))) : null;
  if (u.startsWith('rel:')) {
    const r = parseRelative({ u, c: '' });
    return r ? relativeValue(r.count, r.unit, r.includeCurrent) : null;
  }
  // A shared link is untrusted: a bracketed value must be a well-formed member name, since member names are
  // written into MDX. Plain values (report values) only ever reach queries as escaped strings.
  if (u.startsWith('[') && !isMemberName(u)) return null;
  return { u, c: c ?? lastSegment(u) ?? u };
}

/** The selections named in the hash, for parameters the dashboard has. Parameters not mentioned are absent. */
export function readUrlParams(hash: string, known: string[]): ParamState {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  const out: ParamState = {};
  for (const [k, v] of hs) {
    if (!k.startsWith(PREFIX)) continue;
    const name = k.slice(PREFIX.length);
    if (!known.includes(name)) continue;
    const list = (out[name] ??= []);
    const val = decodeValue(v);
    if (val) list.push(val);
  }
  return out;
}

const same = (a: ParamValue[] | undefined, b: ParamValue[] | undefined) =>
  (a ?? []).length === (b ?? []).length && (a ?? []).every((v, i) => v.u === b![i].u);

/**
 * The hash for the current selections: other keys stay as they are; a parameter is written only when it differs
 * from its default, so an untouched dashboard keeps a clean address.
 */
export function writeUrlParams(hash: string, params: ParamState, defaults: ParamState): string {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  for (const k of [...hs.keys()]) if (k.startsWith(PREFIX)) hs.delete(k);
  for (const [name, vals] of Object.entries(params)) {
    if (same(vals, defaults[name])) continue;
    if (!vals.length) hs.append(PREFIX + name, '');
    else for (const v of vals) hs.append(PREFIX + name, encodeValue(v));
  }
  const s = hs.toString().replace(/%5B/gi, '[').replace(/%5D/gi, ']').replace(/%3A/gi, ':').replace(/%7C/gi, '|');
  return s ? `#${s}` : '';
}
