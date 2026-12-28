/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { X } from 'lucide-react';
import type { DashboardSpec, DashboardWidget, ParamValue } from '@studio/common/lib/types';
import { valueText } from './params';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * The "Filtered by" bar under the dashboard header: one chip per parameter that has a value, each with its own clear
 * button, and "Clear all". Hidden when nothing is filtered. A filter set by clicking, brushing or lassoing a widget
 * names that widget, and clicking the chip outlines it (CWBA-145).
 */
export function FilterBar({ params, parameters, sourceOf, onShowSource, onClear, onClearAll }: {
  params: Record<string, ParamValue[]>;
  parameters: DashboardSpec['parameters'];
  /** The widget that set a parameter, when one did. */
  sourceOf?: (name: string) => Pick<DashboardWidget, 'id' | 'title'> | undefined;
  onShowSource?: (widgetId: string) => void;
  onClear: (name: string) => void;
  onClearAll: () => void;
}) {
  const active = Object.entries(params).filter(([, v]) => v.length);
  if (!active.length) return null;
  return (
    <div role="region" aria-label={t('filterBar.region')} className="no-print flex flex-wrap items-center gap-1.5 border-b border-line bg-surface px-4 py-1.5 text-xs">
      <span className="text-ink-soft">{t('filterBar.by')}</span>
      {active.map(([k, v]) => {
        const label = t('filterBar.chip', { label: parameters.find((p) => p.name === k)?.label ?? k, value: valueText(v) });
        const src = sourceOf?.(k);
        return (
          <span key={k} className="inline-flex items-center gap-1 rounded-full bg-accent-soft px-2 py-0.5 text-accent-strong" data-filter-chip={k}>
            {src && onShowSource ? (
              <button className="hover:underline" title={t('filterBar.setFrom', { title: src.title })} onClick={() => onShowSource(src.id)}>
                {label} <span className="text-ink-soft">{t('filterBar.from', { title: src.title })}</span>
              </button>
            ) : (
              label
            )}
            <button aria-label={t('filterBar.clear', { name: k })} onClick={() => onClear(k)}><X size={12} /></button>
          </span>
        );
      })}
      <button className="ml-1 text-ink-soft hover:text-accent" onClick={onClearAll}>{t('filterBar.clearAll')}</button>
    </div>
  );
}
