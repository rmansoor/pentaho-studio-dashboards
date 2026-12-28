/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { analysisExec } from '@studio/common/analyzer/exec';
import { CONTEXT, olapApi } from '@studio/common/lib/api';
import { exists, pathId, saveFile } from '@studio/common/lib/repo';
import { createPrptReport, quickReportsArePrpt, readWidgetFile } from './prptReports';
import { reportExec } from '@studio/common/report/reportModel';
import type { AnalysisSpec, InlineQuery, ReportSpec } from '@studio/common/lib/types';
import { inlineOk } from './inline';
import { buildersTexts as t } from '../i18n/builders';

/**
 * Moving a widget between the dashboard and a file (CWBA-301). "Save as file" writes the inline definition as an
 * .xview or .xtable that other dashboards can share; "Make a copy here" copies a file's definition into the dashboard
 * so it can be changed for this dashboard only. The file itself is never changed by a copy.
 */

export const extOf = (q: InlineQuery, prpt = false) => (q.kind === 'report' ? (prpt ? 'prpt' : 'xtable') : 'xview');
/** Whether an inline widget can be saved as a file: tables (.xtable, or .prpt, CWBA-706) and cube charts (.xview). */
export const savable = (q: InlineQuery) => q.kind !== 'chart';

/** Whether this user may write in the folder: the server answers (the repository's own permissions). */
export async function canWrite(folder: string): Promise<boolean> {
  const res = await fetch(`${CONTEXT}/api/repo/files/${pathId(folder || '/')}/canAccess?permissions=1`, { credentials: 'same-origin' });
  return res.ok && (await res.text()).trim() === 'true';
}

export interface SaveDeps {
  canWrite: (folder: string) => Promise<boolean>;
  exists: (path: string) => Promise<boolean>;
  write: (path: string, content: string) => Promise<void>;
  cube: (catalog: string, cube: string) => ReturnType<typeof olapApi.cube>;
  /** Whether Quick reports are .prpt files on this server (CWBA-706): then a table is saved as a .prpt. */
  quickPrpt: () => Promise<boolean>;
  createPrpt: (path: string, spec: ReportSpec) => Promise<string>;
}
const realDeps: SaveDeps = { canWrite, exists, write: saveFile, cube: olapApi.cube, quickPrpt: () => quickReportsArePrpt(), createPrpt: (p, s) => createPrptReport(p, s) };

/** Saves an inline definition as a new file, with what the server needs to run it (schedules, PDF). Never overwrites. */
export async function saveInlineAs(q: InlineQuery, path: string, title: string, deps: SaveDeps = realDeps): Promise<string> {
  if (q.kind === 'chart') throw new Error(t('errors.chartNoFile'));
  const ext = extOf(q, q.kind === 'report' && (await deps.quickPrpt()));
  const file = path.toLowerCase().endsWith(`.${ext}`) ? path : `${path.replace(/\.[a-z0-9]+$/i, '')}.${ext}`;
  const folder = file.slice(0, file.lastIndexOf('/')) || '/';
  if (!(await deps.canWrite(folder))) throw new Error(t('errors.cantWrite'));
  if (await deps.exists(file)) throw new Error(t('errors.exists', { name: file.split('/').pop() }));
  if (ext === 'prpt') return deps.createPrpt(file, { ...(q.spec as ReportSpec), title });
  let content: AnalysisSpec | ReportSpec;
  if (q.kind === 'report') {
    const spec = { ...q.spec, title };
    content = { ...spec, exec: reportExec(spec) };
  } else {
    const spec = { ...(q.spec as AnalysisSpec), title };
    content = { ...spec, exec: analysisExec(spec, await deps.cube(spec.catalog, spec.cube)) };
  }
  await deps.write(file, JSON.stringify(content, null, 2));
  return file;
}

/**
 * Why a saved file can't be copied into the dashboard, or null when it can: dashboard tables read a model (no SQL or
 * OLAP query of their own) and have no calculated columns or crosstab yet, as the server requires (CWBA-300).
 */
export function copyProblem(kind: 'analysis' | 'report', spec: unknown): string | null {
  const q = { kind, spec };
  if (kind === 'report') {
    const r = spec as Partial<ReportSpec> | null;
    if (r?.source) return t('errors.ownQuery');
    if (r?.columns?.some((c) => c.calc)) return t('errors.calculated');
    if (r?.options?.layout === 'crosstab') return t('errors.crosstab');
  }
  return inlineOk(q) ? null : t('errors.notTableOrChart');
}

/** The file's definition, copied into the dashboard (without the file's server snapshot, which the copy doesn't use). */
export async function copyHere(path: string, kind: 'analysis' | 'report', read: (p: string) => Promise<unknown> = readWidgetFile): Promise<InlineQuery> {
  const spec = (await read(path)) as Record<string, unknown>;
  const problem = copyProblem(kind, spec);
  if (problem) throw new Error(problem);
  const { exec: _exec, ...rest } = spec;
  return { kind, spec: rest } as unknown as InlineQuery;
}

