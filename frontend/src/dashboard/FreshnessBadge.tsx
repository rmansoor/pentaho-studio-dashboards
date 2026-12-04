import { AlertTriangle } from 'lucide-react';
import { cx } from '@studio/common/components/ui';
import { freshness, useFetchedAt, useNow, type SourceLoad } from './freshness';

/**
 * "as of 14:03" for a widget's data (CWBA-143), turning into a warning once older than the dashboard's threshold.
 * `floating` places it in the card's corner, for cards that show no title bar.
 */
export function FreshnessBadge({ widgetId, staleAfterMinutes, load, floating }: { widgetId: string; staleAfterMinutes?: number; load?: SourceLoad; floating?: boolean }) {
  const now = useNow();
  const f = freshness(useFetchedAt(widgetId), now, staleAfterMinutes, load);
  if (!f) return null;
  const text = f.stale ? `Stale · ${f.label}` : f.label;
  const byLoad = !!(load?.staleFromLoad && load.at);
  const title = f.stale
    ? byLoad
      ? `${f.title}: the source was loaded ${f.age} ago, more than the dashboard’s ${staleAfterMinutes} min limit. Refreshing won’t help until the source is loaded again.`
      : `${f.title}: ${f.age} old, more than the dashboard’s ${staleAfterMinutes} min limit. Refresh the widget for current data.`
    : f.title;
  return (
    <span
      data-freshness={f.stale ? 'stale' : 'fresh'}
      title={title}
      aria-label={title}
      className={cx(
        'inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-1.5 text-[11px] leading-5 tabular-nums',
        f.stale ? 'bg-[var(--hx-warning-bg,#fef3c7)] font-medium text-[var(--hx-warning-fg,#b45309)]' : 'text-ink-faint',
        floating && 'pointer-events-auto absolute bottom-1 right-1.5 z-10 bg-surface/90',
      )}
    >
      {f.stale && <AlertTriangle size={11} aria-hidden />}
      {text}
    </span>
  );
}
