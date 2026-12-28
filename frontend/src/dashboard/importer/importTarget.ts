/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { dashboardTexts as t } from '../../i18n/dashboard';

/**
 * "Import as Helix dashboard" from Files (CWBA-1018). A link (#import=<path>) only proposes an import: nothing is written
 * until the user confirms, so a link someone sends can't create files in a user's folders. Before asking, the path must
 * be a Dashboard Designer file the user can read; the copy goes in a new folder next to it, or in the user's home folder
 * when they can't write there.
 */
export interface TargetDeps {
  readFile: (path: string) => Promise<string>;
  canWrite: (folder: string) => Promise<boolean>;
  exists: (path: string) => Promise<boolean>;
  homeFolder: () => Promise<string>;
}

export type Prepared =
  | { ok: true; source: string; name: string; folder: string; inHome: boolean; xml: string }
  | { ok: false; message: string };

/** A repository path to an .xdash: absolute, no "..", no control characters. */
export function isXdashPath(path: string): boolean {
  return path.startsWith('/') && /\.xdash$/i.test(path) && !path.split('/').includes('..') && !/\p{Cc}/u.test(path);
}

export const baseName = (path: string) => path.split('/').pop()!.replace(/\.xdash$/i, '');
const parentOf = (path: string) => path.slice(0, path.lastIndexOf('/')) || '/';

/** A new folder "<base> (imported)", then " 2", " 3"…: an import never overwrites an earlier one. */
export async function newImportFolder(parent: string, base: string, exists: (path: string) => Promise<boolean>): Promise<string> {
  const stem = `${parent.replace(/\/$/, '')}/${base.replace(/[\\/:*?"<>|]+/g, ' ').trim()} (imported`;
  let folder = `${stem})`;
  for (let n = 2; await exists(folder); n++) folder = `${stem} ${n})`;
  return folder;
}

/** Whether the file's XML is a Dashboard Designer dashboard. */
function isDashboardXml(xml: string): boolean {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  return !doc.getElementsByTagName('parsererror').length && doc.documentElement?.localName === 'dashboard';
}

/** Checks a proposed import and works out where its copy would go; writes nothing. */
export async function prepareImport(source: string, deps: TargetDeps): Promise<Prepared> {
  if (!isXdashPath(source)) return { ok: false, message: t('importer.notXdashPath', { path: source }) };
  let xml: string;
  try {
    xml = await deps.readFile(source);
  } catch {
    return { ok: false, message: t('importer.cantRead', { path: source }) };
  }
  if (!isDashboardXml(xml)) return { ok: false, message: t('importer.notXdash') };
  const name = baseName(source);
  const parent = parentOf(source);
  const inHome = !(await deps.canWrite(parent).catch(() => false));
  const folder = await newImportFolder(inHome ? await deps.homeFolder() : parent, name, deps.exists);
  return { ok: true, source, name, folder, inHome, xml };
}

/** The path in an address's #import=, or null. */
export function importFromHash(hash: string): string | null {
  const v = new URLSearchParams(hash.replace(/^#/, '')).get('import');
  return v ? v : null;
}

/** The address without #import=, so a reload doesn't ask again. */
export function withoutImport(hash: string): string {
  const hs = new URLSearchParams(hash.replace(/^#/, ''));
  hs.delete('import');
  const rest = hs.toString();
  return rest ? `#${rest}` : '';
}
