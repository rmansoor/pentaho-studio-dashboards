/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import { CONTEXT } from '@studio/common/lib/api';
import { pathId, viewerUrl } from '@studio/common/lib/repo';
import type { ContentParamMapping, ParamValue } from '@studio/common/lib/types';
import { resolveValues } from './dates';
import type { ParamState } from './params';

/**
 * Dashboard filters passed to embedded Pentaho content (CWBA-200). A mapping names the content's own parameter for
 * a dashboard parameter; its values go on the viewer's address, so the content reloads when they change. A
 * parameter at All sends nothing, leaving the content at its own default.
 */

/** One of the content's own parameters, as its parameter definition (`/api/repos/<file>/parameter`) lists it. */
export interface ContentParam {
  name: string;
  label: string;
  multi: boolean;
  values: { label: string; value: string }[];
}

/** The user-facing parameters in a report's parameter definition (system ones, like output-target, are left out). */
export function parseParameterXml(xml: string): ContentParam[] {
  const doc = new DOMParser().parseFromString(xml, 'application/xml');
  if (doc.getElementsByTagName('parsererror').length) return [];
  const attr = (p: Element, name: string) => [...p.getElementsByTagName('attribute')].find((a) => a.getAttribute('name') === name)?.getAttribute('value') ?? null;
  return [...doc.getElementsByTagName('parameter')]
    .filter((p) => attr(p, 'role') === 'user' && attr(p, 'hidden') !== 'true')
    .map((p) => ({
      name: p.getAttribute('name') ?? '',
      label: (attr(p, 'label') ?? p.getAttribute('name') ?? '').replace(/:\s*$/, ''),
      multi: p.getAttribute('is-multi-select') === 'true',
      values: [...p.getElementsByTagName('value')].filter((v) => v.getAttribute('null') !== 'true').map((v) => ({ label: v.getAttribute('label') ?? '', value: v.getAttribute('value') ?? '' })),
    }))
    .filter((p) => p.name);
}

/** Content whose parameter definition can be read: Pentaho reports. */
export const hasParameterDefinition = (path: string | undefined) => !!path && /\.prpt$/i.test(path);

export async function loadContentParams(path: string): Promise<ContentParam[]> {
  const res = await fetch(`${CONTEXT}/api/repos/${pathId(path)}/parameter`, { credentials: 'same-origin', headers: { Accept: 'text/xml' } });
  if (!res.ok) throw new Error(t('content.readFailed', { status: String(res.status) }));
  return parseParameterXml(await res.text());
}

function oneValue(v: ParamValue, m: ContentParamMapping, own: ContentParam | undefined): string {
  switch (m.send ?? 'match') {
    case 'value':
      return v.u;
    case 'key':
      return v.key !== undefined && v.key !== null ? String(v.key) : v.c;
    case 'caption':
      return v.c;
    default: {
      const c = v.c.trim().toLowerCase();
      return own?.values.find((x) => x.label.trim().toLowerCase() === c)?.value ?? v.c;
    }
  }
}

/** The query parameters for the content: each mapping's values, in the form its `send` asks for. */
export function contentQuery(mappings: ContentParamMapping[] | undefined, params: ParamState, own: ContentParam[] = []): [string, string][] {
  const out: [string, string][] = [];
  for (const m of mappings ?? []) {
    const vals = params[m.parameter] ?? [];
    if (!m.name || !vals.length) continue;
    const r = resolveValues(vals);
    if (r) {
      // a date, a period or a number: the start, and the end when the range has one and the content takes it
      if (r.from !== null) out.push([m.name, String(r.from)]);
      if (m.toName && r.to !== null) out.push([m.toName, String(r.to)]);
      continue;
    }
    const target = own.find((p) => p.name === m.name);
    const sent = (target && !target.multi ? vals.slice(0, 1) : vals).map((v) => oneValue(v, m, target));
    for (const s of sent) out.push([m.name, s]);
  }
  return out;
}

/** The content's viewer address with the dashboard's values (and its own prompts hidden, when asked). */
export function contentUrl(path: string, query: [string, string][], hidePrompts?: boolean): string {
  const q = new URLSearchParams(query);
  if (hidePrompts) q.set('showParameters', 'false');
  const s = q.toString();
  return s ? `${viewerUrl(path)}?${s}` : viewerUrl(path);
}
