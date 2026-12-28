/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { CalendarRange, X } from 'lucide-react';
import type { ParamValue } from '@studio/common/lib/types';
import { dateValue } from './dates';
import { DEFAULT_PERIOD, PRESETS, compareLabel, presetOf, timeWindows, windowText, type Compare, type DashboardTime } from './time';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * The dashboard period bar (CWBA-147), under the header: the period every time-aware widget shows, what it is
 * compared with, and the dates both cover. Editors also set the "as of" date periods count back from, or remove it.
 */
export function TimeBar({ time, value, onValue, onCompare, edit, onAsOf, onRemove }: {
  time: DashboardTime;
  value: ParamValue[] | undefined;
  onValue: (v: ParamValue[]) => void;
  onCompare: (c: Compare | undefined) => void;
  edit?: boolean;
  onAsOf?: (asOf: string | undefined) => void;
  onRemove?: () => void;
}) {
  const vals = value?.length ? value : DEFAULT_PERIOD;
  const preset = presetOf(vals) ?? 'qtd';
  const w = timeWindows(time, vals);
  const from = vals[0]?.u.startsWith('d:') ? vals[0].u.slice(2) : w?.current.from ?? '';
  const to = vals[1]?.u.startsWith('d:') ? vals[1].u.slice(2) : w?.current.to ?? '';
  // inputCls is full width; these sit in a row
  const sel = 'h-7 rounded-md border border-line bg-surface px-1.5 text-xs text-ink outline-none focus:border-accent focus:ring-2 focus:ring-accent/20';
  return (
    <div role="region" aria-label={t('period.region')} className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-surface px-4 py-1.5 text-xs">
      <CalendarRange size={14} className="text-ink-soft" aria-hidden />
      <select
        aria-label={t('period.period')}
        className={sel}
        value={preset}
        onChange={(e) => {
          const id = e.target.value;
          if (id === 'custom') onValue(w ? [dateValue(w.current.from), dateValue(w.current.to)] : vals);
          else onValue(PRESETS.find((p) => p.id === id)!.value);
        }}
      >
        {PRESETS.map((p) => <option key={p.id} value={p.id}>{p.label()}</option>)}
        <option value="custom">{t('period.custom')}</option>
      </select>
      {preset === 'custom' && (
        <>
          <input type="date" aria-label={t('period.from')} className={sel} value={from} onChange={(e) => e.target.value && onValue([dateValue(e.target.value), dateValue(to || e.target.value)])} />
          <span className="text-ink-soft">–</span>
          <input type="date" aria-label={t('period.to')} className={sel} value={to} min={from || undefined} onChange={(e) => e.target.value && onValue([dateValue(from || e.target.value), dateValue(e.target.value)])} />
        </>
      )}
      <select aria-label={t('period.compareWith')} className={sel} value={time.compare ?? 'none'} onChange={(e) => onCompare(e.target.value === 'none' ? undefined : (e.target.value as Compare))}>
        <option value="none">{t('period.none')}</option>
        <option value="previous">{t('period.vsPrevious')}</option>
        <option value="yearAgo">{t('period.vsYearAgo')}</option>
      </select>
      {w && (
        <span className="text-ink-soft" data-period-window>
          {windowText(w.current)}
          {w.compare && time.compare ? ` · ${t('period.compared', { label: compareLabel(time.compare), window: windowText(w.compare) })}` : ''}
        </span>
      )}
      <span className="ml-auto flex items-center gap-2 text-ink-soft">
        {edit ? (
          <>
            <label className="flex items-center gap-1">
              {t('period.asOf')}
              <input type="date" aria-label={t('period.asOfLabel')} className={sel} value={time.asOf ?? ''} onChange={(e) => onAsOf?.(e.target.value || undefined)} />
            </label>
            {!time.asOf && <span>{t('period.today')}</span>}
            <button className="inline-flex items-center gap-0.5 hover:text-danger" onClick={onRemove}><X size={12} /> {t('period.remove')}</button>
          </>
        ) : (
          time.asOf && <span>{t('period.asOfView', { date: windowText({ from: time.asOf, to: time.asOf }) })}</span>
        )}
      </span>
    </div>
  );
}
