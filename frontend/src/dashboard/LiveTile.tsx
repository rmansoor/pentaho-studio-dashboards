/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { DashboardWidget } from '@studio/common/lib/types';
import { currentLocale } from '@studio/common/lib/i18n';
import { widgetsTexts as t } from '../i18n/widgets';
import { useLiveSeries, type LivePoint } from './events';

/**
 * A live tile (CWBA-159): a KPI tile fed by a live channel instead of a query. Each point the channel gets (posted to
 * studio-dashboards/api/events, e.g. by a streaming PDI transformation) is appended at once, without a query; the tile
 * shows the latest value and a sparkline of the last `points` (120 by default). Only that many are kept, so a tile left
 * open for hours does not grow. Who may watch a channel is set by the administrator (settings.xml live-channels).
 *
 * In the dashboard file: `{"type":"kpi", "live": {"channel":"orders", "points":120, "decimals":1, "unit":"/s"}}`.
 */
export interface LiveConfig {
  channel: string;
  points?: number;
  decimals?: number;
  unit?: string;
}

export const liveOf = (w: DashboardWidget): LiveConfig | undefined => {
  const l = (w as { live?: LiveConfig }).live;
  return l && typeof l.channel === 'string' && l.channel ? l : undefined;
};

const MAX_POINTS = 1000;

export function sparkPath(points: LivePoint[], width: number, height: number): string {
  if (points.length < 2) return '';
  const vs = points.map((p) => p.value);
  const lo = Math.min(...vs);
  const hi = Math.max(...vs);
  const span = hi - lo || 1;
  const step = width / (points.length - 1);
  return points.map((p, i) => `${i ? 'L' : 'M'}${(i * step).toFixed(1)},${(height - ((p.value - lo) / span) * height).toFixed(1)}`).join(' ');
}

export function LiveTile({ widget }: { widget: DashboardWidget }) {
  const live = liveOf(widget)!;
  const max = Math.min(MAX_POINTS, Math.max(2, Math.floor(live.points ?? 120)));
  const points = useLiveSeries(live.channel, max);
  const last = points[points.length - 1];
  const fmt = new Intl.NumberFormat(currentLocale(), { maximumFractionDigits: live.decimals ?? 2, minimumFractionDigits: live.decimals ?? 0 });
  return (
    <div className="flex h-full flex-col justify-center gap-1 px-3" data-live-channel={live.channel}>
      {last ? (
        <>
          <div className="text-3xl font-semibold tabular-nums text-ink" aria-live="polite">
            {fmt.format(last.value)}
            {live.unit && <span className="ml-1 text-base font-normal text-ink-soft">{live.unit}</span>}
          </div>
          <svg viewBox="0 0 200 40" preserveAspectRatio="none" className="h-10 w-full text-accent" role="img" aria-label={t('kpi.liveTrend', { count: points.length })}>
            <path d={sparkPath(points, 200, 40)} fill="none" stroke="currentColor" strokeWidth={1.5} vectorEffect="non-scaling-stroke" />
          </svg>
        </>
      ) : (
        <p className="text-sm text-ink-soft">{t('kpi.liveWaiting')}</p>
      )}
    </div>
  );
}
