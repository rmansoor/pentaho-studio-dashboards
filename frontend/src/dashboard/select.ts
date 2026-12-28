/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { OlapMember, ParamValue } from '@studio/common/lib/types';
import { sameValue } from './cascade';
import { addPeriods, dateValue, iso, levelUnit, resolveValues } from './dates';
import { memberValue } from './params';

/**
 * Selecting several values on a chart (CWBA-145): brushing a range, a rectangle or a lasso, or shift-clicking
 * points one by one. What a selection publishes to the widget's link parameter is worked out here.
 */

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const MONTHS_LONG = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const TOKENS: [string, string][] = [
  ['yyyy', '(\\d{4})'],
  ['MMMM', `(${MONTHS_LONG.join('|')})`],
  ['MMM', `(${MONTHS.join('|')})`],
  ['yy', '(\\d{2})'],
  ['MM', '(\\d{2})'],
  ['dd', '(\\d{2})'],
  ['q', '([1-4])'],
  ['M', '(\\d{1,2})'],
  ['d', '(\\d{1,2})'],
];
const escape = (s: string) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** A time level's AnalyzerDateFormat as a pattern that reads member names back, and the token each group holds. */
function patternOf(dateFormat: string): { re: RegExp; tokens: string[] } {
  let src = '';
  const tokens: string[] = [];
  for (let i = 0; i < dateFormat.length; ) {
    if (dateFormat[i] === "'") {
      const j = dateFormat.indexOf("'", i + 1);
      src += escape(j < 0 ? dateFormat.slice(i + 1) : dateFormat.slice(i + 1, j));
      i = j < 0 ? dateFormat.length : j + 1;
      continue;
    }
    const tok = TOKENS.find(([t]) => dateFormat.startsWith(t, i));
    if (tok) {
      src += tok[1];
      tokens.push(tok[0]);
      i += tok[0].length;
    } else src += escape(dateFormat[i++]);
  }
  return { re: new RegExp(`^${src}$`), tokens };
}

/**
 * The dates a time member covers, read from its name with its level's date format (the reverse of how date filters
 * name members): [Time].[2004].[QTR2] with [yyyy].['QTR'q] covers 2004-04-01 to 2004-06-30. Null when the name
 * doesn't follow the format.
 */
export function memberPeriod(m: Pick<OlapMember, 'u' | 'h'>, dateFormat: string): { from: string; to: string } | null {
  const unit = levelUnit(dateFormat);
  if (!unit || unit === 'week' || !m.u.startsWith(`${m.h}.`)) return null;
  const { re, tokens } = patternOf(dateFormat);
  const hit = re.exec(m.u.slice(m.h.length + 1));
  if (!hit) return null;
  let year: number | null = null;
  let month = 0;
  let day = 1;
  tokens.forEach((t, i) => {
    const v = hit[i + 1];
    if (t === 'yyyy') year = Number(v);
    else if (t === 'yy') year = 2000 + Number(v);
    else if (t === 'q') month = (Number(v) - 1) * 3;
    else if (t === 'MMMM') month = MONTHS_LONG.indexOf(v);
    else if (t === 'MMM') month = MONTHS.indexOf(v);
    else if (t === 'MM' || t === 'M') month = Number(v) - 1;
    else if (t === 'dd' || t === 'd') day = Number(v);
  });
  if (year === null || month < 0 || month > 11) return null;
  const start = new Date(year, month, day, 12);
  return { from: iso(start), to: iso(addPeriods(addPeriods(start, unit, 1), 'day', -1)) };
}

/** A selected chart point: the member it stands for. */
export type Selected = Pick<OlapMember, 'u' | 'c' | 'l' | 'h' | 'key'>;

/**
 * Most members one selection may hold: every one goes into the other widgets' queries, so a lasso over thousands of
 * points would build queries too big to run. A run of periods is exempt: it becomes a two-value date range.
 */
export const MAX_SELECTED = 200;

/**
 * What a brushed selection publishes. A run of consecutive periods of one time level becomes a date range, so it
 * filters reports by their date columns and cube widgets by whichever time level they're bound to; anything else
 * becomes the list of members. An empty selection clears the filter. Null when it holds more than MAX_SELECTED
 * members.
 */
export function selectionValue(members: Selected[], dateFormatOf: (level: string) => string | undefined): ParamValue[] | null {
  if (!members.length) return [];
  const level = members[0].l;
  const fmt = members.every((m) => m.l === level) ? dateFormatOf(level) : undefined;
  if (fmt) {
    const periods = members.map((m) => memberPeriod(m, fmt));
    if (periods.every((p): p is { from: string; to: string } => !!p)) {
      const sorted = [...periods].sort((a, b) => a.from.localeCompare(b.from));
      const consecutive = sorted.every((p, i) => i === 0 || p.from === iso(addPeriods(new Date(`${sorted[i - 1].to}T12:00:00`), 'day', 1)));
      if (consecutive) return [dateValue(sorted[0].from), dateValue(sorted[sorted.length - 1].to)];
    }
  }
  return members.length > MAX_SELECTED ? null : members.map(memberValue);
}

/**
 * A shift-clicked value: added to the members already selected, or taken out if it's one of them. A date range or a
 * number is replaced, since a single value can't be added to it.
 */
export function toggleValue(current: ParamValue[], v: ParamValue): ParamValue[] {
  if (resolveValues(current)) return [v];
  if (current.some((c) => sameValue(c, v))) return current.filter((c) => !sameValue(c, v));
  return current.length >= MAX_SELECTED ? current : [...current, v];
}
