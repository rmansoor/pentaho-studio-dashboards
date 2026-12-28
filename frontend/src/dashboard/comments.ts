/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { createContext, useContext } from 'react';
import { CONTEXT, getJson, postJson, send } from '@studio/common/lib/api';
import type { ChartExtras } from '@studio/common/lib/chartExtras';
import type { PivotHeaderCell, PivotModel, PivotRow } from '@studio/common/lib/pivot';
import { splitUniqueName } from '@studio/common/lib/mdx';

/*
 * Comments on data points with @mentions (CWBA-162). A comment is pinned to a point: the widget, the measure and the
 * point's members (the period included), never the filters, so it stays on its bar when an unrelated filter changes.
 * No value is ever sent or stored: the value shown next to a thread is the viewer's own, read from the widget as they
 * see it. The server shows a comment only to people who can see its point (checked as them), and says nothing about
 * the others.
 */

export interface CommentAnchor {
  widget: string;
  /** A base measure's unique name ([Measures].[Sales]); none for calculated measures. */
  measure?: string;
  /** The point's members, the period included; none for a comment on the whole widget. */
  members?: string[];
  cells?: { column: string; value: string }[];
}
export interface DashboardComment {
  id: string;
  parent?: string;
  anchor: CommentAnchor;
  author: string;
  at: number;
  text?: string;
  mentions?: string[];
  deleted?: boolean;
  canDelete?: boolean;
}
export interface CommentList {
  comments: DashboardComment[];
  /** Whether the viewer may mention people (they can share the dashboard, or administer). */
  canMention: boolean;
  maxChars: number;
}
export interface Mention {
  path: string;
  title: string;
  comment: string;
  by: string;
  at: number;
}

const api = `${CONTEXT}/plugin/studio-dashboards/api/comments`;

async function ok(res: Response) {
  if (!res.ok) {
    let message = `${res.status}`;
    try {
      message = ((await res.json()) as { error?: string }).error ?? message;
    } catch {
      /* not JSON */
    }
    throw new Error(message);
  }
}

export const commentsApi = {
  list: (path: string) => getJson<CommentList>(`${api}?path=${encodeURIComponent(path)}`),
  add: (body: { path: string; text: string; anchor?: CommentAnchor; parent?: string; mentions?: string[] }) => postJson<DashboardComment>(api, body),
  remove: async (path: string, id: string) => ok(await send('DELETE', `${api}/${encodeURIComponent(id)}?path=${encodeURIComponent(path)}`)),
  people: (path: string, q: string) => getJson<{ people: { name: string }[] }>(`${api}/people?path=${encodeURIComponent(path)}&q=${encodeURIComponent(q)}`),
  inbox: () => getJson<{ mentions: Mention[] }>(`${api}/inbox`),
  clearInbox: async () => ok(await send('DELETE', `${api}/inbox`)),
};

export const commentsKey = (path: string) => ['comments', path] as const;
export const inboxKey = ['comments', 'inbox'] as const;

/** The same text for the same point, whatever order its members come in (as the server keys it). */
export function anchorKey(a: CommentAnchor): string {
  const members = [...new Set(a.members ?? [])].sort();
  const cells = [...(a.cells ?? [])].sort((x, y) => x.column.localeCompare(y.column));
  return JSON.stringify([a.widget, a.measure ?? '', members, cells.map((c) => [c.column, c.value])]);
}

/** Whether two anchors name the same point. */
export const samePoint = (a: CommentAnchor, b: CommentAnchor) => anchorKey(a) === anchorKey(b);

const lastName = (u: string) => {
  const s = splitUniqueName(u);
  return s[s.length - 1] ?? u;
};

/** What the point is called, from its anchor alone: "West / 2026 · Sales". */
export function pointLabel(a: CommentAnchor): string {
  const parts = a.members?.length ? a.members.map(lastName) : (a.cells ?? []).map((c) => c.value);
  const measure = a.measure ? lastName(a.measure) : '';
  return [parts.join(' / '), measure].filter(Boolean).join(' · ');
}

const baseMeasure = (m: { kind: string; base?: string } | undefined) => (m && m.kind === 'base' && m.base ? m.base : undefined);

/**
 * A model chart's members are "COLUMN=value" (InlineModelCharts.cellSet), its measures "m:COLUMN:AGG"; a point on one
 * is pinned to its column values.
 */
const isModelMember = (u: string) => !u.startsWith('[') && u.includes('=');
const isModelMeasure = (u: string) => u.startsWith('m:');
const cellOf = (u: string) => ({ column: u.slice(0, u.indexOf('=')), value: u.slice(u.indexOf('=') + 1) });

/** An anchor from the members of a point: a cube's unique names, or a model's column values. */
function fromMembers(widget: string, members: string[], measure?: string): CommentAnchor | null {
  const ids = [...new Set(members.filter((u) => !isModelMeasure(u)))];
  if (!ids.length) return null;
  if (ids.every(isModelMember)) return { widget, cells: ids.map(cellOf) };
  if (ids.some(isModelMember)) return null;
  return { widget, ...(measure ? { measure } : {}), members: ids };
}

/** The anchor for a cell: the row's and the column's members, and a cube column's base measure. */
export function cellAnchor(widget: string, model: PivotModel, rowIndex: number | null, columnIndex: number | null): CommentAnchor | null {
  const row = rowIndex === null ? undefined : model.rows[rowIndex];
  const col = columnIndex === null ? undefined : model.columns[columnIndex];
  if (!row || row.kind !== 'data') return null;
  const members = [...row.headers.flatMap((h) => (h.member ? [h.member.u] : [])), ...(col?.path ?? []).flatMap((p) => (p.member ? [p.member.u] : []))];
  return fromMembers(widget, members, baseMeasure(col?.measure));
}

/** The anchor for a member (a category or a row header). */
export function memberAnchor(widget: string, cell: PivotHeaderCell | null): CommentAnchor | null {
  return cell?.member ? fromMembers(widget, [cell.member.u]) : null;
}

/** The members an anchor names, as the widget's model names them. */
const idsOf = (a: CommentAnchor) => a.members ?? (a.cells ?? []).map((c) => `${c.column}=${c.value}`);

const rowMembers = (r: PivotRow) => r.headers.flatMap((h) => (h.member ? [h.member.u] : []));

/** The data row a point is on: the one whose members are all in the anchor. */
function rowOf(model: PivotModel, a: CommentAnchor): PivotRow | undefined {
  const want = new Set(idsOf(a));
  return model.rows.find((r) => r.kind === 'data' && rowMembers(r).length > 0 && rowMembers(r).every((u) => want.has(u)));
}

/** The point's value as this viewer sees the widget now, formatted; null when it isn't in their view. */
export function valueOf(model: PivotModel | undefined, a: CommentAnchor): string | null {
  const ids = idsOf(a);
  if (!model || !ids.length) return null;
  const row = rowOf(model, a);
  if (!row) return null;
  const want = new Set(ids);
  const i = model.columns.findIndex((c) => (!a.measure || baseMeasure(c.measure) === a.measure) && c.path.every((p) => !p.member || isModelMeasure(p.member.u) || want.has(p.member.u)));
  return i < 0 ? null : row.formatted[i] ?? (row.values[i] === null ? null : String(row.values[i]));
}

/** The category a chart draws a point at: its row's captions, as buildChart labels them. */
function categoryOf(model: PivotModel, a: CommentAnchor): string | null {
  const row = rowOf(model, a);
  return row ? row.headers.map((h) => h.caption).filter(Boolean).join(' / ') : null;
}

/** Markers for the widget's commented points, drawn on its category axis like events: "2 comments". */
export function withCommentMarks(extras: ChartExtras | undefined, model: PivotModel | undefined, comments: DashboardComment[], label: (n: number) => string): ChartExtras | undefined {
  if (!model || !comments.length) return extras;
  const counts = new Map<string, number>();
  for (const c of comments) {
    if (c.deleted || c.parent) continue;
    const at = categoryOf(model, c.anchor);
    if (at) counts.set(at, (counts.get(at) ?? 0) + 1);
  }
  if (!counts.size) return extras;
  const marks = [...counts].map(([at, n]) => ({ at, label: label(n) }));
  return { ...(extras ?? {}), events: [...(extras?.events ?? []), ...marks] };
}

/** The threads of a widget, one per point: top-level comments with their replies, oldest first. */
export interface Thread {
  key: string;
  anchor: CommentAnchor;
  comments: { comment: DashboardComment; replies: DashboardComment[] }[];
}
export function threadsOf(all: DashboardComment[], widget: string): Thread[] {
  const byKey = new Map<string, Thread>();
  const tops = new Map<string, { comment: DashboardComment; replies: DashboardComment[] }>();
  for (const c of all) {
    if (c.anchor.widget !== widget || c.parent) continue;
    const key = anchorKey(c.anchor);
    let th = byKey.get(key);
    if (!th) byKey.set(key, (th = { key, anchor: c.anchor, comments: [] }));
    const entry = { comment: c, replies: [] as DashboardComment[] };
    th.comments.push(entry);
    tops.set(c.id, entry);
  }
  for (const c of all) if (c.parent) tops.get(c.parent)?.replies.push(c);
  // a deleted comment with no replies left isn't worth a line
  for (const th of byKey.values()) th.comments = th.comments.filter((e) => !e.comment.deleted || e.replies.some((r) => !r.deleted));
  return [...byKey.values()].filter((th) => th.comments.length);
}

/** The @names in a text, in order, each once. */
export function mentionedNames(text: string): string[] {
  const out: string[] = [];
  for (const m of text.matchAll(/(^|[\s(])@([\p{L}\p{N}._-]+)/gu)) if (!out.includes(m[2])) out.push(m[2]);
  return out;
}

/** What a widget needs from the dashboard's comments; absent where there are none (builders, previews). */
export interface CommentsContextValue {
  comments: DashboardComment[];
  /** Opens the comments of a widget, at a point when one is given. */
  open: (widget: string, anchor?: CommentAnchor | null) => void;
  /** A widget's current model, so a thread can show the viewer's value of its point. */
  setModel: (widget: string, model: PivotModel | undefined) => void;
}
export const CommentsContext = createContext<CommentsContextValue | null>(null);
export const useComments = () => useContext(CommentsContext);
