/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { BadgeCheck } from 'lucide-react';
import type { AnalysisSpec, ModelChartSpec } from '@studio/common/lib/types';
import { chartMetricIds, metricIds, useMetrics, useModelMetrics, type Metric } from './metrics';
import { widgetsTexts as t } from '../i18n/widgets';

/**
 * Whether the metrics a widget shows are certified (CWBA-160): "Certified" when every one is, else "Draft metric".
 * The hover text names each metric and who certified it when. Nothing shows for a widget without metrics.
 */
export function MetricBadge({ spec }: { spec: Pick<AnalysisSpec, 'catalog' | 'cube' | 'measures'> | null | undefined }) {
  const ids = metricIds(spec);
  const list = useMetrics(spec?.catalog, spec?.cube, ids.length > 0);
  const used = ids.flatMap((id) => list.data?.metrics.filter((m) => m.id === id) ?? []);
  if (!ids.length || used.length !== ids.length) return null;
  return <Badge used={used} />;
}

/** As {@link MetricBadge}, for a chart on a report model (CWBA-804). */
export function ModelMetricBadge({ chart }: { chart: Pick<ModelChartSpec, 'source' | 'measures'> | null | undefined }) {
  const ids = chartMetricIds(chart);
  const list = useModelMetrics(chart?.source.domain, chart?.source.model, ids.length > 0);
  const used = ids.flatMap((id) => list.data?.metrics.filter((m) => m.id === id) ?? []);
  if (!ids.length || used.length !== ids.length) return null;
  return <Badge used={used} />;
}

function Badge({ used }: { used: readonly Metric[] }) {
  const draft = used.some((m) => m.state !== 'certified');
  const title = used
    .map((m) => (m.certification ? t('metrics.certifiedBy', { name: m.name, by: m.certification.by, at: m.certification.at.slice(0, 10) }) : t('metrics.draftOf', { name: m.name, owner: m.owner })))
    .join('\n');
  return (
    <span className="pointer-events-auto absolute bottom-1 right-1 z-10 flex gap-1" data-metric-badge={draft ? 'draft' : 'certified'}>
      {draft ? (
        <span className="rounded-full border border-line bg-surface px-1.5 py-0.5 text-xs text-ink-soft" title={title}>{t('metrics.draft')}</span>
      ) : (
        <span className="inline-flex items-center gap-0.5 rounded-full bg-ok/10 px-1.5 py-0.5 text-xs text-ok" title={title}><BadgeCheck size={10} /> {t('metrics.certified')}</span>
      )}
    </span>
  );
}
