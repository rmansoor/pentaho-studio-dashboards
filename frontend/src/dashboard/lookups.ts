/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { ApiError, metaApi, olapApi } from '@studio/common/lib/api';
import { mdxString } from '@studio/common/lib/mdx';
import type { OlapMember } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';
import { previewState } from './preview';

/**
 * Member and value lists, and detail rows, for a preview as role (CWBA-164). The plugins' own list endpoints
 * (olap/members, meta/values, olap/drillthrough) run as the signed-in user, so during a preview the lists are asked
 * as ordinary widget queries instead: an MDX set or a distinct report-model query through the batch endpoint, which
 * runs them as the role. What can't be asked that way (detail rows) is refused with "not available in preview"
 * rather than shown as the administrator sees it.
 */

/** A level's unique name: bracketed segments joined by dots, `]]` escaping a bracket. */
const LEVEL = /^\[(?:[^\]]|\]\])+\](?:\.\[(?:[^\]]|\]\])+\])+$/;

const bracket = (name: string) => `[${name.replace(/]/g, ']]')}]`;

export const notInPreview = () => new ApiError(501, t('preview.unavailable'));

/** The MDX listing a level's members as the role sees them, optionally filtered by caption, at most `limit`. */
export function membersMdx(cube: string, level: string, search: string | undefined, limit: number): string {
  if (!LEVEL.test(level)) throw new ApiError(400, `Not a level: ${level}`);
  let rows = `{${level}.Members}`;
  if (search) rows = `Filter(${rows}, InStr(LCase(${level}.Hierarchy.CurrentMember.Caption), ${mdxString(search.toLowerCase())}) > 0)`;
  return `SELECT {[Measures].DefaultMember} ON COLUMNS, Head(${rows}, ${Math.max(1, Math.floor(limit))}) ON ROWS FROM ${bracket(cube)}`;
}

/** A level's members: as the user, or in a preview as the role. */
export async function levelMembers(
  catalog: string,
  cube: string,
  level: string,
  search?: string,
  limit = 1000,
  signal?: AbortSignal,
): Promise<{ members: OlapMember[]; truncated: boolean }> {
  if (!previewState()) return olapApi.members(catalog, cube, level, search, limit);
  const rows = (await olapApi.query(catalog, membersMdx(cube, level, search, limit + 1), signal)).rows;
  return { members: rows.slice(0, limit).map((r) => r[0]), truncated: rows.length > limit };
}

/** The distinct-values query of one model column, optionally filtered by a contained text. */
export function valuesQuery(domain: string, model: string, column: string, search: string | undefined, limit: number) {
  return {
    domain,
    model,
    distinct: true,
    limit,
    columns: [{ column, aggregation: 'NONE' }],
    filters: search ? [{ column, op: 'CONTAINS', values: [search], combine: 'AND' }] : [],
    sorts: [{ column, aggregation: 'NONE', dir: 'ASC' }],
  };
}

/** A model column's values in a preview, as the role sees them. */
export async function previewColumnValues(domain: string, model: string, column: string, search: string | undefined, limit: number, signal?: AbortSignal) {
  const rows = (await metaApi.query(valuesQuery(domain, model, column, search, limit + 1), signal)).rows.filter((r) => r[0] !== null && r[0] !== undefined);
  return { values: rows.slice(0, limit).map((r) => r[0] as string | number), truncated: rows.length > limit };
}

/** A cell's detail rows; refused in a preview (the endpoint would list them as the administrator). */
export function drillThrough(...args: Parameters<typeof olapApi.drillThrough>): ReturnType<typeof olapApi.drillThrough> {
  if (previewState()) return Promise.reject(notInPreview());
  return olapApi.drillThrough(...args);
}
