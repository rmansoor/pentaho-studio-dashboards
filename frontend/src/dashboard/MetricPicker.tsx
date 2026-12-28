/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { BadgeCheck, Plus } from 'lucide-react';
import { sortedMetrics, type Metric } from './metrics';
import { widgetsTexts as t } from '../i18n/widgets';

/**
 * The source's metrics in a chart builder (CWBA-160; on report models too, CWBA-804), certified first; Add puts one in
 * the Measures zone. {@code inUse} are the metric ids the chart already has.
 */
export function MetricPicker({ metrics, inUse: used, onAdd }: { metrics: readonly Metric[]; inUse: readonly string[]; onAdd: (m: Metric) => void }) {
  const inUse = new Set(used);
  return (
    <section className="border-t border-line p-2" aria-label={t('metrics.heading')} data-metric-picker>
      <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('metrics.heading')}</h3>
      <ul className="flex flex-col gap-0.5">
        {sortedMetrics(metrics).map((m) => (
          <li key={m.id} className="flex items-center gap-1 text-sm">
            <span className="min-w-0 flex-1 truncate" title={m.description || m.formula}>{m.name}</span>
            {m.state === 'certified' ? (
              <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-ok/10 px-1.5 text-xs text-ok"><BadgeCheck size={10} /> {t('metrics.certified')}</span>
            ) : (
              <span className="shrink-0 rounded-full border border-line px-1.5 text-xs text-ink-soft">{t('metrics.draft')}</span>
            )}
            <button type="button" className="shrink-0 rounded p-0.5 text-ink-soft hover:bg-sunken disabled:opacity-40" disabled={inUse.has(m.id)} aria-label={t('metrics.add', { name: m.name })} title={t('metrics.add', { name: m.name })} onClick={() => onAdd(m)}>
              <Plus size={14} />
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}
