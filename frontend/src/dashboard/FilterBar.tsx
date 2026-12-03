import { X } from 'lucide-react';
import type { DashboardSpec, ParamValue } from '@studio/common/lib/types';
import { valueText } from './params';

/**
 * The "Filtered by" bar under the dashboard header: one chip per parameter that has a value, each with its own clear
 * button, and "Clear all". Hidden when nothing is filtered.
 */
export function FilterBar({ params, parameters, onClear, onClearAll }: {
  params: Record<string, ParamValue[]>;
  parameters: DashboardSpec['parameters'];
  onClear: (name: string) => void;
  onClearAll: () => void;
}) {
  const active = Object.entries(params).filter(([, v]) => v.length);
  if (!active.length) return null;
  return (
    <div role="region" aria-label="Active filters" className="no-print flex flex-wrap items-center gap-1.5 border-b border-line bg-surface px-4 py-1.5 text-xs">
      <span className="text-ink-soft">Filtered by</span>
      {active.map(([k, v]) => (
        <span key={k} className="inline-flex items-center gap-1 rounded-full bg-accent-soft px-2 py-0.5 text-accent-strong">
          {parameters.find((p) => p.name === k)?.label ?? k}: {valueText(v)}
          <button aria-label={`Clear ${k}`} onClick={() => onClear(k)}><X size={12} /></button>
        </span>
      ))}
      <button className="ml-1 text-ink-soft hover:text-accent" onClick={onClearAll}>Clear all</button>
    </div>
  );
}
