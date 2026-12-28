/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { Eye, History, RotateCcw } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Button, Empty, ErrorBox, Modal, Spinner, cx } from '@studio/common/components/ui';
import type { DashboardSpec } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';
import { diffDashboards, versionsApi, type SavedVersion, type VersionChange } from './versions';

/** "23 Dec 2026, 14:05" in the reader's language, or the raw text if the server sent none we can read. */
export function versionDate(v: SavedVersion): string {
  const d = v.date ? new Date(v.date) : null;
  return d && !Number.isNaN(d.getTime()) ? d.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' }) : (v.date ?? '');
}
export const versionAuthor = (v: SavedVersion) => v.author || t('history.unknownAuthor');

const versionKey = (path: string, id: string) => ['dashboard-version', path, id] as const;
export const versionsKey = (path: string) => ['dashboard-versions', path] as const;

/**
 * Version history (CWBA-163): the saved versions newest first; the chosen one's changes against the version before it,
 * with buttons to look at it (read only) and to restore it, which saves it again as the newest version.
 */
export function VersionHistory({
  open,
  onClose,
  path,
  onPreview,
  onRestore,
}: {
  open: boolean;
  onClose: () => void;
  path: string;
  onPreview: (v: SavedVersion, spec: DashboardSpec) => void;
  onRestore: (v: SavedVersion, spec: DashboardSpec) => void;
}) {
  const list = useQuery({ queryKey: versionsKey(path), queryFn: () => versionsApi.list(path), enabled: open, staleTime: 0 });
  const versions = useMemo(() => list.data?.versions ?? [], [list.data]);
  const [chosen, setChosen] = useState<string | null>(null);
  useEffect(() => {
    if (!open) setChosen(null);
  }, [open]);
  const index = Math.max(0, versions.findIndex((v) => v.id === chosen));
  const version = versions[index];
  const before = versions[index + 1];
  // a saved version never changes: read each one once
  const cur = useQuery({ queryKey: versionKey(path, version?.id ?? ''), queryFn: () => versionsApi.read(path, version!.id), enabled: open && !!version, staleTime: Infinity });
  const prev = useQuery({ queryKey: versionKey(path, before?.id ?? ''), queryFn: () => versionsApi.read(path, before!.id), enabled: open && !!before, staleTime: Infinity });
  const changes: VersionChange[] | null = cur.data && (before ? prev.data : true) ? (prev.data ? diffDashboards(prev.data, cur.data) : []) : null;

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('history.title')} description={t('history.description')} width={760}>
      {list.isLoading ? (
        <Spinner label={t('history.loading')} />
      ) : list.error ? (
        <ErrorBox error={list.error} />
      ) : !list.data?.enabled && versions.length <= 1 ? (
        <Empty icon={<History size={20} />} title={t('history.title')}>{t('history.off')}</Empty>
      ) : (
        <div className="flex min-h-[320px] gap-4 max-sm:flex-col">
          <ol aria-label={t('history.title')} className="w-60 shrink-0 space-y-0.5 overflow-auto max-sm:w-full">
            {versions.map((v, i) => (
              <li key={v.id}>
                <button
                  aria-current={i === index ? 'true' : undefined}
                  data-version-id={v.id}
                  onClick={() => setChosen(v.id)}
                  className={cx('w-full rounded-md px-2 py-1.5 text-left text-sm', i === index ? 'bg-accent-soft text-ink' : 'text-ink-soft hover:bg-sunken')}
                >
                  <span className="block font-medium text-ink">
                    {versionDate(v)}
                    {i === 0 && <span className="ml-1.5 rounded-full bg-sunken px-1.5 text-xs font-normal text-ink-soft">{t('history.current')}</span>}
                  </span>
                  <span className="block truncate text-xs">{versionAuthor(v)}{v.message ? ` · ${v.message}` : ''}</span>
                </button>
              </li>
            ))}
          </ol>
          <section aria-live="polite" className="min-w-0 flex-1">
            {version && (
              <>
                <h3 className="text-sm font-semibold text-ink">{t('history.changesIn')}</h3>
                <p className="mb-2 text-xs text-ink-faint">{t('history.by', { date: versionDate(version), author: versionAuthor(version) })}</p>
                {cur.error || prev.error ? (
                  <ErrorBox error={cur.error ?? prev.error} />
                ) : !changes ? (
                  <Spinner />
                ) : !before ? (
                  <p className="text-sm text-ink-soft">{t('history.first')}</p>
                ) : changes.length === 0 ? (
                  <p className="text-sm text-ink-soft">{t('history.noChanges')}</p>
                ) : (
                  <ul data-testid="version-changes" className="list-disc space-y-1 pl-5 text-sm text-ink">
                    {changes.map((c, i) => (
                      <li key={i} data-change={c.kind}>{c.text}</li>
                    ))}
                  </ul>
                )}
                {index > 0 && cur.data && (
                  <div className="mt-4 flex gap-2">
                    <Button size="sm" onClick={() => onPreview(version, cur.data!)}><Eye size={14} /> {t('history.preview')}</Button>
                    <Button size="sm" variant="primary" onClick={() => onRestore(version, cur.data!)}><RotateCcw size={14} /> {t('history.restore')}</Button>
                  </div>
                )}
              </>
            )}
          </section>
        </div>
      )}
    </Modal>
  );
}
