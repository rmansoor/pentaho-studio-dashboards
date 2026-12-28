/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { BadgeCheck, BarChart3, ChevronDown, ChevronRight, LayoutDashboard, Pencil, Plus, Trash2 } from 'lucide-react';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { studioUrl } from '@studio/common/lib/route';
import { Button, Field, IconButton, Modal, Select, cx, inputCls, toast } from '@studio/common/components/ui';
import { metricSource, metricsApi, sortedMetrics, useMetrics, type Metric, type MetricInput, type MetricInputColumn, type MetricUsage } from './metrics';
import { fieldsOf, isNumeric } from './tableSpec';
import { AGGS } from './modelChart';
import { widgetsTexts as t } from '../i18n/widgets';

type FormatCategory = 'default' | 'number' | 'currency' | 'percent';

interface Draft {
  id?: string;
  version?: number;
  /** On a cube (MDX), or on a report model (CWBA-804: a formula over named inputs). */
  kind: 'cube' | 'model';
  catalog: string;
  cube: string;
  domain: string;
  model: string;
  inputs: MetricInputColumn[];
  name: string;
  formula: string;
  description: string;
  category: FormatCategory;
  decimals: string;
  currencySymbol: string;
}

const EMPTY: Draft = { kind: 'cube', catalog: '', cube: '', domain: '', model: '', inputs: [], name: '', formula: '', description: '', category: 'default', decimals: '0', currencySymbol: '' };

const toDraft = (m: Metric): Draft => ({
  id: m.id,
  version: m.version,
  kind: m.kind === 'model' ? 'model' : 'cube',
  catalog: m.catalog ?? '',
  cube: m.cube ?? '',
  domain: m.domain ?? '',
  model: m.model ?? '',
  inputs: m.inputs ?? [],
  name: m.name,
  formula: m.formula,
  description: m.description,
  category: m.format?.category ?? 'default',
  decimals: String(m.format?.decimals ?? 0),
  currencySymbol: m.format?.currencySymbol ?? '',
});

/** What the form sends. Exported for tests. */
export function metricInput(d: Draft): MetricInput {
  const decimals = Math.max(0, Math.min(10, Number.parseInt(d.decimals, 10) || 0));
  const format = d.category === 'default' && decimals === 0 ? undefined : { category: d.category, decimals, ...(d.category === 'currency' && d.currencySymbol ? { currencySymbol: d.currencySymbol } : {}) };
  const onModel = d.kind === 'model';
  return {
    ...(d.id ? { version: d.version } : onModel ? { kind: 'model' as const, domain: d.domain, model: d.model } : { catalog: d.catalog, cube: d.cube }),
    ...(onModel ? { inputs: d.inputs.map((i) => ({ ...i, name: i.name.trim() })) } : {}),
    name: d.name.trim(),
    formula: d.formula.trim(),
    description: d.description.trim(),
    ...(format ? { format } : {}),
  };
}

/**
 * The metrics catalog (CWBA-160): every metric on a cube or report model (CWBA-804) the user can read, grouped by
 * source, certified first. Anyone
 * with Create Content adds drafts; the owner changes their drafts; administrators and the certifying role certify,
 * change and delete certified metrics. Texts are shown as plain text.
 */
export function MetricsDialog({ open, onClose, defaultCube }: { open: boolean; onClose: () => void; defaultCube?: { catalog: string; cube: string } }) {
  const qc = useQueryClient();
  const list = useMetrics(undefined, undefined, open);
  const settings = useQuery({ queryKey: ['metrics-settings'], queryFn: metricsApi.settings, enabled: open, staleTime: 60_000, retry: false });
  const [editing, setEditing] = useState<Draft | null>(null);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState('');
  const [roleDraft, setRoleDraft] = useState<{ certifyRole: string; checkSeconds: string } | null>(null);
  const groups = useMemo(() => {
    const by = new Map<string, Metric[]>();
    for (const m of list.data?.metrics ?? []) {
      const k = metricSource(m);
      by.set(k, [...(by.get(k) ?? []), m]);
    }
    return [...by.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([k, ms]) => [k, sortedMetrics(ms)] as const);
  }, [list.data]);

  const refresh = () => qc.invalidateQueries({ queryKey: ['metrics'] });
  const act = async (f: () => Promise<unknown>, done: string) => {
    setBusy(true);
    try {
      await f();
      toast(done);
      await refresh();
      return true;
    } catch (e) {
      toast((e as Error).message);
      if ((e as { status?: number }).status === 409) await refresh();
      return false;
    } finally {
      setBusy(false);
    }
  };
  const save = async () => {
    if (!editing) return;
    let check: Metric['check'];
    const ok = await act(async () => {
      const m = editing.id ? await metricsApi.update(editing.id, metricInput(editing)) : await metricsApi.create(metricInput(editing));
      check = m.check;
    }, t('metrics.saved'));
    if (ok) {
      if (check === 'unverified') toast(t('metrics.unverified'));
      setEditing(null);
    }
  };

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('metrics.title')} description={t('metrics.description')} width={860}
      footer={<Button onClick={onClose}>{t('metrics.close')}</Button>}>
      <div className="flex flex-col gap-3" data-metrics-dialog>
        {list.error && <p role="alert" className="text-sm text-danger">{(list.error as Error).message}</p>}
        {!editing && list.data?.canCreate && (
          <div><Button size="sm" onClick={() => setEditing({ ...EMPTY, ...(defaultCube ?? {}) })}><Plus size={14} /> {t('metrics.new')}</Button></div>
        )}
        {editing && <MetricForm draft={editing} setDraft={setEditing} busy={busy} onCancel={() => setEditing(null)} onSave={() => void save()} />}
        {!editing && list.data && !groups.length && <p className="text-sm text-ink-soft">{t('metrics.empty')}</p>}
        {!editing && groups.map(([cube, ms]) => (
          <section key={cube} aria-label={cube}>
            <h3 className="mb-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{cube}</h3>
            <ul className="divide-y divide-line rounded-md border border-line">
              {ms.map((m) => (
                <li key={m.id} className="flex flex-col gap-1 px-3 py-2 text-sm" data-metric={m.id}>
                  <div className="flex items-center gap-2">
                    <span className="font-medium text-ink">{m.name}</span>
                    {m.state === 'certified' ? (
                      <span className="inline-flex items-center gap-0.5 rounded-full bg-ok/10 px-1.5 py-0.5 text-xs text-ok" title={m.certification ? t('metrics.certifiedBy', { name: m.name, by: m.certification.by, at: m.certification.at.slice(0, 10) }) : undefined}><BadgeCheck size={10} /> {t('metrics.certified')}</span>
                    ) : (
                      <span className="rounded-full border border-line px-1.5 py-0.5 text-xs text-ink-soft">{t('metrics.draft')}</span>
                    )}
                    <span className="ml-auto flex items-center gap-1">
                      {list.data?.canCertify && (m.state === 'certified'
                        ? <Button size="sm" disabled={busy} onClick={() => void act(() => metricsApi.uncertify(m.id, m.version), t('metrics.uncertified'))}>{t('metrics.uncertify')}</Button>
                        : <Button size="sm" disabled={busy} onClick={() => void act(() => metricsApi.certify(m.id, m.version, note.trim() || undefined), t('metrics.certifiedDone'))}>{t('metrics.certify')}</Button>)}
                      {m.canEdit && <IconButton label={t('metrics.edit', { name: m.name })} onClick={() => setEditing(toDraft(m))}><Pencil size={14} /></IconButton>}
                      {m.canDelete && <IconButton label={t('metrics.remove', { name: m.name })} onClick={() => window.confirm(t('metrics.confirmRemove', { name: m.name })) && void act(() => metricsApi.remove(m.id), t('metrics.removed'))}><Trash2 size={14} /></IconButton>}
                    </span>
                  </div>
                  <code className="whitespace-pre-wrap break-all text-xs text-ink-soft">{m.formula}</code>
                  {m.description && <p className="text-xs text-ink-soft">{m.description}</p>}
                  <UsageLine metric={m} />
                  <p className="text-xs text-ink-faint">{t('metrics.ownerLine', { owner: m.owner, by: m.updatedBy, at: m.updatedAt.slice(0, 10) })}{m.certification?.note ? ` · ${m.certification.note}` : ''}</p>
                </li>
              ))}
            </ul>
          </section>
        ))}
        {!editing && list.data?.canCertify && (
          <Field label={t('metrics.noteLabel')} hint={t('metrics.noteHint')}>
            <input className={inputCls} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
          </Field>
        )}
        {!editing && settings.data?.admin && (
          <section className="rounded-md border border-line p-3" aria-label={t('metrics.settings')}>
            <h3 className="mb-2 text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('metrics.settings')}</h3>
            <div className="grid grid-cols-2 gap-3">
              <Field label={t('metrics.certifyRole')} hint={t('metrics.certifyRoleHint')}>
                <input className={inputCls} maxLength={200} value={roleDraft?.certifyRole ?? settings.data.certifyRole ?? ''} onChange={(e) => setRoleDraft({ certifyRole: e.target.value, checkSeconds: roleDraft?.checkSeconds ?? String(settings.data?.checkSeconds ?? 30) })} />
              </Field>
              <Field label={t('metrics.checkSeconds')}>
                <input className={inputCls} type="number" min={1} max={300} value={roleDraft?.checkSeconds ?? String(settings.data.checkSeconds ?? 30)} onChange={(e) => setRoleDraft({ certifyRole: roleDraft?.certifyRole ?? settings.data?.certifyRole ?? '', checkSeconds: e.target.value })} />
              </Field>
            </div>
            <Button size="sm" disabled={busy || !roleDraft} onClick={() => roleDraft && void act(async () => {
              await metricsApi.saveSettings({ certifyRole: roleDraft.certifyRole.trim(), checkSeconds: Number.parseInt(roleDraft.checkSeconds, 10) || 30 });
              setRoleDraft(null);
              await qc.invalidateQueries({ queryKey: ['metrics-settings'] });
            }, t('metrics.settingsSaved'))}>{t('metrics.saveSettings')}</Button>
          </section>
        )}
      </div>
    </Modal>
  );
}

/**
 * Where a metric is used (CWBA-803), asked for only when opened: the dashboards the reader can open, as links;
 * certifiers and administrators also see how many more there are. The server's index may be a few minutes old.
 */
function UsageLine({ metric }: { metric: Metric }) {
  const [open, setOpen] = useState(false);
  const usage = useQuery({
    queryKey: ['metric-usage', metric.id],
    queryFn: () => metricsApi.usage(metric.id),
    enabled: open,
    staleTime: 60_000,
    retry: false,
    refetchInterval: (q) => (q.state.data?.indexing ? 3000 : false),
  });
  return (
    <div className="text-xs" data-metric-usage>
      <button type="button" className="inline-flex items-center gap-1 text-accent hover:underline" aria-expanded={open} onClick={() => setOpen(!open)}>
        {open ? <ChevronDown size={12} /> : <ChevronRight size={12} />} {open ? t('metrics.usage.hide') : t('metrics.usage.show')}
      </button>
      {open && <div className="mt-1 flex flex-col gap-1 pl-4" aria-live="polite">
        {usage.isPending && <p className="text-ink-soft">{t('metrics.usage.indexing')}</p>}
        {usage.error && <p role="alert" className="text-danger">{(usage.error as Error).message}</p>}
        {usage.data && <UsageBody u={usage.data} />}
      </div>}
    </div>
  );
}

/** Exported for tests. */
export function UsageBody({ u }: { u: MetricUsage }) {
  if (u.indexing) return <p className="text-ink-soft">{t('metrics.usage.indexing')}</p>;
  const count = u.count ?? 0;
  const analyses = u.analysisCount ?? 0;
  return (
    <>
      <UsageGroup heading={count ? t('metrics.usage.count', { count }) : t('metrics.usage.none')} kind="dashboards" count={count} listed={u.dashboards ?? []} more={u.more} unchecked={u.unchecked} />
      {(analyses > 0 || !!u.analysisMore) && (
        <UsageGroup heading={t('metrics.usage.analysisCount', { count: analyses })} kind="analyses" count={analyses} listed={u.analyses ?? []} more={u.analysisMore} unchecked={u.analysisUnchecked} />
      )}
      {u.partial && <p className="text-warn">{t('metrics.usage.partial')}</p>}
      {u.asOf && <p className="text-ink-faint">{t('metrics.usage.asOf', { time: new Date(u.asOf).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) })}</p>}
    </>
  );
}

function UsageGroup({ heading, kind, count, listed, more, unchecked }: { heading: string; kind: 'dashboards' | 'analyses'; count: number; listed: { path: string; title: string }[]; more?: number; unchecked?: number }) {
  const Icon = kind === 'dashboards' ? LayoutDashboard : BarChart3;
  return (
    <div className="flex flex-col gap-0.5" data-usage-group={kind}>
      <p className="text-ink">{heading}</p>
      {listed.length > 0 && <ul className="flex flex-col gap-0.5">
        {listed.map((d) => (
          <li key={d.path}>
            <a className="inline-flex items-center gap-1 text-accent hover:underline" href={studioUrl(null, d.path, 'view')} target="_blank" rel="noreferrer" title={d.path}>
              <Icon size={12} /> {d.title}
            </a>
          </li>
        ))}
      </ul>}
      {count > listed.length && <p className="text-ink-soft">{t('metrics.usage.firstListed', { listed: listed.length })}</p>}
      {!!more && <p className="text-ink-soft" data-usage-more>{t('metrics.usage.more', { count: more })}</p>}
      {!!unchecked && <p className="text-ink-soft">{t('metrics.usage.unchecked', { count: unchecked })}</p>}
    </div>
  );
}

/** An input name the formula can use as [name]: a letter or _, then letters, digits or _. */
const INPUT_NAME = /^[A-Za-z_][A-Za-z0-9_]{0,39}$/;

/** Whether a model metric's inputs can be sent: 1 to 10, named once each, every one with a column. Exported for tests. */
export function inputsValid(inputs: readonly MetricInputColumn[]): boolean {
  const names = inputs.map((i) => i.name.trim());
  return inputs.length > 0 && inputs.length <= 10 && names.every((n) => INPUT_NAME.test(n)) && new Set(names).size === names.length && inputs.every((i) => !!i.column);
}

function MetricForm({ draft, setDraft, busy, onCancel, onSave }: { draft: Draft; setDraft: (d: Draft) => void; busy: boolean; onCancel: () => void; onSave: () => void }) {
  const onModel = draft.kind === 'model';
  const cubes = useQuery({ queryKey: ['olap-cubes'], queryFn: olapApi.cubes, enabled: !draft.id && !onModel, staleTime: 300_000, retry: false });
  const models = useQuery({ queryKey: ['meta-models'], queryFn: metaApi.models, enabled: !draft.id && onModel, staleTime: 300_000, retry: false });
  const model = useQuery({ queryKey: ['metaModel', draft.domain, draft.model], queryFn: () => metaApi.model(draft.domain, draft.model), enabled: onModel && !!draft.domain && !!draft.model, staleTime: 600_000, retry: false });
  const fields = useMemo(() => (model.data ? fieldsOf(model.data) : []), [model.data]);
  const set = (p: Partial<Draft>) => setDraft({ ...draft, ...p });
  const cubeKey = draft.catalog && draft.cube ? `${draft.catalog}\n${draft.cube}` : '';
  const modelKey = draft.domain && draft.model ? `${draft.domain}\n${draft.model}` : '';
  const setInput = (i: number, p: Partial<MetricInputColumn>) => set({ inputs: draft.inputs.map((x, j) => (j === i ? { ...x, ...p } : x)) });
  const valid = draft.name.trim() && draft.formula.trim() && (onModel ? draft.domain && draft.model && inputsValid(draft.inputs) : draft.catalog && draft.cube);
  return (
    <form className="rounded-md border border-line p-3" aria-label={draft.id ? t('metrics.editTitle') : t('metrics.new')} onSubmit={(e) => { e.preventDefault(); if (valid) onSave(); }} data-metric-form>
      {!draft.id && (
        <div className="mb-2 flex gap-3 text-sm" role="radiogroup" aria-label={t('metrics.sourceKind')}>
          {(['cube', 'model'] as const).map((k) => (
            <label key={k} className="flex items-center gap-1">
              <input type="radio" name="metric-kind" checked={draft.kind === k} onChange={() => set({ kind: k })} /> {t(k === 'cube' ? 'metrics.onCube' : 'metrics.onModel')}
            </label>
          ))}
        </div>
      )}
      <div className="grid grid-cols-2 gap-3">
        {onModel ? (
        <Field label={t('metrics.model')}>
          {draft.id ? (
            <input className={cx(inputCls, 'opacity-70')} disabled value={`${draft.domain} · ${draft.model}`} />
          ) : (
            <Select value={modelKey} onChange={(v) => { const [domain, m] = v.split('\n'); set({ domain: domain ?? '', model: m ?? '', inputs: [] }); }}
              options={[{ value: '', label: t('metrics.pickModel') }, ...(models.data ?? []).map((m) => ({ value: `${m.domain}\n${m.model}`, label: m.name || m.model })), ...(modelKey && !(models.data ?? []).some((m) => m.domain === draft.domain && m.model === draft.model) ? [{ value: modelKey, label: `${draft.domain} · ${draft.model}` }] : [])]} />
          )}
        </Field>
        ) : (
        <Field label={t('metrics.cube')}>
          {draft.id ? (
            <input className={cx(inputCls, 'opacity-70')} disabled value={`${draft.catalog} · ${draft.cube}`} />
          ) : (
            <Select value={cubeKey} onChange={(v) => { const [catalog, cube] = v.split('\n'); set({ catalog: catalog ?? '', cube: cube ?? '' }); }}
              options={[{ value: '', label: t('metrics.pickCube') }, ...(cubes.data ?? []).map((c) => ({ value: `${c.catalog}\n${c.cube}`, label: `${c.catalog} · ${c.cube}` })), ...(cubeKey && !(cubes.data ?? []).some((c) => c.catalog === draft.catalog && c.cube === draft.cube) ? [{ value: cubeKey, label: `${draft.catalog} · ${draft.cube}` }] : [])]} />
          )}
        </Field>
        )}
        <Field label={t('metrics.name')}>
          <input className={inputCls} maxLength={80} value={draft.name} onChange={(e) => set({ name: e.target.value })} />
        </Field>
      </div>
      {onModel && (
        <fieldset className="mb-2" aria-label={t('metrics.inputs')} data-metric-inputs>
          <legend className="text-xs font-medium text-ink">{t('metrics.inputs')}</legend>
          <p className="text-xs text-ink-soft">{t('metrics.inputsHint')}</p>
          <ul className="mt-1 space-y-1">
            {draft.inputs.map((inp, i) => {
              const f = fields.find((x) => x.id === inp.column);
              return (
                <li key={i} className="flex items-center gap-1">
                  <input className={cx(inputCls, 'h-7 w-32 font-mono text-xs')} aria-label={t('metrics.inputName')} maxLength={40} value={inp.name} onChange={(e) => setInput(i, { name: e.target.value })} />
                  <select className={cx(inputCls, 'h-7 flex-1 text-xs')} aria-label={t('metrics.inputColumn')} value={inp.column} onChange={(e) => { const c = fields.find((x) => x.id === e.target.value); setInput(i, { column: e.target.value, agg: c && isNumeric(c.dataType) ? inp.agg : 'COUNT' }); }}>
                    <option value="">{t('metrics.pickColumn')}</option>
                    {fields.map((c) => <option key={c.id} value={c.id}>{c.categoryName} › {c.name}</option>)}
                    {inp.column && !f && <option value={inp.column}>{inp.column}</option>}
                  </select>
                  <select className={cx(inputCls, 'h-7 w-32 text-xs')} aria-label={t('metrics.inputAgg')} value={inp.agg} onChange={(e) => setInput(i, { agg: e.target.value as MetricInputColumn['agg'] })}>
                    {AGGS.filter((a) => !f || isNumeric(f.dataType) || a.startsWith('COUNT')).map((a) => <option key={a} value={a}>{t(`metrics.aggs.${a}`)}</option>)}
                  </select>
                  <IconButton label={t('metrics.removeInput', { name: inp.name || String(i + 1) })} onClick={() => set({ inputs: draft.inputs.filter((_, j) => j !== i) })}><Trash2 size={14} /></IconButton>
                </li>
              );
            })}
          </ul>
          {draft.inputs.length < 10 && (
            <Button size="sm" type="button" disabled={!modelKey} onClick={() => set({ inputs: [...draft.inputs, { name: `v${draft.inputs.length + 1}`, column: '', agg: 'SUM' }] })}><Plus size={14} /> {t('metrics.addInput')}</Button>
          )}
        </fieldset>
      )}
      <Field label={onModel ? t('metrics.modelFormula') : t('metrics.formula')} hint={onModel ? t('metrics.modelFormulaHint') : t('metrics.formulaHint')}>
        <textarea className={cx(inputCls, 'h-20 font-mono text-xs')} maxLength={onModel ? 1000 : 4000} value={draft.formula} onChange={(e) => set({ formula: e.target.value })} />
      </Field>
      <div className="grid grid-cols-3 gap-3">
        <Field label={t('metrics.format')}>
          <Select<FormatCategory> value={draft.category} onChange={(v) => set({ category: v })}
            options={(['default', 'number', 'currency', 'percent'] as const).map((c) => ({ value: c, label: t(`metrics.formats.${c}`) }))} />
        </Field>
        <Field label={t('metrics.decimals')}>
          <input className={inputCls} type="number" min={0} max={10} value={draft.decimals} onChange={(e) => set({ decimals: e.target.value })} />
        </Field>
        {draft.category === 'currency' && (
          <Field label={t('metrics.symbol')}>
            <input className={inputCls} maxLength={5} value={draft.currencySymbol} onChange={(e) => set({ currencySymbol: e.target.value })} />
          </Field>
        )}
      </div>
      <Field label={t('metrics.descriptionLabel')}>
        <textarea className={cx(inputCls, 'h-16')} maxLength={1000} value={draft.description} onChange={(e) => set({ description: e.target.value })} />
      </Field>
      <div className="flex justify-end gap-2">
        <Button type="button" onClick={onCancel}>{t('metrics.cancel')}</Button>
        <Button type="submit" variant="primary" disabled={busy || !valid}>{busy ? t('metrics.checking') : t('metrics.save')}</Button>
      </div>
    </form>
  );
}
