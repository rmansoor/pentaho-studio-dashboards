/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useState } from 'react';
import { cx, inputCls } from '@studio/common/components/ui';
import type { DashboardWidget, ParamValue } from '@studio/common/lib/types';
import { OPEN_DATE, PERIOD_UNITS, dateValue, normalizeRange, numberValue, parseRelative, relativeRange, relativeValue, resolveValues, type PeriodUnit } from './dates';
import { clampScenario, scenarioNumber, scenarioText } from './scenario';
import { currentLocale } from '@studio/common/lib/i18n';
import { widgetsTexts as t } from '../i18n/widgets';

type Prompt = NonNullable<DashboardWidget['prompt']>;

const PRESETS: { label: 'thisMonth' | 'last3Months' | 'thisQuarter' | 'thisYear' | 'lastYear'; count: number; unit: PeriodUnit; includeCurrent: boolean }[] = [
  { label: 'thisMonth', count: 1, unit: 'month', includeCurrent: true },
  { label: 'last3Months', count: 3, unit: 'month', includeCurrent: true },
  { label: 'thisQuarter', count: 1, unit: 'quarter', includeCurrent: true },
  { label: 'thisYear', count: 1, unit: 'year', includeCurrent: true },
  { label: 'lastYear', count: 1, unit: 'year', includeCurrent: false },
];
const num = (n: number) => new Intl.NumberFormat(currentLocale()).format(n);

const chip = (on: boolean) => cx('rounded-full border px-3 py-1 text-xs font-medium', on ? 'border-accent bg-accent text-accent-ink' : 'border-line hover:bg-sunken');

/** Date, date range, relative period and number range filters, and what-if sliders. */
export function ValueControl({ prompt, value, onChange, label, fallback }: { prompt: Prompt; value: ParamValue[]; onChange: (v: ParamValue[]) => void; label: string; fallback?: ParamValue[] }) {
  switch (prompt.control) {
    case 'scenario':
      return <ScenarioSlider prompt={prompt} value={value} onChange={onChange} label={label} fallback={fallback} />;
    case 'date':
      return <DateInputs value={value} onChange={onChange} label={label} range={false} />;
    case 'dateRange':
      return <DateInputs value={value} onChange={onChange} label={label} range />;
    case 'relative':
      return <RelativeControl value={value} onChange={onChange} label={label} />;
    default:
      return <NumberRange prompt={prompt} value={value} onChange={onChange} label={label} />;
  }
}

function DateInputs({ value, onChange, label, range }: { value: ParamValue[]; onChange: (v: ParamValue[]) => void; label: string; range: boolean }) {
  const r = resolveValues(value);
  const from = r?.kind === 'dates' && !r.relative ? r.from ?? '' : '';
  const to = r?.kind === 'dates' && !r.relative ? (range ? r.to ?? '' : '') : '';
  // a range with one end filled is open at the other ("from X on" / "until Y"), not a single day
  const set = (f: string, t: string) => onChange(range ? (f || t ? [f ? dateValue(f) : OPEN_DATE, t ? dateValue(t) : OPEN_DATE] : []) : f ? [dateValue(f)] : []);
  return (
    <div className="flex h-full flex-wrap content-start items-center gap-2 p-2">
      <input type="date" className={cx(inputCls, 'w-auto')} value={from} aria-label={range ? t('value.from', { label }) : label} onChange={(e) => set(e.target.value, to)} />
      {range && (
        <>
          <span className="text-sm text-ink-soft">{t('value.to')}</span>
          <input type="date" className={cx(inputCls, 'w-auto')} value={to} min={from || undefined} aria-label={t('value.toAria', { label })} onChange={(e) => set(from, e.target.value)} />
        </>
      )}
      {(from || to) && <button className="text-xs text-ink-soft hover:text-accent" onClick={() => onChange([])}>{t('clear')}</button>}
    </div>
  );
}

function RelativeControl({ value, onChange, label }: { value: ParamValue[]; onChange: (v: ParamValue[]) => void; label: string }) {
  const cur = parseRelative(value[0]);
  const [count, setCount] = useState(cur?.count ?? 3);
  const [unit, setUnit] = useState<PeriodUnit>(cur?.unit ?? 'month');
  const [incl, setIncl] = useState(cur?.includeCurrent ?? true);
  useEffect(() => {
    if (cur) {
      setCount(cur.count);
      setUnit(cur.unit);
      setIncl(cur.includeCurrent);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value[0]?.u]);
  const apply = (c: number, u: PeriodUnit, i: boolean) => onChange([relativeValue(c, u, i)]);
  const span = cur ? relativeRange(cur) : null;
  return (
    <div className="flex h-full flex-col gap-2 overflow-auto p-2 text-sm">
      <div className="flex flex-wrap gap-1.5">
        <button className={chip(!cur)} onClick={() => onChange([])}>{t('value.allTime')}</button>
        {PRESETS.map((p) => (
          <button key={p.label} className={chip(!!cur && cur.count === p.count && cur.unit === p.unit && cur.includeCurrent === p.includeCurrent)} onClick={() => apply(p.count, p.unit, p.includeCurrent)}>{t(`value.presets.${p.label}`)}</button>
        ))}
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <select className={cx(inputCls, 'w-auto')} value={incl ? 'last' : 'prev'} aria-label={t('value.which', { label })} onChange={(e) => { setIncl(e.target.value === 'last'); apply(count, unit, e.target.value === 'last'); }}>
          <option value="last">{t('value.last')}</option>
          <option value="prev">{t('value.previous')}</option>
        </select>
        <input type="number" min={1} max={999} className={cx(inputCls, 'w-16')} value={count} aria-label={t('value.howMany', { label })} onChange={(e) => { const n = Math.max(1, Number(e.target.value) || 1); setCount(n); apply(n, unit, incl); }} />
        <select className={cx(inputCls, 'w-auto')} value={unit} aria-label={t('value.unit', { label })} onChange={(e) => { const u = e.target.value as PeriodUnit; setUnit(u); apply(count, u, incl); }}>
          {PERIOD_UNITS.map((u) => <option key={u} value={u}>{t(`value.units.${u}`)}</option>)}
        </select>
      </div>
      {span && <p className="text-xs text-ink-soft">{t(incl ? 'value.spanCurrent' : 'value.span', { from: span.from, to: span.to })}</p>}
    </div>
  );
}

/** A what-if slider (CWBA-148): one number, with the way back to the dashboard's default. */
function ScenarioSlider({ prompt, value, onChange, label, fallback }: { prompt: Prompt; value: ParamValue[]; onChange: (v: ParamValue[]) => void; label: string; fallback?: ParamValue[] }) {
  const range = normalizeRange(prompt.range);
  const preset = scenarioNumber(fallback);
  const n = clampScenario(scenarioNumber(value) ?? preset ?? Math.max(range.min, Math.min(range.max, 0)), range);
  const set = (x: number) => onChange([{ ...numberValue(x), c: scenarioText(x) }]);
  return (
    <div className="flex h-full flex-col justify-center gap-1 p-2 text-sm">
      <div className="flex items-baseline justify-between text-xs text-ink-soft">
        <span>{num(range.min)}</span>
        <output className="text-base font-semibold text-ink" aria-live="polite">{scenarioText(n)}</output>
        <span>{num(range.max)}</span>
      </div>
      <input type="range" min={range.min} max={range.max} step={range.step} value={n} aria-label={label} onChange={(e) => set(Number(e.target.value))} />
      {preset !== null && preset !== n && (
        <button className="self-center text-xs text-accent hover:underline" onClick={() => onChange([])}>{t('value.backTo', { value: scenarioText(preset) })}</button>
      )}
    </div>
  );
}

function NumberRange({ prompt, value, onChange, label }: { prompt: Prompt; value: ParamValue[]; onChange: (v: ParamValue[]) => void; label: string }) {
  const { min, max, step } = normalizeRange(prompt.range);
  const r = resolveValues(value);
  const lo = r?.kind === 'numbers' && r.from !== null ? r.from : min;
  const hi = r?.kind === 'numbers' && r.to !== null ? r.to : max;
  const set = (a: number, b: number) => onChange(a <= min && b >= max ? [] : [numberValue(Math.min(a, b)), numberValue(Math.max(a, b))]);
  const fmt = num;
  return (
    <div className="flex h-full flex-col justify-center gap-1 p-2 text-sm">
      <div className="flex justify-between text-xs text-ink-soft">
        <span>{fmt(lo)}</span>
        <span>{lo <= min && hi >= max ? t('all') : ''}</span>
        <span>{fmt(hi)}</span>
      </div>
      <input type="range" min={min} max={max} step={step} value={lo} aria-label={t('value.from', { label })} onChange={(e) => set(Number(e.target.value), hi)} />
      <input type="range" min={min} max={max} step={step} value={hi} aria-label={t('value.toAria', { label })} onChange={(e) => set(lo, Number(e.target.value))} />
    </div>
  );
}
