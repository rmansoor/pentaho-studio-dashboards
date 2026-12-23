import { BadgeCheck, Plus } from 'lucide-react';
import type { MeasureField } from '@studio/common/lib/types';
import { sortedMetrics, type Metric } from './metrics';
import { widgetsTexts as t } from '../i18n/widgets';

/** The cube's metrics in the chart builder (CWBA-160), certified first; Add puts one in the Measures zone. */
export function MetricPicker({ metrics, used, onAdd }: { metrics: readonly Metric[]; used: readonly MeasureField[]; onAdd: (m: Metric) => void }) {
  const inUse = new Set(used.flatMap((m) => (m.metric ? [m.metric] : [])));
  return (
    <section className="border-t border-line p-2" aria-label={t('metrics.heading')} data-metric-picker>
      <h3 className="mb-1 text-[11px] font-semibold uppercase tracking-wide text-ink-soft">{t('metrics.heading')}</h3>
      <ul className="flex flex-col gap-0.5">
        {sortedMetrics(metrics).map((m) => (
          <li key={m.id} className="flex items-center gap-1 text-sm">
            <span className="min-w-0 flex-1 truncate" title={m.description || m.formula}>{m.name}</span>
            {m.state === 'certified' ? (
              <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-ok/10 px-1.5 text-[10px] text-ok"><BadgeCheck size={10} /> {t('metrics.certified')}</span>
            ) : (
              <span className="shrink-0 rounded-full border border-line px-1.5 text-[10px] text-ink-soft">{t('metrics.draft')}</span>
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
