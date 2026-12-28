/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { InlineQuery } from '@studio/common/lib/types';

const strings = (o: Record<string, unknown>, ...keys: string[]) => keys.every((k) => typeof o[k] === 'string' && (o[k] as string).length > 0);
const arrays = (o: Record<string, unknown>, ...keys: string[]) => keys.every((k) => Array.isArray(o[k]));

/**
 * Whether a stored inline query has the shape of an analysis or report spec. A dashboard file is anyone's to edit,
 * so a malformed one is dropped on load rather than sent anywhere; the endpoints that run it check it again.
 */
export function inlineOk(q: unknown): q is InlineQuery {
  if (!q || typeof q !== 'object') return false;
  const { kind, spec } = q as { kind?: unknown; spec?: unknown };
  if (!spec || typeof spec !== 'object') return false;
  const sp = spec as Record<string, unknown>;
  if (kind === 'analysis') return sp.kind === 'analysis' && strings(sp, 'catalog', 'cube') && arrays(sp, 'rows', 'columns', 'measures', 'filters');
  if (kind === 'report') return sp.kind === 'report' && strings(sp, 'domain', 'model') && arrays(sp, 'columns', 'groups', 'filters') && !sp.source;
  if (kind === 'chart') {
    const src = sp.source as Record<string, unknown> | undefined;
    return sp.kind === 'modelChart' && !!src && typeof src === 'object' && strings(src, 'domain', 'model') && arrays(sp, 'dimensions', 'measures', 'filters')
      && (sp.measures as unknown[]).length > 0 && (sp.measures as unknown[]).length <= 10 && (sp.dimensions as unknown[]).length <= 3;
  }
  return false;
}

// ---------- formats kept in a table (CWBA-307) ----------

const HEX = /^#[0-9a-fA-F]{6}$/;
const CATEGORIES = ['default', 'number', 'currency', 'percent'];
const SCALE_UNITS = ['none', 'K', 'M', 'B'];
const DATES = ['iso', 'short', 'long'];
const RULE_KINDS = ['value', 'rank', 'scale', 'icons', 'bar'];
const OPS = ['GT', 'GTE', 'LT', 'LTE', 'EQ', 'NEQ', 'BETWEEN'];
const num = (v: unknown) => typeof v === 'number' && Number.isFinite(v);
const color = (v: unknown) => v === undefined || (typeof v === 'string' && HEX.test(v));

/** A number or date format as the table shows it, or undefined when it isn't one (then the column shows as is). */
function cleanFormat(f: unknown): Record<string, unknown> | undefined {
  if (!f || typeof f !== 'object') return undefined;
  const o = f as Record<string, unknown>;
  if (!CATEGORIES.includes(o.category as string) || !num(o.decimals) || (o.decimals as number) < 0 || (o.decimals as number) > 10 || !Number.isInteger(o.decimals)) return undefined;
  if (o.scale !== undefined && !SCALE_UNITS.includes(o.scale as string)) return undefined;
  if (o.date !== undefined && !DATES.includes(o.date as string)) return undefined;
  if (o.currencySymbol !== undefined && (typeof o.currencySymbol !== 'string' || o.currencySymbol.length > 5 || /[<>"']/.test(o.currencySymbol))) return undefined;
  return { category: o.category, decimals: o.decimals, ...(o.scale !== undefined ? { scale: o.scale } : {}), ...(o.date !== undefined ? { date: o.date } : {}), ...(o.currencySymbol !== undefined ? { currencySymbol: o.currencySymbol } : {}) };
}

/** A conditional rule as the table applies it, or null when any part isn't (colours must be #rrggbb). */
function cleanRule(r: unknown): Record<string, unknown> | null {
  if (!r || typeof r !== 'object') return null;
  const o = r as Record<string, unknown>;
  if (typeof o.id !== 'string' || !RULE_KINDS.includes(o.kind as string)) return null;
  const out: Record<string, unknown> = { id: o.id.slice(0, 40), kind: o.kind };
  if (o.kind === 'value') {
    if (!OPS.includes(o.op as string) || !Array.isArray(o.values) || !o.values.length || o.values.length > 2 || !o.values.every(num)) return null;
    out.op = o.op;
    out.values = o.values;
  }
  if (o.kind === 'rank') {
    const rk = o.rank as Record<string, unknown> | undefined;
    if (!rk || !['top', 'bottom'].includes(rk.dir as string) || !num(rk.n) || (rk.n as number) < 1 || (rk.n as number) > 1000 || typeof rk.percent !== 'boolean') return null;
    out.rank = { dir: rk.dir, n: rk.n, percent: rk.percent };
  }
  if (o.kind === 'value' || o.kind === 'rank') {
    const st = (o.style ?? {}) as Record<string, unknown>;
    if (!color(st.color) || !color(st.background)) return null;
    out.style = { ...(st.color ? { color: st.color } : {}), ...(st.background ? { background: st.background } : {}), ...(st.bold === true ? { bold: true } : {}), ...(st.italic === true ? { italic: true } : {}) };
  }
  if (o.kind === 'scale') {
    const sc = o.scale as Record<string, unknown> | undefined;
    if (sc && (!HEX.test(sc.low as string) || !HEX.test(sc.high as string))) return null;
    if (sc) out.scale = { low: sc.low, high: sc.high };
  }
  if (o.kind === 'bar') {
    const b = o.bar as Record<string, unknown> | undefined;
    if (b && !HEX.test(b.color as string)) return null;
    if (b) out.bar = { color: b.color };
  }
  if (o.kind === 'icons') out.icons = 'arrows';
  return out;
}

/**
 * A stored table's formats, kept only as far as they're valid (CWBA-307): a bad number format is dropped, a bad rule is
 * dropped, at most ten rules a column. The rules only colour the rows the table returned; nothing here is queried.
 */
export function cleanFormats<T extends { columns: unknown[] }>(spec: T): T {
  return {
    ...spec,
    columns: spec.columns.map((c) => {
      if (!c || typeof c !== 'object') return c;
      const col = { ...(c as Record<string, unknown>) };
      if ('format' in col) {
        const f = cleanFormat(col.format);
        if (f) col.format = f;
        else delete col.format;
      }
      if ('rules' in col) {
        const rules = Array.isArray(col.rules) ? col.rules.map(cleanRule).filter((x): x is Record<string, unknown> => !!x).slice(0, 10) : [];
        if (rules.length) col.rules = rules;
        else delete col.rules;
      }
      if ('style' in col) {
        // a cell style keeps its known parts; colours only as #rrggbb, sizes only as numbers in range
        const st = (col.style ?? {}) as Record<string, unknown>;
        const kept: Record<string, unknown> = {};
        if (st.bold === true) kept.bold = true;
        if (st.italic === true) kept.italic = true;
        if (['left', 'center', 'right'].includes(st.align as string)) kept.align = st.align;
        if (typeof st.color === 'string' && HEX.test(st.color)) kept.color = st.color;
        if (typeof st.background === 'string' && HEX.test(st.background)) kept.background = st.background;
        if (num(st.fontSize) && (st.fontSize as number) >= 6 && (st.fontSize as number) <= 48) kept.fontSize = st.fontSize;
        if (Object.keys(kept).length) col.style = kept;
        else delete col.style;
      }
      if ('sparkline' in col) {
        // a small chart in total rows (CWBA-793): a line or bars, grouped by a field name
        const sp = (col.sparkline ?? {}) as Record<string, unknown>;
        if (sp.type === 'line' || sp.type === 'bar') col.sparkline = { type: sp.type, ...(typeof sp.by === 'string' && /^[\w.$-]{1,128}$/.test(sp.by) ? { by: sp.by } : {}) };
        else delete col.sparkline;
      }
      return col;
    }),
  };
}
