/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { getJson, metaApi, olapApi, pluginApi } from '@studio/common/lib/api';
import type { ParamValue, PromptSource } from '@studio/common/lib/types';
import { narrowedMembersMdx, sameValue, type Narrowing } from './cascade';
import { levelMembers, previewColumnValues } from './lookups';
import { previewState } from './preview';

/** Values fetched for a filter at a time; more than this and the list asks the user to search. */
export const PAGE = 500;
/** Choices drawn at once in list, button and check-box controls. */
export const SHOWN = 200;

export interface ValuePage {
  values: ParamValue[];
  /** More values exist than were returned (search to find the rest). */
  truncated: boolean;
}

const q = (o: Record<string, string | number | undefined>) =>
  Object.entries(o)
    .filter(([, v]) => v !== undefined && v !== '')
    .map(([k, v]) => `${k}=${encodeURIComponent(String(v))}`)
    .join('&');

/**
 * A filter's values: from the cube level or model column, narrowed by the parameters it depends on (cascade.ts) and
 * by a search text (case-insensitive "contains", done on the server), at most `limit` of them.
 */
export async function fetchPromptValues(src: PromptSource, narrowing: Narrowing, search: string, limit = PAGE, signal?: AbortSignal): Promise<ValuePage> {
  const needle = search.trim();
  if (src.type === 'static') {
    const all = src.values.filter((v) => !needle || v.toLowerCase().includes(needle.toLowerCase()));
    return { values: all.map((v) => ({ u: v, c: v })), truncated: false };
  }
  if (src.type === 'olap') {
    if (narrowing.kind === 'olap') {
      const mdx = narrowedMembersMdx(src.cube, src.level, src.hierarchy, narrowing.parents, needle ? { search: needle, hierarchy: src.hierarchy } : undefined, limit + 1);
      const rows = (await olapApi.query(src.catalog, mdx, signal)).rows;
      return { values: rows.slice(0, limit).map((r) => ({ u: r[0].u, c: r[0].c })), truncated: rows.length > limit };
    }
    const r = await levelMembers(src.catalog, src.cube, src.level, needle || undefined, limit, signal);
    return { values: r.members.map((m) => ({ u: m.u, c: m.c })), truncated: r.truncated };
  }
  if (narrowing.kind === 'meta') {
    // Narrowed: a distinct query with IN filters on the parent columns (meta/query, on Studio Reporting's main), plus
    // the search as CONTAINS; one extra row tells whether there are more. (meta/values only takes `where` from
    // Studio Reporting CWBA-103 on, so it isn't relied on.)
    const body = {
      domain: src.domain,
      model: src.model,
      distinct: true,
      limit: limit + 1,
      columns: [{ column: src.column, aggregation: 'NONE' }],
      filters: [
        ...narrowing.filters.map((f) => ({ column: f.column, op: 'IN', values: f.values, combine: 'AND' })),
        ...(needle ? [{ column: src.column, op: 'CONTAINS', values: [needle], combine: 'AND' }] : []),
      ],
      sorts: [{ column: src.column, aggregation: 'NONE', dir: 'ASC' }],
    };
    const rows = (await metaApi.query(body, signal)).rows.filter((r) => r[0] !== null && r[0] !== undefined);
    return { values: rows.slice(0, limit).map((r) => ({ u: String(r[0]), c: String(r[0]) })), truncated: rows.length > limit };
  }
  // in a preview as role (CWBA-164) the list is a query run as the role, not the values endpoint (run as you)
  if (previewState()) {
    const r = await previewColumnValues(src.domain, src.model, src.column, needle || undefined, limit, signal);
    return { values: r.values.map((v) => ({ u: String(v), c: String(v) })), truncated: r.truncated };
  }
  // not narrowed: the values endpoint searches on the server (meta/values?search=, on Studio Reporting's main)
  const r = await getJson<{ values: (string | number)[]; truncated: boolean }>(
    `${pluginApi('report')}/meta/values?${q({ domain: src.domain, model: src.model, column: src.column, search: needle || undefined, limit })}`,
  );
  return { values: r.values.filter((v) => v !== null && v !== undefined).map((v) => ({ u: String(v), c: String(v) })), truncated: r.truncated };
}

/**
 * What a list control draws: the chosen values first (so they can always be cleared, even when a search or the
 * page limit hides them), then the results, at most SHOWN.
 */
export function visibleChoices(results: ParamValue[], selected: ParamValue[], shown = SHOWN): { items: ParamValue[]; hidden: number } {
  const picked = selected.filter((s) => !results.some((r) => sameValue(r, s)));
  const items = [...picked, ...results];
  return { items: items.slice(0, Math.max(shown, picked.length)), hidden: Math.max(0, items.length - Math.max(shown, picked.length)) };
}
