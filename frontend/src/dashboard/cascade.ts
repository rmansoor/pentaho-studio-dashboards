/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { widgetsTexts as t } from '../i18n/widgets';
import { mdxString } from '@studio/common/lib/mdx';
import type { DashboardSpec, ParamValue, PromptSource } from '@studio/common/lib/types';
import type { ParamState } from './params';

/**
 * Cascading prompts: a filter's value list narrowed by the parameters it depends on
 * (DashboardParameter.dependsOn). A parent narrows a child only when both draw values from the same place:
 * - both cube levels of the same cube: the child lists the non-empty members of its level under the parent's
 *   members (in the slicer for another hierarchy; through Exists for the child's own hierarchy, which Mondrian
 *   won't put on an axis and the slicer at once);
 * - both columns of the same report model: the parent's values become an IN filter on the parent column of a
 *   values query of the child column (meta/values with `where`).
 * Any other pairing can't be expressed, so that parent is reported as `ignored` (settings shows why).
 */
export type Narrowing =
  | { kind: 'none'; ignored: string[] }
  | { kind: 'olap'; parents: { hierarchy: string; members: string[] }[]; ignored: string[] }
  | { kind: 'meta'; filters: { column: string; op: 'IN'; values: string[] }[]; ignored: string[] };

/** Where the values of each parameter come from: the source of the filter widget that sets it. */
export function paramSources(spec: Pick<DashboardSpec, 'widgets'>): Record<string, PromptSource> {
  const out: Record<string, PromptSource> = {};
  for (const w of spec.widgets) if (w.type === 'prompt' && w.prompt && !out[w.prompt.parameter]) out[w.prompt.parameter] = w.prompt.source;
  return out;
}

/** Why a parent can't narrow a child, or null when it can. */
export function narrowingProblem(child: PromptSource, parent: PromptSource | undefined): string | null {
  if (child.type === 'static') return t('narrowed.fixedList');
  if (!parent) return t('narrowed.noFilter');
  if (child.type === 'olap')
    return parent.type === 'olap' && parent.catalog === child.catalog && parent.cube === child.cube
      ? parent.hierarchy === child.hierarchy && parent.level === child.level ? t('narrowed.sameLevel') : null
      : t('narrowed.sameCube');
  return parent.type === 'meta' && parent.domain === child.domain && parent.model === child.model
    ? parent.column === child.column ? t('narrowed.sameColumn') : null
    : t('narrowed.sameModel');
}

export function narrowingFor(spec: Pick<DashboardSpec, 'widgets' | 'parameters'>, param: string, child: PromptSource, params: ParamState): Narrowing {
  const parents = spec.parameters.find((p) => p.name === param)?.dependsOn ?? [];
  const sources = paramSources(spec);
  const ignored: string[] = [];
  const olap: { hierarchy: string; members: string[] }[] = [];
  const filters: { column: string; op: 'IN'; values: string[] }[] = [];
  for (const name of parents) {
    if (name === param) continue;
    const parent = sources[name];
    if (narrowingProblem(child, parent)) {
      ignored.push(name);
      continue;
    }
    const vals: ParamValue[] = params[name] ?? [];
    if (!vals.length) continue; // "All": no narrowing from this parent
    if (parent!.type === 'olap') {
      const members = vals.map((v) => v.u).filter(isMemberName);
      if (members.length) olap.push({ hierarchy: parent!.hierarchy, members });
    } else if (parent!.type === 'meta') {
      filters.push({ column: parent!.column, op: 'IN', values: vals.map((v) => v.c) });
    }
  }
  if (child.type === 'olap' && olap.length) return { kind: 'olap', parents: olap, ignored };
  if (child.type === 'meta' && filters.length) return { kind: 'meta', filters, ignored };
  return { kind: 'none', ignored };
}

const bracket = (name: string) => `[${name.replace(/]/g, ']]')}]`;

/**
 * Non-empty members of `level` (in `hierarchy`) related to every parent. Parents on the same hierarchy are
 * combined with Exists (members related to both); the child's own hierarchy goes through Exists on the rows,
 * every other hierarchy into the slicer.
 */
export function narrowedMembersMdx(
  cube: string,
  level: string,
  hierarchy: string,
  parents: { hierarchy: string; members: string[] }[],
  /** Keep members whose caption contains this text, ignoring case. */
  search?: { search: string; hierarchy: string },
  /** At most this many members (Head); omit for all. */
  limit?: number,
): string {
  const byHierarchy = new Map<string, string>();
  for (const p of parents) {
    const set = `{${p.members.join(', ')}}`;
    const prev = byHierarchy.get(p.hierarchy);
    byHierarchy.set(p.hierarchy, prev ? `Exists(${prev}, ${set})` : set);
  }
  let rows = `{${level}.Members}`;
  const slicer: string[] = [];
  for (const [h, set] of byHierarchy) {
    if (h === hierarchy) rows = `Exists(${rows}, ${set})`;
    else slicer.push(set);
  }
  if (search) rows = `Filter(${rows}, InStr(LCase(${search.hierarchy}.CurrentMember.Caption), ${mdxString(search.search.toLowerCase())}) > 0)`;
  // NonEmpty before Head, so the limit counts members that have data (the slicer applies inside NonEmpty)
  if (limit) rows = `Head(NonEmpty(${rows}, {[Measures].DefaultMember}), ${Math.max(1, Math.floor(limit))})`;
  const where = slicer.length ? ` WHERE ${slicer.reduce((a, b) => `CrossJoin(${a}, ${b})`)}` : '';
  return `SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY ${rows} ON ROWS FROM ${bracket(cube)}${where}`;
}

/**
 * A well-formed member unique name: bracketed segments joined by dots, `]]` escaping a bracket. A segment after the
 * first may start with `&` (a key-based name, e.g. `[Time].&[2004]`); `&` is allowed nowhere else outside brackets.
 */
const MEMBER_NAME = /^\[(?:[^\]]|\]\])*\](?:\.&?\[(?:[^\]]|\]\])*\])*$/;
export const isMemberName = (u: string) => MEMBER_NAME.test(u);

/**
 * Whether two parameter values are the same choice. Two cube members match by unique name only (members can share a
 * caption, e.g. a Springfield in two states); otherwise by caption, which is how a plain value (a report value, one
 * clicked in a report, a fixed list) stands for a member.
 */
const typed = (u: string) => u.startsWith('d:') || u.startsWith('n:');
export const sameValue = (a: ParamValue, b: ParamValue) =>
  (isMemberName(a.u) && isMemberName(b.u)) || (typed(a.u) && typed(b.u)) ? a.u === b.u : a.c === b.c;

/**
 * The current selection minus values the narrowed list no longer offers; the same array when nothing changes.
 * A cube member is matched by unique name only (another state's "Springfield" is not this one); a plain value
 * (a report value, or one clicked in a report) by caption.
 */
export function pruneSelection(current: ParamValue[], offered: ParamValue[]): ParamValue[] {
  if (!current.length) return current;
  const keep = current.filter((v) => offered.some((o) => sameValue(o, v)));
  return keep.length === current.length ? current : keep;
}

/** Whether `param` narrowed by `candidate` would close a loop (candidate already depends on param, directly or not). */
export function wouldCycle(spec: Pick<DashboardSpec, 'parameters'>, param: string, candidate: string): boolean {
  const deps = (n: string) => spec.parameters.find((p) => p.name === n)?.dependsOn ?? [];
  const seen = new Set<string>();
  const stack = [candidate];
  while (stack.length) {
    const n = stack.pop()!;
    if (n === param) return true;
    if (seen.has(n)) continue;
    seen.add(n);
    stack.push(...deps(n));
  }
  return false;
}
