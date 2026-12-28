/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { ApiError, getJson, pluginApi, postJson, send } from '@studio/common/lib/api';

/**
 * Administrators' load-time queries (CWBA-189): named SQL on a database connection, kept on the server
 * (an administrator's settings file on the server's file system), that a dashboard names by id. Everyone can list and run them; only administrators see the
 * SQL, change the list, or test unsaved SQL.
 */
export interface LoadQuery {
  id: string;
  name: string;
  connection: string;
  /** Only for administrators. */
  sql?: string;
}

export interface LoadQueryList {
  admin: boolean;
  queries: LoadQuery[];
}

const base = () => `${pluginApi('dashboard')}/load-queries`;

export const loadQueriesApi = {
  list: () => getJson<LoadQueryList>(base()),
  async save(queries: LoadQuery[]): Promise<LoadQueryList> {
    const res = await send('PUT', base(), { body: JSON.stringify({ queries }), headers: { 'Content-Type': 'application/json', Accept: 'application/json' } });
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(res.status, (json as { error?: string }).error ?? `${res.status} ${res.statusText}`);
    return json as LoadQueryList;
  },
  /** Runs unsaved SQL (administrators): the load time it reads, as the server's local "yyyy-MM-ddTHH:mm:ss". */
  test: (connection: string, sql: string) => postJson<{ loadedAt: string | null }>(`${base()}/test`, { connection, sql }),
  run: (id: string, signal?: AbortSignal) => postJson<{ loadedAt: string | null }>(`${base()}/${encodeURIComponent(id)}/run`, {}, signal),
};

/** A new query id from its name: lower case, letters, digits and dashes, unique in the list. */
export function queryId(name: string, taken: string[]): string {
  const stem = name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 32) || 'query';
  const lower = new Set(taken.map((t) => t.toLowerCase()));
  let id = stem;
  for (let n = 2; lower.has(id); n++) id = `${stem}-${n}`;
  return id;
}
