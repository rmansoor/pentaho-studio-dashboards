/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { CONTEXT, postJson } from '@studio/common/lib/api';
import { readJsonFile } from '@studio/common/lib/repo';
import type { ReportSpec } from '@studio/common/lib/types';
import { reportExec } from '@studio/common/report/reportModel';
import { en, buildersTexts as t } from '../i18n/builders';

/**
 * Report widgets on Report Designer files (CWBA-706). A .prpt made by Quick keeps its Quick settings inside; Studio
 * Reporting gives them to anyone who may read the file (without the query text, which the server reads from the file
 * when it runs). The widget then shows the report as a table, like an .xtable: filters, links and details work the same.
 * Once Quick reports are .prpt files (studio.reporting.quickInPrpt), new report files are made as .prpt too.
 */
const QUICK = `${CONTEXT}/plugin/studio-reporting/api/designer/quick`;

export const isPrpt = (path: string | undefined | null) => !!path && /\.prpt$/i.test(path);

/** What a report widget says when its .prpt has no Quick settings it can use. */
export const NO_QUICK_SETTINGS = en.errors.noQuickSettings;

export class NoQuickSettings extends Error {
  constructor() {
    super(t('errors.noQuickSettings'));
    this.name = 'NoQuickSettings';
  }
}

async function errorText(res: Response): Promise<string> {
  try {
    const body = (await res.json()) as { error?: string };
    if (body.error) return body.error;
  } catch {
    /* not JSON */
  }
  return t('errors.reportUnreadable', { status: res.status });
}

/** A .prpt's Quick settings, as a report widget's spec. */
export async function readPrptReport(path: string, fetcher: typeof fetch = fetch): Promise<ReportSpec> {
  const res = await fetcher(`${QUICK}/table?path=${encodeURIComponent(path)}`, { credentials: 'same-origin', headers: { Accept: 'application/json' } });
  if (res.status === 404) throw new NoQuickSettings();
  if (!res.ok) throw new Error(await errorText(res));
  return ((await res.json()) as { settings: ReportSpec }).settings;
}

/** A widget's saved file: a Studio file's own JSON, or a .prpt's Quick settings. */
export function readWidgetFile<T>(path: string): Promise<T> {
  return isPrpt(path) ? (readPrptReport(path) as Promise<T>) : readJsonFile<T>(path);
}

let enabled: Promise<boolean> | null = null;
/** Whether Quick reports are .prpt files on this server; false when the server can't say. */
export function quickReportsArePrpt(fetcher: typeof fetch = fetch): Promise<boolean> {
  enabled ??= fetcher(`${QUICK}/enabled`, { credentials: 'same-origin', headers: { Accept: 'application/json' } })
    .then(async (r) => (r.ok ? ((await r.json()) as { enabled?: boolean }).enabled === true : false))
    .catch(() => false);
  return enabled;
}
/** For tests. */
export const forgetQuickSetting = () => { enabled = null; };

/** A new .prpt made by Studio Reporting from Quick settings (it opens in Quick and in Designer). Never overwrites. */
export async function createPrptReport(path: string, spec: ReportSpec, post: typeof postJson = postJson): Promise<string> {
  return (await post<{ path: string }>(`${QUICK}/new`, { path, settings: { ...spec, exec: reportExec(spec) } })).path;
}
