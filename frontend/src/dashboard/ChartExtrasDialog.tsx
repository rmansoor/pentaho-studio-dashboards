/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Plus, Trash2 } from 'lucide-react';
import { Button, Modal, inputCls } from '@studio/common/components/ui';
import type { DashboardParameter, DashboardSpec, DashboardWidget, WidgetChartExtras } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/*
 * A chart widget's extras (CWBA-168): a forecast of the next periods, reference lines and bands (a fixed number or a
 * number parameter's value, so the viewer can move a target), and the dashboard's events marked on the time axis.
 */

type Reference = NonNullable<WidgetChartExtras['references']>[number];
type Events = NonNullable<DashboardSpec['events']>;
const newId = (p: string, n: number) => `${p}${Date.now().toString(36)}${n}`;
const num = (v: string) => (v.trim() === '' || !Number.isFinite(Number(v)) ? undefined : Number(v));

/** Parameters a target can come from: numbers and what-if values. */
export const numberParameters = (params: DashboardParameter[]) => params.filter((p) => p.type === 'number' || p.type === 'scenario');

export function ChartExtrasDialog({
  widget,
  spec,
  onClose,
  onChange,
  onEvents,
}: {
  widget: DashboardWidget | null;
  spec: DashboardSpec;
  onClose: () => void;
  onChange: (extras: WidgetChartExtras | undefined) => void;
  onEvents: (events: Events | undefined) => void;
}) {
  const x = widget?.chartExtras ?? {};
  const refs = x.references ?? [];
  const events = spec.events ?? [];
  const numbers = numberParameters(spec.parameters);
  const put = (patch: Partial<WidgetChartExtras>) => {
    const next: WidgetChartExtras = { ...x, ...patch };
    if (!next.forecast?.periods) delete next.forecast;
    if (!next.references?.length) delete next.references;
    if (next.events !== false) delete next.events;
    onChange(Object.keys(next).length ? next : undefined);
  };
  const putRef = (id: string, patch: Partial<Reference>) => put({ references: refs.map((r) => (r.id === id ? { ...r, ...patch } : r)) });
  const putEvents = (next: Events) => onEvents(next.length ? next : undefined);
  return (
    <Modal
      open={!!widget}
      onOpenChange={(o) => !o && onClose()}
      title={t('extras.title', { title: widget?.title ?? '' })}
      description={t('extras.description')}
      width={640}
      footer={<Button variant="primary" onClick={onClose}>{t('extras.done')}</Button>}
    >
      <section aria-labelledby="extras-forecast" className="space-y-2">
        <h3 id="extras-forecast" className="text-sm font-semibold">{t('extras.forecast')}</h3>
        <div className="grid grid-cols-2 gap-2">
          <label className="block text-xs">
            {t('extras.periods')}
            <input type="number" min={0} max={36} className={inputCls} value={x.forecast?.periods ?? 0} onChange={(e) => put({ forecast: { ...x.forecast, periods: Math.max(0, Math.min(36, Math.round(Number(e.target.value) || 0))) } })} />
          </label>
          <label className="block text-xs">
            {t('extras.season')}
            <input type="number" min={0} max={52} className={inputCls} value={x.forecast?.season ?? 0} disabled={!x.forecast?.periods} onChange={(e) => put({ forecast: { periods: x.forecast?.periods ?? 0, season: Math.max(0, Math.round(Number(e.target.value) || 0)) || undefined } })} />
          </label>
        </div>
        <p className="text-xs text-ink-soft">{t('extras.forecastHint')}</p>
      </section>

      <section aria-labelledby="extras-references" className="mt-4 space-y-2">
        <div className="flex items-center">
          <h3 id="extras-references" className="flex-1 text-sm font-semibold">{t('extras.references')}</h3>
          <Button size="sm" onClick={() => put({ references: [...refs, { id: newId('r', refs.length), label: t('extras.target'), value: 0 }] })}><Plus size={14} /> {t('extras.addReference')}</Button>
        </div>
        {!refs.length && <p className="text-xs text-ink-soft">{t('extras.noReferences')}</p>}
        <ol className="space-y-2">
          {refs.map((r, i) => (
            <li key={r.id} className="rounded-lg border border-line p-2" data-reference-id={r.id}>
              <fieldset className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                <legend className="sr-only">{t('extras.referenceN', { n: i + 1 })}</legend>
                <label className="block text-xs">
                  {t('extras.label')}
                  <input className={inputCls} value={r.label} maxLength={60} onChange={(e) => putRef(r.id, { label: e.target.value })} />
                </label>
                <label className="block text-xs">
                  {t('extras.valueFrom')}
                  <select className={inputCls} value={r.parameter ?? ''} onChange={(e) => putRef(r.id, e.target.value ? { parameter: e.target.value, value: undefined } : { parameter: undefined, value: r.value ?? 0 })}>
                    <option value="">{t('extras.fixed')}</option>
                    {numbers.map((p) => <option key={p.name} value={p.name}>{p.label || p.name}</option>)}
                  </select>
                </label>
                {!r.parameter && (
                  <label className="block text-xs">
                    {t('extras.value')}
                    <input type="number" className={inputCls} value={r.value ?? ''} onChange={(e) => putRef(r.id, { value: num(e.target.value) })} />
                  </label>
                )}
                <label className="block text-xs">
                  {t('extras.to')}
                  <input type="number" className={inputCls} value={r.to ?? ''} onChange={(e) => putRef(r.id, { to: num(e.target.value) })} />
                </label>
                <label className="block text-xs">
                  {t('extras.color')}
                  <input type="color" className="block h-8 w-full rounded border border-line" value={r.color ?? '#b42318'} onChange={(e) => putRef(r.id, { color: e.target.value })} />
                </label>
                <div className="flex items-end justify-end sm:col-span-3">
                  <Button size="sm" variant="ghost" aria-label={t('extras.removeReference', { label: r.label })} onClick={() => put({ references: refs.filter((o) => o.id !== r.id) })}><Trash2 size={14} /> {t('extras.remove')}</Button>
                </div>
              </fieldset>
            </li>
          ))}
        </ol>
      </section>

      <section aria-labelledby="extras-events" className="mt-4 space-y-2">
        <div className="flex items-center">
          <h3 id="extras-events" className="flex-1 text-sm font-semibold">{t('extras.events')}</h3>
          <Button size="sm" onClick={() => putEvents([...events, { id: newId('e', events.length), at: '', label: '' }])}><Plus size={14} /> {t('extras.addEvent')}</Button>
        </div>
        <p className="text-xs text-ink-soft">{t('extras.eventsHint')}</p>
        <label className="flex items-center gap-2 text-xs">
          <input type="checkbox" checked={x.events !== false} onChange={(e) => put({ events: e.target.checked ? undefined : false })} />
          {t('extras.showEvents')}
        </label>
        <ol className="space-y-2">
          {events.map((ev, i) => (
            <li key={ev.id} className="grid grid-cols-[1fr_2fr_auto] items-end gap-2" data-event-id={ev.id}>
              <label className="block text-xs">
                {t('extras.at')}
                <input className={inputCls} value={ev.at} maxLength={60} onChange={(e) => putEvents(events.map((o) => (o.id === ev.id ? { ...o, at: e.target.value } : o)))} />
              </label>
              <label className="block text-xs">
                {t('extras.eventLabel')}
                <input className={inputCls} value={ev.label} maxLength={60} onChange={(e) => putEvents(events.map((o) => (o.id === ev.id ? { ...o, label: e.target.value } : o)))} />
              </label>
              <Button size="sm" variant="ghost" aria-label={t('extras.removeEvent', { n: i + 1 })} onClick={() => putEvents(events.filter((o) => o.id !== ev.id))}><Trash2 size={14} /></Button>
            </li>
          ))}
        </ol>
      </section>
    </Modal>
  );
}
