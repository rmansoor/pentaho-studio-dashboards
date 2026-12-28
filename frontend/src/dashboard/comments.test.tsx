/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { PivotModel } from '@studio/common/lib/pivot';
import type { LevelField, MeasureField, OlapMember } from '@studio/common/lib/types';
import { anchorKey, cellAnchor, memberAnchor, mentionedNames, pointLabel, threadsOf, valueOf, withCommentMarks, type CommentList, type DashboardComment } from './comments';
import { CommentStrip, CommentsPanel } from './CommentsPanel';

/* CWBA-162: comments pinned to points, never to values; shown as text. */

vi.mock('@studio/common/components/ui', async (orig) => ({
  ...(await orig<typeof import('@studio/common/components/ui')>()),
  Modal: ({ open, title, children }: { open: boolean; title: string; children: React.ReactNode }) => (open ? <div role="dialog" aria-label={title}>{children}</div> : null),
}));

const level: LevelField = { kind: 'olapLevel', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' } as LevelField;
const member = (name: string): OlapMember => ({ u: `[Markets].[${name}]`, c: name, l: '[Markets].[Territory]', h: '[Markets]', d: 1 });
const sales = { id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' } as MeasureField;
const year: OlapMember = { u: '[Time].[2026]', c: '2026', l: '[Time].[Years]', h: '[Time]', d: 1 };
const model: PivotModel = {
  rowLevels: [level],
  columnLevels: [],
  columns: [{ key: 'c0', path: [{ caption: '2026', member: year }], measure: sales, measureIndex: 0 }],
  rows: ['EMEA', 'APAC'].map((n, i) => ({ key: n, kind: 'data' as const, headers: [{ caption: n, member: member(n), level }], values: [i + 1], formatted: [`${i + 1},000`] })),
  stats: [{ min: 1, max: 2 }],
  rowCount: 2,
  colCount: 1,
};

const comment = (id: string, over: Partial<DashboardComment> = {}): DashboardComment => ({
  id,
  anchor: { widget: 'w1', measure: '[Measures].[Sales]', members: ['[Markets].[EMEA]', '[Time].[2026]'] },
  author: 'alice',
  at: Date.UTC(2026, 11, 23, 10),
  text: `note ${id}`,
  canDelete: false,
  ...over,
});

afterEach(cleanup);

describe('comment anchors (CWBA-162)', () => {
  it('pins a cell to its members and base measure, never its value', () => {
    const a = cellAnchor('w1', model, 0, 0)!;
    expect(a).toEqual({ widget: 'w1', measure: '[Measures].[Sales]', members: ['[Markets].[EMEA]', '[Time].[2026]'] });
    expect(JSON.stringify(a)).not.toContain('1,000');
    expect(memberAnchor('w1', model.rows[1].headers[0])).toEqual({ widget: 'w1', members: ['[Markets].[APAC]'] });
    expect(anchorKey(a)).toBe(anchorKey({ ...a, members: [...a.members!].reverse() }));
    expect(pointLabel(a)).toBe('EMEA / 2026 · Sales');
  });

  it("shows the viewer's own value, or says the point isn't in their view", () => {
    const a = cellAnchor('w1', model, 0, 0)!;
    expect(valueOf(model, a)).toBe('1,000');
    // after an unrelated filter change the row is still there; after one that hides it, it isn't
    expect(valueOf({ ...model, rows: [model.rows[1]] }, a)).toBeNull();
  });

  it('pins a model chart point to its column values', () => {
    const mm = (u: string, c: string): OlapMember => ({ u, c, l: 'MONTH', h: 'MONTH', d: 0 });
    const amount = { id: 'a', kind: 'calc', caption: 'Amount' } as unknown as MeasureField;
    const mc: PivotModel = {
      ...model,
      columns: [{ key: 'c0', path: [{ caption: 'Amount', member: mm('m:AMOUNT:SUM', 'Amount') }], measure: amount, measureIndex: 0 }],
      rows: [{ key: 'r', kind: 'data', headers: [{ caption: '2026-03', member: mm('MONTH=2026-03', '2026-03'), level }], values: [7], formatted: ['7'] }],
    };
    const a = cellAnchor('w1', mc, 0, 0)!;
    expect(a).toEqual({ widget: 'w1', cells: [{ column: 'MONTH', value: '2026-03' }] });
    expect(valueOf(mc, a)).toBe('7');
    expect(pointLabel(a)).toBe('2026-03');
  });

  it('marks commented categories on the chart, counting top-level comments', () => {
    const marked = withCommentMarks(undefined, model, [comment('1'), comment('2'), comment('3', { parent: '1' }), comment('4', { deleted: true })], (n) => `${n} comments`);
    expect(marked?.events).toEqual([{ at: 'EMEA', label: '2 comments' }]);
    expect(withCommentMarks(undefined, model, [], (n) => `${n}`)).toBeUndefined();
  });

  it('groups threads by point with one level of replies, and reads @names', () => {
    const th = threadsOf([comment('1'), comment('2', { parent: '1' }), comment('3', { anchor: { widget: 'w2' } })], 'w1');
    expect(th).toHaveLength(1);
    expect(th[0].comments[0].replies.map((r) => r.id)).toEqual(['2']);
    expect(mentionedNames('hi @bob and @carol.x, again @bob; mail@example.com')).toEqual(['bob', 'carol.x']);
  });
});

describe('comments panel (CWBA-162)', () => {
  const list = (comments: DashboardComment[], canMention = false): CommentList => ({ comments, canMention, maxChars: 2000 });
  const wrap = (ui: React.ReactNode) => render(<QueryClientProvider client={new QueryClient()}>{ui}</QueryClientProvider>);

  it('shows comments as plain text, with delete only where allowed', () => {
    const evil = comment('1', { text: '<img src=x onerror="alert(1)"> **bold**', canDelete: true });
    const { container } = wrap(<CommentsPanel path="/p.xboard" widget="w1" title="Sales" focus={null} model={model} list={list([evil, comment('2')])} onClose={() => {}} />);
    expect(screen.getByRole('dialog', { name: 'Comments: Sales' })).toBeTruthy();
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('<img src=x onerror="alert(1)"> **bold**')).toBeTruthy();
    expect(screen.getAllByLabelText('Delete comment')).toHaveLength(1);
    expect(screen.getByText('Your value now: 1,000')).toBeTruthy();
  });

  it('counts characters and explains that only sharers can mention', () => {
    wrap(<CommentsPanel path="/p.xboard" widget="w1" title="Sales" focus={cellAnchor('w1', model, 1, 0)} model={model} list={list([])} onClose={() => {}} />);
    expect(screen.getByText('On APAC / 2026 · Sales')).toBeTruthy();
    fireEvent.change(screen.getByRole('textbox'), { target: { value: 'ask @bob' } });
    expect(screen.getByText(/^8 \/ 2,?000$/)).toBeTruthy();
    expect(screen.getByText(/Only people who can share this dashboard can mention others/)).toBeTruthy();
  });

  it('lists commented points under the widget', () => {
    const onOpen = vi.fn();
    wrap(<CommentStrip widget="w1" comments={[comment('1'), comment('2', { parent: '1' })]} onOpen={onOpen} />);
    fireEvent.click(screen.getByRole('button', { name: 'EMEA / 2026 · Sales: 2 comments' }));
    expect(onOpen).toHaveBeenCalledWith(comment('1').anchor);
  });
});
