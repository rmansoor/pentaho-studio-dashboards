/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { AlertTriangle } from 'lucide-react';
import { cx } from '@studio/common/components/ui';
import { freshness, useFetchedAt, useFromCache, useNow, type SourceLoad } from './freshness';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * "as of 14:03" for a widget's data (CWBA-143), turning into a warning once older than the dashboard's threshold.
 * `floating` places it in the card's corner, for cards that show no title bar.
 */
export function FreshnessBadge({ widgetId, staleAfterMinutes, load, floating }: { widgetId: string; staleAfterMinutes?: number; load?: SourceLoad; floating?: boolean }) {
  const now = useNow();
  const f = freshness(useFetchedAt(widgetId), now, staleAfterMinutes, load);
  const cached = useFromCache(widgetId);
  if (!f) return null;
  // data from the server's result cache says so (CWBA-161); its time is when the server computed it
  const label = cached ? t('freshness.cached', { label: f.label }) : f.label;
  const text = f.stale ? t('freshness.stale', { label }) : label;
  const byLoad = !!(load?.staleFromLoad && load.at);
  const title = f.stale
    ? byLoad
      ? t('freshness.staleByLoad', { title: f.title, age: f.age, limit: staleAfterMinutes })
      : t('freshness.staleByFetch', { title: f.title, age: f.age, limit: staleAfterMinutes })
    : f.title;
  const fullTitle = cached ? `${title}. ${t('freshness.cachedTitle')}` : title;
  return (
    <span
      data-freshness={f.stale ? 'stale' : 'fresh'}
      data-cached={cached ? 'true' : undefined}
      title={fullTitle}
      aria-label={fullTitle}
      className={cx(
        'inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-1.5 text-xs leading-5 tabular-nums',
        f.stale ? 'bg-[var(--hx-warning-bg,#fef3c7)] font-medium text-[var(--hx-warning-fg,#b45309)]' : 'text-ink-faint',
        floating && 'pointer-events-auto absolute bottom-1 right-1.5 z-10 bg-surface/90',
      )}
    >
      {f.stale && <AlertTriangle size={11} aria-hidden />}
      {text}
    </span>
  );
}
