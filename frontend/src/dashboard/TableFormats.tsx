/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { X } from 'lucide-react';
import { useState } from 'react';
import { cx, inputCls } from '@studio/common/components/ui';
import type { CondRule, ReportColumn, ReportSpec } from '@studio/common/lib/types';
import { widgetsTexts as t } from '../i18n/widgets';
import { BAR_COLORS, MAX_RULES, RULE_COLORS, SCALES, addRule, describeRule, isNumeric, removeRule, setFormat, type RuleColor } from './tableSpec';

const sel = cx(inputCls, 'h-7 px-1.5 py-0 text-xs');

/** The names of the colour scales and bar colours (their keys stay English: they're the lists' ids). */
const SCALE_NAME = { 'Red → green': 'redGreen', 'Green → red': 'greenRed', 'White → blue': 'whiteBlue' } as const satisfies Record<keyof typeof SCALES, string>;
const BAR_NAME = { Blue: 'blue', Green: 'green', Amber: 'amber' } as const satisfies Record<keyof typeof BAR_COLORS, RuleColor>;

/**
 * A column's number format and conditional formats in the table builder (CWBA-307). Rules colour the rows the table
 * returned (the shared report table evaluates them); colours come from fixed lists.
 */
export function ColumnFormat({ spec, column: c, onChange }: { spec: ReportSpec; column: ReportColumn; onChange: (s: ReportSpec) => void }) {
  const numeric = isNumeric(c.dataType) || c.aggregation !== 'NONE';
  const f = c.format ?? { category: 'default' as const, decimals: 0 };
  const setF = (x: Partial<typeof f>) => onChange(setFormat(spec, c.id, { ...f, ...x }));
  const [op, setOp] = useState<CondRule['op']>('LT');
  const [value, setValue] = useState('0');
  const [tone, setTone] = useState<RuleColor>('red');
  if (!numeric) return <p className="text-xs text-ink-soft">{t('formats.numbersOnly')}</p>;
  const full = (c.rules?.length ?? 0) >= MAX_RULES;
  return (
    <div className="space-y-2 pt-1 text-xs" aria-label={t('formats.of', { column: c.caption })}>
      <div className="grid grid-cols-3 gap-1">
        <select className={sel} aria-label={t('formats.numberFormat')} value={f.category} onChange={(e) => (e.target.value === 'default' ? onChange(setFormat(spec, c.id, undefined)) : setF({ category: e.target.value as typeof f.category }))}>
          <option value="default">{t('formats.asIs')}</option>
          <option value="number">{t('formats.number')}</option>
          <option value="currency">{t('formats.currency')}</option>
          <option value="percent">{t('formats.percent')}</option>
        </select>
        <select className={sel} aria-label={t('formats.decimals')} value={f.decimals} disabled={f.category === 'default'} onChange={(e) => setF({ decimals: Number(e.target.value) })}>
          {[0, 1, 2, 3, 4].map((d) => <option key={d} value={d}>{t('formats.decimalsN', { count: d })}</option>)}
        </select>
        <select className={sel} aria-label={t('formats.scale')} value={f.scale ?? 'none'} disabled={f.category === 'default'} onChange={(e) => setF({ scale: e.target.value as 'none' | 'K' | 'M' | 'B' })}>
          <option value="none">{t('formats.full')}</option>
          <option value="K">{t('formats.thousands')}</option>
          <option value="M">{t('formats.millions')}</option>
          <option value="B">{t('formats.billions')}</option>
        </select>
      </div>
      {f.category === 'currency' && (
        <label className="flex items-center gap-1">{t('formats.symbol')}
          <input className={cx(inputCls, 'h-7 w-16 text-xs')} maxLength={3} value={f.currencySymbol ?? '$'} aria-label={t('formats.currencySymbol')} onChange={(e) => setF({ currencySymbol: e.target.value.replace(/[<>"']/g, '') })} />
        </label>
      )}
      <ul className="space-y-0.5">
        {(c.rules ?? []).map((r) => (
          <li key={r.id} className="flex items-center gap-1">
            <span className="h-3 w-3 shrink-0 rounded-sm border border-line" style={{ background: r.kind === 'bar' ? r.bar?.color : r.kind === 'scale' ? `linear-gradient(90deg, ${r.scale?.low}, ${r.scale?.high})` : r.style?.background ?? r.style?.color }} />
            <span className="min-w-0 flex-1 truncate">{describeRule(r)}</span>
            <button type="button" className="rounded p-0.5 text-ink-soft hover:bg-sunken" aria-label={t('removeItem', { name: describeRule(r) })} onClick={() => onChange(removeRule(spec, c.id, r.id))}><X size={11} /></button>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap items-center gap-1">
        <select className={cx(sel, 'w-14')} aria-label={t('formats.highlightWhen')} value={op} onChange={(e) => setOp(e.target.value as CondRule['op'])}>
          {(['LT', 'LTE', 'GT', 'GTE', 'EQ', 'NEQ'] as const).map((o) => <option key={o} value={o}>{{ LT: '<', LTE: '≤', GT: '>', GTE: '≥', EQ: '=', NEQ: '≠' }[o]}</option>)}
        </select>
        <input className={cx(inputCls, 'h-7 w-20 text-xs')} inputMode="decimal" aria-label={t('formats.highlightValue')} value={value} onChange={(e) => setValue(e.target.value)} />
        <select className={cx(sel, 'w-20')} aria-label={t('formats.highlightColour')} value={tone} onChange={(e) => setTone(e.target.value as RuleColor)}>
          {(Object.keys(RULE_COLORS) as RuleColor[]).map((k) => <option key={k} value={k}>{t(`formats.colors.${k}`)}</option>)}
        </select>
        <button
          type="button"
          className="rounded border border-line px-1.5 py-0.5 hover:bg-sunken disabled:opacity-40"
          disabled={full || !Number.isFinite(Number(value)) || value.trim() === ''}
          onClick={() => onChange(addRule(spec, c.id, { kind: 'value', op, values: [Number(value)], style: { color: RULE_COLORS[tone].text, background: RULE_COLORS[tone].fill } }))}
        >
          {t('formats.highlight')}
        </button>
      </div>
      <div className="flex flex-wrap gap-1">
        <select className={cx(sel, 'w-auto')} aria-label={t('formats.addScale')} value="" disabled={full} onChange={(e) => e.target.value && onChange(addRule(spec, c.id, { kind: 'scale', scale: { ...SCALES[e.target.value as keyof typeof SCALES] } }))}>
          <option value="">{t('formats.scaleOption')}</option>
          {(Object.keys(SCALES) as (keyof typeof SCALES)[]).map((k) => <option key={k} value={k}>{t(`formats.scales.${SCALE_NAME[k]}`)}</option>)}
        </select>
        <select className={cx(sel, 'w-auto')} aria-label={t('formats.addBars')} value="" disabled={full} onChange={(e) => e.target.value && onChange(addRule(spec, c.id, { kind: 'bar', bar: { color: BAR_COLORS[e.target.value as keyof typeof BAR_COLORS] } }))}>
          <option value="">{t('formats.barsOption')}</option>
          {(Object.keys(BAR_COLORS) as (keyof typeof BAR_COLORS)[]).map((k) => <option key={k} value={k}>{t(`formats.colors.${BAR_NAME[k]}`)}</option>)}
        </select>
      </div>
      {/* a small chart of the group's values in its total rows (CWBA-99 in reports, here for tables: CWBA-793) */}
      <select
        className={cx(sel, 'w-auto')}
        aria-label={t('formats.sparkline')}
        value={c.sparkline?.type ?? ''}
        onChange={(e) => {
          const type = e.target.value as '' | 'line' | 'bar';
          onChange({ ...spec, columns: spec.columns.map((x) => (x.id === c.id ? { ...x, sparkline: type ? { ...x.sparkline, type } : undefined } : x)) });
        }}
      >
        <option value="">{t('formats.sparkNone')}</option>
        <option value="line">{t('formats.sparkLine')}</option>
        <option value="bar">{t('formats.sparkBar')}</option>
      </select>
    </div>
  );
}
