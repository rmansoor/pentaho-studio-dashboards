/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AtSign, MessageSquare, Reply, Trash2 } from 'lucide-react';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { Button, IconButton, Modal, Pop, cx, inputCls, toast } from '@studio/common/components/ui';
import type { PivotModel } from '@studio/common/lib/pivot';
import { dashboardTexts as t } from '../i18n/dashboard';
import {
  anchorKey,
  commentsApi,
  commentsKey,
  inboxKey,
  mentionedNames,
  pointLabel,
  samePoint,
  threadsOf,
  valueOf,
  type CommentAnchor,
  type CommentList,
  type DashboardComment,
  type Thread,
} from './comments';
import { dashboardUrl } from './links';

/*
 * The comments of a widget (CWBA-162): its threads, one per point, with replies one level deep, and a box to add one.
 * Text is shown as text, never as markup. The value next to a point is the viewer's own, read from the widget now.
 */

const when = (at: number) => new Date(at).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

export function CommentsPanel({
  path,
  widget,
  title,
  focus,
  model,
  list,
  onClose,
}: {
  path: string;
  widget: string | null;
  title: string;
  /** The point the panel was opened on, if any; a new comment goes there. */
  focus: CommentAnchor | null;
  model: PivotModel | undefined;
  list: CommentList | undefined;
  onClose: () => void;
}) {
  const qc = useQueryClient();
  const threads = useMemo(() => (widget && list ? threadsOf(list.comments, widget) : []), [list, widget]);
  // the focused point's thread first
  const ordered = focus ? [...threads].sort((a, b) => Number(samePoint(b.anchor, focus)) - Number(samePoint(a.anchor, focus))) : threads;
  const anchor: CommentAnchor | null = widget ? focus ?? { widget } : null;
  const refresh = () => qc.invalidateQueries({ queryKey: commentsKey(path) });
  const remove = useMutation({
    mutationFn: (id: string) => commentsApi.remove(path, id),
    onSuccess: refresh,
    onError: (e) => toast(e instanceof Error ? e.message : String(e), 'error'),
  });
  return (
    <Modal open={!!widget} onOpenChange={(o) => !o && onClose()} title={t('comments.title', { title })} description={t('comments.description')} width={600}>
      <div className="flex flex-col gap-4" data-comments-panel>
        {anchor && (
          <section aria-label={t('comments.newHeading')} className="rounded-lg border border-line bg-sunken/40 p-3">
            <p className="mb-1 text-xs font-semibold text-ink">{focus ? t('comments.onPoint', { point: pointLabel(focus) }) : t('comments.onWidget')}</p>
            {focus && <PointValue anchor={focus} model={model} />}
            <Composer path={path} anchor={anchor} list={list} onDone={refresh} />
          </section>
        )}
        {ordered.length === 0 ? (
          <p className="text-sm text-ink-soft">{t('comments.none')}</p>
        ) : (
          ordered.map((th) => (
            <ThreadView key={th.key} thread={th} path={path} model={model} list={list} focused={!!focus && samePoint(th.anchor, focus)} onDelete={(id) => remove.mutate(id)} onDone={refresh} />
          ))
        )}
        <p className="text-xs text-ink-faint">{t('comments.privacy')}</p>
      </div>
    </Modal>
  );
}

function PointValue({ anchor, model }: { anchor: CommentAnchor; model: PivotModel | undefined }) {
  if (!anchor.members?.length && !anchor.cells?.length) return null;
  const v = valueOf(model, anchor);
  return <p className="mb-2 text-xs text-ink-soft" data-point-value>{v === null ? t('comments.notInView') : t('comments.valueNow', { value: v })}</p>;
}

function ThreadView({ thread, path, model, list, focused, onDelete, onDone }: { thread: Thread; path: string; model: PivotModel | undefined; list: CommentList | undefined; focused: boolean; onDelete: (id: string) => void; onDone: () => void }) {
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const point = thread.anchor.members?.length || thread.anchor.cells?.length ? pointLabel(thread.anchor) : t('comments.wholeWidget');
  return (
    <section aria-label={t('comments.threadOn', { point })} className={cx('rounded-lg border p-3', focused ? 'border-accent' : 'border-line')} data-thread={point}>
      <h3 className="text-xs font-semibold text-ink">{point}</h3>
      <PointValue anchor={thread.anchor} model={model} />
      <ul className="flex flex-col gap-3">
        {thread.comments.map(({ comment, replies }) => (
          <li key={comment.id}>
            <CommentView c={comment} onDelete={onDelete} onReply={() => setReplyTo(comment.id)} />
            {replies.length > 0 && (
              <ul className="ml-5 mt-2 flex flex-col gap-2 border-l border-line pl-3">
                {replies.map((r) => (
                  <li key={r.id}>
                    <CommentView c={r} onDelete={onDelete} />
                  </li>
                ))}
              </ul>
            )}
            {replyTo === comment.id && (
              <div className="ml-5 mt-2">
                <Composer path={path} parent={comment.id} list={list} onDone={() => { setReplyTo(null); onDone(); }} autoFocus />
              </div>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}

function CommentView({ c, onDelete, onReply }: { c: DashboardComment; onDelete: (id: string) => void; onReply?: () => void }) {
  if (c.deleted) return <p className="text-xs italic text-ink-faint">{t('comments.deleted')}</p>;
  return (
    <article className="text-sm" data-comment={c.id}>
      <div className="flex items-center gap-2 text-xs text-ink-soft">
        <span className="font-semibold text-ink">{c.author}</span>
        <time dateTime={new Date(c.at).toISOString()}>{when(c.at)}</time>
        <span className="flex-1" />
        {onReply && (
          <IconButton label={t('comments.reply')} onClick={onReply}>
            <Reply size={13} />
          </IconButton>
        )}
        {c.canDelete && (
          <IconButton label={t('comments.delete')} onClick={() => window.confirm(t('comments.deleteConfirm')) && onDelete(c.id)}>
            <Trash2 size={13} />
          </IconButton>
        )}
      </div>
      {/* plain text: React escapes it; line breaks are kept */}
      <p className="mt-0.5 whitespace-pre-wrap break-words text-ink" data-comment-text>{c.text}</p>
    </article>
  );
}

/** The box that adds a comment or a reply, with the @ picker for people who may mention others. */
function Composer({ path, anchor, parent, list, onDone, autoFocus }: { path: string; anchor?: CommentAnchor; parent?: string; list: CommentList | undefined; onDone: () => void; autoFocus?: boolean }) {
  const [text, setText] = useState('');
  const id = useId();
  const box = useRef<HTMLTextAreaElement>(null);
  const max = list?.maxChars ?? 2000;
  const canMention = !!list?.canMention;
  // the name being typed after an @, for the picker
  const typing = canMention ? /(^|[\s(])@([\p{L}\p{N}._-]*)$/u.exec(text.slice(0, box.current?.selectionStart ?? text.length))?.[2] ?? null : null;
  const people = useQuery({
    queryKey: ['comments', 'people', path, typing],
    queryFn: () => commentsApi.people(path, typing ?? ''),
    enabled: typing !== null,
    staleTime: 30_000,
  });
  const add = useMutation({
    mutationFn: () => commentsApi.add({ path, text, ...(parent ? { parent } : { anchor }), mentions: canMention ? mentionedNames(text) : [] }),
    onSuccess: () => {
      setText('');
      onDone();
    },
    onError: (e) => toast(e instanceof Error ? e.message : String(e), 'error'),
  });
  useEffect(() => {
    if (autoFocus) box.current?.focus();
  }, [autoFocus]);
  const pick = (name: string) => {
    const at = box.current?.selectionStart ?? text.length;
    const before = text.slice(0, at).replace(/@([\p{L}\p{N}._-]*)$/u, `@${name} `);
    setText(before + text.slice(at));
    box.current?.focus();
  };
  const length = [...text].length;
  const tooLong = length > max;
  return (
    <form
      className="flex flex-col gap-1.5"
      onSubmit={(e) => {
        e.preventDefault();
        if (text.trim() && !tooLong && !add.isPending) add.mutate();
      }}
    >
      <label htmlFor={id} className="sr-only">{parent ? t('comments.replyLabel') : t('comments.label')}</label>
      <textarea
        id={id}
        ref={box}
        className={cx(inputCls, 'min-h-[64px] resize-y')}
        value={text}
        placeholder={canMention ? t('comments.placeholderMention') : t('comments.placeholder')}
        onChange={(e) => setText(e.target.value)}
        aria-describedby={`${id}-count`}
      />
      {typing !== null && (people.data?.people.length ?? 0) > 0 && (
        <ul role="listbox" aria-label={t('comments.people')} className="max-h-40 overflow-auto rounded-md border border-line bg-surface text-sm shadow-sm">
          {people.data!.people.map((p) => (
            <li key={p.name}>
              <button type="button" role="option" aria-selected={false} className="flex w-full items-center gap-1.5 px-2 py-1 text-left hover:bg-sunken" onClick={() => pick(p.name)}>
                <AtSign size={12} /> {p.name}
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="flex items-center gap-2">
        <span id={`${id}-count`} className={cx('text-xs', tooLong ? 'text-red-600' : 'text-ink-faint')}>{t('comments.count', { n: length, max })}</span>
        {!canMention && /(^|\s)@\S/.test(text) && <span className="text-xs text-ink-faint">{t('comments.noMention')}</span>}
        <span className="flex-1" />
        <Button type="submit" size="sm" variant="primary" disabled={!text.trim() || tooLong || add.isPending}>
          {parent ? t('comments.sendReply') : t('comments.send')}
        </Button>
      </div>
    </form>
  );
}

/** Under a widget: one chip per commented point, which opens its thread. Keyboard users reach comments this way. */
export function CommentStrip({ widget, comments, onOpen }: { widget: string; comments: DashboardComment[]; onOpen: (anchor: CommentAnchor) => void }) {
  const threads = useMemo(() => threadsOf(comments, widget), [comments, widget]);
  if (!threads.length) return null;
  return (
    <div className="flex shrink-0 flex-wrap gap-1 px-1.5 pb-1" data-comment-strip>
      {threads.map((th) => {
        const n = th.comments.reduce((s, e) => s + (e.comment.deleted ? 0 : 1) + e.replies.filter((r) => !r.deleted).length, 0);
        const label = th.anchor.members?.length || th.anchor.cells?.length ? pointLabel(th.anchor) : t('comments.wholeWidget');
        return (
          <button
            key={anchorKey(th.anchor)}
            type="button"
            className="inline-flex max-w-full items-center gap-1 rounded-full border border-line bg-surface px-2 py-0.5 text-xs text-ink-soft hover:border-accent hover:text-ink"
            onClick={() => onOpen(th.anchor)}
            aria-label={t('comments.chip', { point: label, count: n })}
            data-comment-chip={label}
          >
            <MessageSquare size={11} /> <span className="truncate">{label}</span> <span className="font-semibold">{n}</span>
          </button>
        );
      })}
    </div>
  );
}

/** The header's mentions button: a badge with how many, and the list (who, which dashboard, when). */
export function MentionsButton() {
  const qc = useQueryClient();
  const inbox = useQuery({ queryKey: inboxKey, queryFn: commentsApi.inbox, refetchInterval: 120_000, retry: false });
  const clear = useMutation({ mutationFn: commentsApi.clearInbox, onSuccess: () => qc.invalidateQueries({ queryKey: inboxKey }) });
  const mentions = inbox.data?.mentions ?? [];
  return (
    <Pop
      align="end"
      trigger={
        <IconButton className="relative" label={mentions.length ? t('comments.mentionsCount', { count: mentions.length }) : t('comments.mentions')}>
          <AtSign size={16} />
          {mentions.length > 0 && (
            <span aria-hidden className="pointer-events-none absolute -right-0.5 -top-0.5 rounded-full bg-accent px-1 text-xs font-bold leading-4 text-accent-ink" data-mentions-badge>
              {mentions.length > 99 ? '99+' : mentions.length}
            </span>
          )}
        </IconButton>
      }
    >
      <div className="flex flex-col gap-2 text-sm" data-mentions>
        <p className="font-semibold text-ink">{t('comments.mentions')}</p>
        {mentions.length === 0 ? (
          <p className="text-ink-soft">{t('comments.noMentions')}</p>
        ) : (
          <ul className="flex max-h-64 flex-col gap-1.5 overflow-auto">
            {mentions.map((m, i) => (
              <li key={`${m.comment}-${i}`}>
                <a className="text-accent hover:underline" href={dashboardUrl(m.path, '')}>
                  {t('comments.mentionLine', { by: m.by, title: m.title })}
                </a>
                <span className="block text-xs text-ink-faint">{when(m.at)}</span>
              </li>
            ))}
          </ul>
        )}
        {mentions.length > 0 && (
          <Button size="sm" onClick={() => clear.mutate()}>{t('comments.clearMentions')}</Button>
        )}
      </div>
    </Pop>
  );
}
