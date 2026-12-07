import { X } from 'lucide-react';
import { useState } from 'react';
import { cx, inputCls } from '@studio/common/components/ui';
import type { CondRule, ReportColumn, ReportSpec } from '@studio/common/lib/types';
import { BAR_COLORS, MAX_RULES, RULE_COLORS, SCALES, addRule, describeRule, isNumeric, removeRule, setFormat, type RuleColor } from './tableSpec';

const sel = cx(inputCls, 'h-7 px-1.5 py-0 text-xs');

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
  if (!numeric) return <p className="text-xs text-ink-soft">Formats apply to number columns.</p>;
  const full = (c.rules?.length ?? 0) >= MAX_RULES;
  return (
    <div className="space-y-2 pt-1 text-xs" aria-label={`Formats of ${c.caption}`}>
      <div className="grid grid-cols-3 gap-1">
        <select className={sel} aria-label="Number format" value={f.category} onChange={(e) => (e.target.value === 'default' ? onChange(setFormat(spec, c.id, undefined)) : setF({ category: e.target.value as typeof f.category }))}>
          <option value="default">As is</option>
          <option value="number">Number</option>
          <option value="currency">Currency</option>
          <option value="percent">Percent</option>
        </select>
        <select className={sel} aria-label="Decimals" value={f.decimals} disabled={f.category === 'default'} onChange={(e) => setF({ decimals: Number(e.target.value) })}>
          {[0, 1, 2, 3, 4].map((d) => <option key={d} value={d}>{d} decimals</option>)}
        </select>
        <select className={sel} aria-label="Scale" value={f.scale ?? 'none'} disabled={f.category === 'default'} onChange={(e) => setF({ scale: e.target.value as 'none' | 'K' | 'M' | 'B' })}>
          <option value="none">Full</option>
          <option value="K">Thousands (K)</option>
          <option value="M">Millions (M)</option>
          <option value="B">Billions (B)</option>
        </select>
      </div>
      {f.category === 'currency' && (
        <label className="flex items-center gap-1">Symbol
          <input className={cx(inputCls, 'h-7 w-16 text-xs')} maxLength={3} value={f.currencySymbol ?? '$'} aria-label="Currency symbol" onChange={(e) => setF({ currencySymbol: e.target.value.replace(/[<>"']/g, '') })} />
        </label>
      )}
      <ul className="space-y-0.5">
        {(c.rules ?? []).map((r) => (
          <li key={r.id} className="flex items-center gap-1">
            <span className="h-3 w-3 shrink-0 rounded-sm border border-line" style={{ background: r.kind === 'bar' ? r.bar?.color : r.kind === 'scale' ? `linear-gradient(90deg, ${r.scale?.low}, ${r.scale?.high})` : r.style?.background ?? r.style?.color }} />
            <span className="min-w-0 flex-1 truncate">{describeRule(r)}</span>
            <button type="button" className="rounded p-0.5 text-ink-soft hover:bg-sunken" aria-label={`Remove ${describeRule(r)}`} onClick={() => onChange(removeRule(spec, c.id, r.id))}><X size={11} /></button>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap items-center gap-1">
        <select className={cx(sel, 'w-14')} aria-label="Highlight when" value={op} onChange={(e) => setOp(e.target.value as CondRule['op'])}>
          {(['LT', 'LTE', 'GT', 'GTE', 'EQ', 'NEQ'] as const).map((o) => <option key={o} value={o}>{{ LT: '<', LTE: '≤', GT: '>', GTE: '≥', EQ: '=', NEQ: '≠' }[o]}</option>)}
        </select>
        <input className={cx(inputCls, 'h-7 w-20 text-xs')} inputMode="decimal" aria-label="Highlight value" value={value} onChange={(e) => setValue(e.target.value)} />
        <select className={cx(sel, 'w-20')} aria-label="Highlight colour" value={tone} onChange={(e) => setTone(e.target.value as RuleColor)}>
          {Object.keys(RULE_COLORS).map((k) => <option key={k} value={k}>{k[0].toUpperCase() + k.slice(1)}</option>)}
        </select>
        <button
          type="button"
          className="rounded border border-line px-1.5 py-0.5 hover:bg-sunken disabled:opacity-40"
          disabled={full || !Number.isFinite(Number(value)) || value.trim() === ''}
          onClick={() => onChange(addRule(spec, c.id, { kind: 'value', op, values: [Number(value)], style: { color: RULE_COLORS[tone].text, background: RULE_COLORS[tone].fill } }))}
        >
          Highlight
        </button>
      </div>
      <div className="flex flex-wrap gap-1">
        <select className={cx(sel, 'w-auto')} aria-label="Add a colour scale" value="" disabled={full} onChange={(e) => e.target.value && onChange(addRule(spec, c.id, { kind: 'scale', scale: { ...SCALES[e.target.value as keyof typeof SCALES] } }))}>
          <option value="">+ Colour scale…</option>
          {Object.keys(SCALES).map((k) => <option key={k} value={k}>{k}</option>)}
        </select>
        <select className={cx(sel, 'w-auto')} aria-label="Add data bars" value="" disabled={full} onChange={(e) => e.target.value && onChange(addRule(spec, c.id, { kind: 'bar', bar: { color: BAR_COLORS[e.target.value as keyof typeof BAR_COLORS] } }))}>
          <option value="">+ Data bars…</option>
          {Object.keys(BAR_COLORS).map((k) => <option key={k} value={k}>{k}</option>)}
        </select>
      </div>
    </div>
  );
}
