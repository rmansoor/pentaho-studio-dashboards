/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { ArrowDown, ArrowUp, Filter, Group, Play, Plus, Search, X } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Button, Modal, Spinner, Toggle, cx, inputCls } from '@studio/common/components/ui';
import { metaApi } from '@studio/common/lib/api';
import type { InlineQuery, ModelChartSpec, ReportSpec } from '@studio/common/lib/types';
import { AGG_LABEL, OP_LABEL, SUMMARY_LABEL, opsFor } from '@studio/common/report/reportModel';
import { ReportTable } from '@studio/common/report/ReportView';
import { isNoAccess, useInlineTable, noAccessText } from './builder';
import { addChartField, chartProblem, chartToTable, tableToChart } from './modelChart';
import { ChartPreview, ChartSettings } from './ModelChartPanes';
import { ColumnFormat } from './TableFormats';
import {
  SUMMARIES, TABLE_CAP, addColumn, addFilter, addGroup, aggregationsFor, fieldsOf, moveColumn, parseValues, removeColumn, removeFilter, removeGroup,
  setColumn, setFilter, setGroup, setRowLimit, tableProblem, type ModelField,
} from './tableSpec';
import { buildersTexts as t, textOr } from '../i18n/builders';

/** Re-run the preview on its own after a change only while results stay this small; otherwise press Run. */
const AUTO_RUN_ROWS = 200;
const sel = cx(inputCls, 'h-7 px-1.5 py-0 text-xs');

/**
 * The table builder (CWBA-300): fields on the left, a live preview in the middle (run through the server as the user,
 * at most 500 rows), and the table's columns, groups, filters and options on the right. The definition stays in the
 * dashboard; Settings connects it to the dashboard's filters.
 */
export function TableBuilder({ open, onClose, initial, editing, onSave }: {
  open: boolean;
  onClose: () => void;
  /** A table, or a chart on the model (CWBA-305): the builder opens in that mode. */
  initial: { query: Extract<InlineQuery, { kind: 'report' }> | Extract<InlineQuery, { kind: 'chart' }>; title: string } | null;
  editing?: boolean;
  onSave: (query: InlineQuery, title: string) => void;
}) {
  const startTable = (q: NonNullable<typeof initial>['query']) => (q.kind === 'chart' ? chartToTable(q.spec) : q.spec);
  const [spec, setSpec] = useState<ReportSpec | null>(initial ? startTable(initial.query) : null);
  const [title, setTitle] = useState(initial?.title ?? '');
  const [ran, setRan] = useState<ReportSpec | null>(initial ? startTable(initial.query) : null);
  const [search, setSearch] = useState('');
  // the column whose formats are open (CWBA-307)
  const [formatting, setFormatting] = useState<string | null>(null);
  // Table or Chart over the same fields (CWBA-305): switching converts the one into the other
  const [mode, setMode] = useState<'table' | 'chart'>(initial?.query.kind === 'chart' ? 'chart' : 'table');
  const [chart, setChart] = useState<ModelChartSpec | null>(initial?.query.kind === 'chart' ? initial.query.spec : null);
  useEffect(() => {
    if (!open || !initial) return;
    setSpec(startTable(initial.query));
    setRan(startTable(initial.query));
    setTitle(initial.title);
    setSearch('');
    setMode(initial.query.kind === 'chart' ? 'chart' : 'table');
    setChart(initial.query.kind === 'chart' ? initial.query.spec : null);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, initial]);
  const toChart = () => {
    if (!spec) return;
    const c = tableToChart(spec);
    // the look chosen before stays
    setChart(chart ? { ...c, view: chart.view, options: chart.options } : c);
    setMode('chart');
  };
  const toTable = () => {
    if (!chart) return;
    const next = chartToTable(chart, spec?.options.rowLimit);
    setSpec(next);
    setRan(next);
    setMode('table');
  };
  const model = useQuery({ queryKey: ['metaModel', spec?.domain, spec?.model], queryFn: () => metaApi.model(spec!.domain, spec!.model), enabled: open && !!spec, staleTime: 10 * 60_000, retry: false });
  const fields = useMemo(() => (model.data ? fieldsOf(model.data) : []), [model.data]);
  const preview = useInlineTable(open ? ran : null, undefined, true);
  // small results follow the edits; bigger ones wait for Run
  const small = !preview.data || preview.data.rows.length <= AUTO_RUN_ROWS;
  useEffect(() => {
    if (!spec || spec === ran || !small || tableProblem(spec)) return;
    const t = setTimeout(() => setRan(spec), 400);
    return () => clearTimeout(t);
  }, [spec, ran, small]);
  if (!open || !spec || !initial) return null;

  const problem = mode === 'chart' && chart ? chartProblem(chart) : tableProblem(spec);
  const used = new Set([...spec.columns.map((c) => c.column), ...spec.groups.map((g) => g.column)]);
  const shown = fields.filter((f) => !search || `${f.name} ${f.categoryName}`.toLowerCase().includes(search.toLowerCase()));
  const byCategory = [...new Set(shown.map((f) => f.categoryName))];
  const field = (id: string) => fields.find((f) => f.id === id);
  const stale = spec !== ran;
  const save = () => {
    if (problem) return;
    const name = title || spec.title;
    const dataset = initial.query.dataset ? { dataset: initial.query.dataset } : {};
    if (mode === 'chart' && chart) onSave({ kind: 'chart', spec: { ...chart, title: name }, ...dataset }, name);
    else onSave({ kind: 'report', spec: { ...spec, title: name }, ...dataset }, name);
    onClose();
  };
  const ModeSwitch = (
    <div role="tablist" className="inline-flex rounded-md border border-line p-0.5 text-xs">
      {(['table', 'chart'] as const).map((m) => (
        <button key={m} role="tab" aria-selected={mode === m} className={cx('rounded px-2.5 py-0.5', mode === m ? 'bg-accent-soft font-medium text-ink' : 'text-ink-soft')} onClick={() => (m === 'chart' ? mode !== 'chart' && toChart() : mode !== 'table' && toTable())}>
          {m === 'table' ? t('common.table') : t('common.chart')}
        </button>
      ))}
    </div>
  );

  return (
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title={mode === 'chart' ? (editing ? t('table.editChart') : t('table.newChart')) : editing ? t('table.editTable') : t('table.newTable')}
      width={1180}
      footer={
        <>
          <label className="flex min-w-0 flex-1 items-center gap-2 text-sm">
            <span className="shrink-0 text-ink-soft">{t('common.title')}</span>
            <input className={cx(inputCls, 'h-8')} value={title} onChange={(e) => setTitle(e.target.value)} aria-label={t('common.title')} />
          </label>
          {problem && <span className="text-xs text-danger">{problem}</span>}
          <Button onClick={onClose}>{t('common.cancel')}</Button>
          <Button variant="primary" disabled={!!problem} onClick={save}>{editing ? t('common.apply') : t('common.add')}</Button>
        </>
      }
    >
      <div className="grid h-[64vh] min-h-[420px] grid-cols-1 gap-3 lg:grid-cols-[220px_minmax(0,1fr)_330px]">
        {/* fields */}
        <aside className="flex min-h-0 min-w-0 flex-col rounded-md border border-line" aria-label={t('common.fields')}>
          <label className="relative border-b border-line p-2">
            <Search size={13} className="pointer-events-none absolute left-4 top-4 text-ink-soft" />
            <input className={cx(inputCls, 'h-8 pl-7 text-sm')} placeholder={t('common.searchFields')} aria-label={t('common.searchFieldsLabel')} value={search} onChange={(e) => setSearch(e.target.value)} />
          </label>
          <div className="min-h-0 flex-1 overflow-auto p-1 text-sm">
            {model.isLoading && <Spinner label={t('table.readingModel')} />}
            {model.error && <p className="p-2 text-xs text-ink-soft">{isNoAccess(model.error) ? noAccessText(model.error) : String((model.error as Error).message)}</p>}
            {byCategory.map((cat) => (
              <section key={cat}>
                <h3 className="px-2 pb-0.5 pt-2 text-xs font-semibold uppercase tracking-wide text-ink-soft">{cat}</h3>
                <ul>
                  {shown.filter((f) => f.categoryName === cat).map((f) => (
                    <li key={f.id} className="group flex items-center gap-1 rounded px-2 py-0.5 hover:bg-sunken">
                      <button className={cx('min-w-0 flex-1 truncate text-left', used.has(f.id) && 'font-medium text-accent')} onClick={() => (mode === 'chart' && chart ? setChart(addChartField(chart, f)) : setSpec(used.has(f.id) ? spec : addColumn(spec, f)))} title={mode === 'chart' ? t('table.addToChart') : used.has(f.id) ? t('table.inTable') : t('table.addColumn')}>
                        {f.name}
                      </button>
                      <FieldActions f={f} onGroup={() => setSpec(addGroup(spec, f))} onFilter={() => setSpec(addFilter(spec, f))} />
                    </li>
                  ))}
                </ul>
              </section>
            ))}
          </div>
        </aside>

        {/* preview */}
        <section className="flex min-h-0 min-w-0 flex-col rounded-md border border-line" aria-label={t('common.preview')}>
          {mode === 'chart' && chart ? (
            <>
              <div className="flex items-center gap-2 border-b border-line px-2 py-1.5">{ModeSwitch}</div>
              <ChartPreview chart={chart} />
            </>
          ) : (
          <>
          <div className="flex items-center gap-2 border-b border-line px-2 py-1.5 text-xs text-ink-soft">
            {ModeSwitch}
            <Button size="sm" variant={stale ? 'primary' : 'ghost'} disabled={!!problem || preview.loading} onClick={() => setRan(spec)}><Play size={12} /> {t('common.run')}</Button>
            {preview.loading && <Spinner label={t('common.running')} />}
            {!preview.loading && preview.data && (
              <span className="tabular-nums">
                {preview.data.truncated ? t('table.rowsRunCut', { count: preview.data.rows.length, shown: preview.data.shown }) : t('table.rowsRun', { count: preview.data.rows.length })}
              </span>
            )}
            {stale && !preview.loading && <span className="text-accent">{t('table.changed')}</span>}
          </div>
          <div className={cx('min-h-0 flex-1 overflow-auto', preview.loading && 'opacity-60')}>
            {preview.error ? (
              <p role="alert" className="m-3 rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">{isNoAccess(preview.error) ? noAccessText(preview.error) : preview.error.message}</p>
            ) : preview.data && ran ? (
              <ReportTable compact spec={{ ...ran, options: { ...ran.options, pageSize: 0 } }} lines={preview.lines} />
            ) : (
              !preview.loading && <p className="m-3 text-sm text-ink-soft">{t('table.addThenRun')}</p>
            )}
          </div>
          </>
          )}
        </section>

        {/* the table's settings */}
        {mode === 'chart' && chart ? (
          <aside className="min-h-0 min-w-0 space-y-4 overflow-auto pr-1 text-sm" aria-label={t('table.chartSettings')}>
            <ChartSettings chart={chart} setChart={setChart} fields={fields} />
          </aside>
        ) : (
        <aside className="min-h-0 min-w-0 space-y-4 overflow-auto pr-1 text-sm" aria-label={t('table.tableSettings')}>
          <section>
            <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('table.columns')}</h3>
            {!spec.columns.length && <p className="text-xs text-ink-soft">{t('table.clickToAdd')}</p>}
            <ul className="space-y-1.5">
              {spec.columns.map((c, i) => (
                <li key={c.id} className="rounded-md border border-line p-1.5">
                  <div className="flex items-center gap-1">
                    <input className={cx(inputCls, 'h-7 min-w-0 flex-1 text-xs')} value={c.caption} aria-label={t('table.captionOf', { name: c.caption })} onChange={(e) => setSpec(setColumn(spec, c.id, { caption: e.target.value }))} />
                    <IconBtn label={t('table.moveUp')} disabled={i === 0} onClick={() => setSpec(moveColumn(spec, c.id, -1))}><ArrowUp size={12} /></IconBtn>
                    <IconBtn label={t('table.moveDown')} disabled={i === spec.columns.length - 1} onClick={() => setSpec(moveColumn(spec, c.id, 1))}><ArrowDown size={12} /></IconBtn>
                    <IconBtn label={t('table.removeName', { name: c.caption })} onClick={() => setSpec(removeColumn(spec, c.id))}><X size={12} /></IconBtn>
                  </div>
                  <div className="mt-1 grid grid-cols-3 gap-1">
                    <select className={sel} aria-label={t('table.aggregation')} value={c.aggregation} onChange={(e) => setSpec(setColumn(spec, c.id, { aggregation: e.target.value }))}>
                      {aggregationsFor(c.dataType).map((a) => <option key={a} value={a}>{a === 'NONE' ? t('table.eachRow') : textOr(`common.agg.${a}`, AGG_LABEL[a] ?? a)}</option>)}
                    </select>
                    <select className={sel} aria-label={t('table.sort')} value={c.sort ?? ''} onChange={(e) => setSpec(setColumn(spec, c.id, { sort: (e.target.value || null) as 'ASC' | 'DESC' | null }))}>
                      <option value="">{t('table.noSort')}</option>
                      <option value="ASC">{t('table.sortUp')}</option>
                      <option value="DESC">{t('table.sortDown')}</option>
                    </select>
                    <select className={sel} aria-label={t('table.total')} value={c.summary} onChange={(e) => setSpec(setColumn(spec, c.id, { summary: e.target.value as typeof c.summary }))}>
                      {SUMMARIES.map((s) => <option key={s} value={s}>{s === 'NONE' ? t('table.noTotal') : textOr(`table.summary.${s}`, `Total: ${SUMMARY_LABEL[s].toLowerCase()}`)}</option>)}
                    </select>
                  </div>
                  <button type="button" className="mt-1 text-xs text-accent hover:underline" aria-expanded={formatting === c.id} onClick={() => setFormatting(formatting === c.id ? null : c.id)}>
                    {formatting === c.id ? t('table.hideFormats') : c.format && c.rules?.length ? t('table.formatsNumberRules', { count: c.rules.length }) : c.format ? t('table.formatsNumber') : c.rules?.length ? t('table.formatsRules', { count: c.rules.length }) : t('table.formats')}
                  </button>
                  {formatting === c.id && <ColumnFormat spec={spec} column={c} onChange={setSpec} />}
                </li>
              ))}
            </ul>
          </section>

          <section>
            <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('table.groupBy')}</h3>
            <ul className="space-y-1">
              {spec.groups.map((g) => (
                <li key={g.id} className="flex items-center gap-1">
                  <span className="min-w-0 flex-1 truncate">{g.caption}</span>
                  <span className="w-24 shrink-0">
                    <select className={sel} aria-label={t('table.orderOf', { name: g.caption })} value={g.sort} onChange={(e) => setSpec(setGroup(spec, g.id, { sort: e.target.value as 'ASC' | 'DESC' }))}>
                      <option value="ASC">A → Z</option>
                      <option value="DESC">Z → A</option>
                    </select>
                  </span>
                  <IconBtn label={t('table.stopGrouping', { name: g.caption })} onClick={() => setSpec(removeGroup(spec, g.id))}><X size={12} /></IconBtn>
                </li>
              ))}
            </ul>
            <FieldSelect fields={fields.filter((f) => !spec.groups.some((g) => g.column === f.id))} placeholder={t('table.groupByPick')} onPick={(f) => setSpec(addGroup(spec, f))} />
          </section>

          <section>
            <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('table.filters')}</h3>
            <ul className="space-y-1.5">
              {spec.filters.map((f) => (
                <li key={f.id} className="rounded-md border border-line p-1.5">
                  <div className="flex items-center gap-1">
                    <span className="min-w-0 flex-1 truncate text-xs font-medium">{f.caption}</span>
                    <IconBtn label={t('table.removeFilter', { name: f.caption })} onClick={() => setSpec(removeFilter(spec, f.id))}><X size={12} /></IconBtn>
                  </div>
                  <div className="mt-1 grid grid-cols-[110px_minmax(0,1fr)] gap-1">
                    <select className={sel} aria-label={t('table.operator')} value={f.op} onChange={(e) => setSpec(setFilter(spec, f.id, { op: e.target.value as typeof f.op }))}>
                      {opsFor(field(f.column)?.dataType ?? f.dataType).map((op) => <option key={op} value={op}>{textOr(`common.op.${op}`, OP_LABEL[op] ?? op)}</option>)}
                    </select>
                    {f.op === 'IS_NULL' || f.op === 'NOT_NULL' ? <span /> : (
                      <ValuesInput spec={spec} column={f.column} values={f.values} onChange={(values) => setSpec(setFilter(spec, f.id, { values }))} />
                    )}
                  </div>
                </li>
              ))}
            </ul>
            <FieldSelect fields={fields} placeholder={t('table.filterOn')} onPick={(f) => setSpec(addFilter(spec, f))} />
          </section>

          <section className="space-y-1">
            <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('table.rows')}</h3>
            <label className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs">
              <span>{t('table.showAtMost')}</span>
              <span className="w-24"><input type="number" min={1} max={TABLE_CAP} className={cx(inputCls, 'h-7 text-xs')} value={spec.options.rowLimit} aria-label={t('table.rowLimit')} onChange={(e) => setSpec(setRowLimit(spec, Number(e.target.value)))} /></span>
              <span>{t('table.rowsUnit')}</span>
              <span className="text-ink-faint">{t('table.serverCap', { cap: TABLE_CAP })}</span>
            </label>
            <Toggle checked={spec.options.distinct} onChange={(distinct) => setSpec({ ...spec, options: { ...spec.options, distinct } })} label={t('table.distinct')} />
            <Toggle checked={spec.options.showGrandTotal} onChange={(showGrandTotal) => setSpec({ ...spec, options: { ...spec.options, showGrandTotal } })} label={t('table.grandTotal')} />
            <p className="pt-1 text-xs text-ink-soft">{t('table.connectHint')}</p>
          </section>
        </aside>
        )}
      </div>
    </Modal>
  );
}

function IconBtn({ label, onClick, disabled, children }: { label: string; onClick: () => void; disabled?: boolean; children: React.ReactNode }) {
  return (
    <button type="button" aria-label={label} title={label} disabled={disabled} onClick={onClick} className="rounded p-1 text-ink-soft hover:bg-sunken hover:text-ink disabled:opacity-30">
      {children}
    </button>
  );
}

function FieldActions({ f, onGroup, onFilter }: { f: ModelField; onGroup: () => void; onFilter: () => void }) {
  return (
    <span className="hidden shrink-0 gap-0.5 group-focus-within:flex group-hover:flex">
      <IconBtn label={t('table.groupByName', { name: f.name })} onClick={onGroup}><Group size={12} /></IconBtn>
      <IconBtn label={t('table.filterOnName', { name: f.name })} onClick={onFilter}><Filter size={12} /></IconBtn>
    </span>
  );
}

function FieldSelect({ fields, placeholder, onPick }: { fields: ModelField[]; placeholder: string; onPick: (f: ModelField) => void }) {
  return (
    <label className="mt-1 flex items-center gap-1">
      <Plus size={12} className="shrink-0 text-ink-soft" />
      <select className={sel} aria-label={placeholder} value="" onChange={(e) => { const f = fields.find((x) => x.id === e.target.value); if (f) onPick(f); }}>
        <option value="">{placeholder}</option>
        {fields.map((f) => <option key={f.id} value={f.id}>{f.categoryName} › {f.name}</option>)}
      </select>
    </label>
  );
}

/** Filter values: typed, comma-separated, with the column's own values suggested (read as the user). */
function ValuesInput({ spec, column, values, onChange }: { spec: ReportSpec; column: string; values: string[]; onChange: (v: string[]) => void }) {
  const [text, setText] = useState(values.join(', '));
  useEffect(() => setText(values.join(', ')), [values]);
  const suggest = useQuery({ queryKey: ['meta-values', spec.domain, spec.model, column], queryFn: () => metaApi.values(spec.domain, spec.model, column, undefined, 200), staleTime: 5 * 60_000, retry: false });
  const id = `values-${column}`;
  return (
    <>
      <input className={cx(inputCls, 'h-7 text-xs')} list={id} aria-label={t('table.values')} placeholder={t('table.valuesPlaceholder')} value={text} onChange={(e) => setText(e.target.value)} onBlur={() => onChange(parseValues(text))} onKeyDown={(e) => e.key === 'Enter' && onChange(parseValues(text))} />
      <datalist id={id}>{suggest.data?.values.slice(0, 200).map((v) => <option key={String(v)} value={String(v)} />)}</datalist>
    </>
  );
}
