/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQueries } from '@tanstack/react-query';
import { ListFilter, Search } from 'lucide-react';
import { useMemo, useState } from 'react';
import { Button, Modal, Spinner, cx, inputCls } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { readWidgetFile } from './prptReports';
import type { AnalysisSpec, BindingTarget, DashboardSpec, ReportSpec } from '@studio/common/lib/types';
import { hasData } from './builder';
import { addFilterFor, bindToExisting, filterCandidates, reachableWidgets, type FilterCandidate, type WidgetSource } from './filterFor';
import { buildersTexts as t } from '../i18n/builders';

const DATA = new Set(['analysis', 'kpi', 'report']);

/** The dashboard's data widgets with their cube or model metadata (CWBA-203), loaded while `enabled`. */
export function useWidgetSources(spec: DashboardSpec, enabled: boolean) {
  // saved files, and definitions kept in the dashboard (CWBA-299)
  const data = spec.widgets.filter((w) => DATA.has(w.type) && hasData(w));
  const files = useQueries({
    queries: data.map((w) => ({ queryKey: ['file', w.path], queryFn: () => readWidgetFile<AnalysisSpec | ReportSpec>(w.path!), enabled: enabled && !!w.path, staleTime: 5 * 60_000 })),
  });
  const refs = data.map((w, i) => {
    const f = (w.path ? files[i].data : w.query?.spec) as (Partial<AnalysisSpec> & Partial<ReportSpec>) | undefined;
    if (!f) return null;
    if (!w.path && w.query?.kind === 'chart') return { kind: 'meta' as const, widgetId: w.id, domain: w.query.spec.source.domain, model: w.query.spec.source.model };
    if (w.type === 'report') return f.domain && f.model ? { kind: 'meta' as const, widgetId: w.id, domain: f.domain, model: f.model } : null;
    return f.catalog && f.cube ? { kind: 'olap' as const, widgetId: w.id, catalog: f.catalog, cube: f.cube } : null;
  });
  const metas = useQueries({
    queries: refs.map((r, i) =>
      r?.kind === 'olap'
        ? { queryKey: ['cube', r.catalog, r.cube], queryFn: () => olapApi.cube(r.catalog, r.cube) as Promise<unknown>, enabled, staleTime: 10 * 60_000 }
        : r
          ? { queryKey: ['metaModel', r.domain, r.model], queryFn: () => metaApi.model(r.domain, r.model) as Promise<unknown>, enabled, staleTime: 10 * 60_000 }
          : { queryKey: ['no-source', i], queryFn: async () => null as unknown, enabled: false },
    ),
  });
  const sources = refs.flatMap((r, i) => (r && metas[i].data ? [{ ...r, meta: metas[i].data } as WidgetSource] : []));
  const loading = files.some((q) => q.isLoading) || metas.some((q) => q.isLoading);
  const failed = files.filter((q) => q.isError).length + metas.filter((q) => q.isError).length;
  return { sources, loading, failed, dataWidgets: data.length };
}

/**
 * "Add a filter for…" (CWBA-203): pick a level or column the dashboard's widgets have; see and adjust which widgets
 * it will filter; add it. Used inside the Parameters dialog and on its own from Add widget.
 */
export function FilterPicker({ spec, onAdd, onCancel }: {
  spec: DashboardSpec;
  /** `reuse`: connect the widgets to this existing parameter instead of adding a filter (CWBA-204). */
  onAdd: (c: FilterCandidate, binds: { widgetId: string; target: BindingTarget }[], reuse?: string) => void;
  onCancel?: () => void;
}) {
  const { sources, loading, failed, dataWidgets } = useWidgetSources(spec, true);
  const all = useMemo(() => filterCandidates(spec, sources), [spec, sources]);
  const [q, setQ] = useState('');
  const [chosen, setChosen] = useState<FilterCandidate | null>(null);
  const [off, setOff] = useState<Set<string>>(new Set());
  // a level or column some filter already covers: reuse that filter unless the author asks for another (CWBA-204)
  const [reuse, setReuse] = useState<string | null>(null);
  const label = (name: string) => spec.parameters.find((p) => p.name === name)?.label || name;
  const listens = (widgetId: string, name: string) => !!spec.widgets.find((w) => w.id === widgetId)?.bindings?.some((b) => b.parameter === name);
  const reach = useMemo(() => (chosen ? reachableWidgets(chosen, sources) : []), [chosen, sources]);
  const title = (id: string) => spec.widgets.find((w) => w.id === id)?.title ?? id;

  if (!dataWidgets) return <p className="text-sm text-ink-soft">{t('filter.first')}</p>;
  if (loading && !all.length) return <div className="py-6"><Spinner label={t('filter.reading')} /></div>;

  const needle = q.trim().toLowerCase();
  const shown = all.filter((c) => !needle || c.path.toLowerCase().includes(needle) || c.group.toLowerCase().includes(needle));
  const groups = [...new Set(shown.map((c) => c.group))];

  if (chosen) {
    const already = (id: string) => !!reuse && listens(id, reuse);
    const binds = reach.filter((r) => !off.has(r.widgetId) && !already(r.widgetId));
    return (
      <div aria-label={t('filter.newFilter')}>
        <div className="mb-2 text-sm">
          {(() => {
            const [before, after = ''] = t('filter.heading', { caption: '\u0000' }).split('\u0000');
            return <>{before}<span className="font-medium">{chosen.caption}</span>{after}</>;
          })()}{' '}
          <span className="text-ink-soft">{t('filter.detail', { path: chosen.path, kind: chosen.control === 'dateRange' ? t('filter.kindDateRange') : chosen.control === 'number' ? t('filter.kindNumber') : t('filter.kindList') })}</span>
        </div>
        {chosen.existing.length > 0 && (
          <fieldset className="mb-3 rounded-md border border-line p-2 text-sm" aria-label={t('filter.alreadyFiltered')}>
            <legend className="px-1 text-xs text-ink-soft">{t('filter.alreadyHas')}</legend>
            {chosen.existing.map((n) => (
              <label key={n} className="flex items-center gap-2">
                <input type="radio" name="reuse" checked={reuse === n} onChange={() => setReuse(n)} /> {t('filter.useExisting', { label: label(n) })}{label(n) !== n && <span className="text-xs text-ink-soft">({n})</span>}
              </label>
            ))}
            <label className="flex items-center gap-2">
              <input type="radio" name="reuse" checked={reuse === null} onChange={() => setReuse(null)} /> {t('filter.addSecond')}
            </label>
          </fieldset>
        )}
        <div className="mb-1 text-xs text-ink-soft">{t('filter.itFilters')}</div>
        <ul className="mb-3 space-y-1" aria-label={t('filter.widgetsItFilters')}>
          {reach.map((r) => (
            <li key={r.widgetId}>
              <label className="inline-flex items-center gap-2 text-sm">
                <input type="checkbox" disabled={already(r.widgetId)} checked={already(r.widgetId) || !off.has(r.widgetId)} onChange={(e) => setOff((s) => { const n = new Set(s); if (e.target.checked) n.delete(r.widgetId); else n.add(r.widgetId); return n; })} />
                {title(r.widgetId)}
                {already(r.widgetId) && <span className="text-xs text-ink-soft">{t('filter.alreadyBy')}</span>}
                {r.how === 'caption' && <span className="text-xs text-ink-soft">{t('filter.byName', { caption: r.target.caption })}</span>}
              </label>
            </li>
          ))}
        </ul>
        <div className="flex gap-2">
          <Button onClick={() => { setChosen(null); setOff(new Set()); setReuse(null); }}>{t('common.back')}</Button>
          <Button variant="primary" disabled={!binds.length} onClick={() => onAdd(chosen, binds.map(({ widgetId, target }) => ({ widgetId, target })), reuse ?? undefined)}>
            <ListFilter size={14} /> {reuse ? t('filter.connect') : t('filter.add')}
          </Button>
          {!binds.length && <span className="self-center text-xs text-ink-soft">{reuse ? t('filter.everyListens') : t('filter.chooseWidget')}</span>}
        </div>
      </div>
    );
  }

  return (
    <div aria-label={t('filter.whatBy')}>
      <div className="relative mb-2">
        <Search size={14} className="pointer-events-none absolute left-2 top-2.5 text-ink-faint" />
        <input autoFocus type="search" className={cx(inputCls, 'pl-7')} placeholder={t('filter.search')} aria-label={t('filter.searchLabel')} value={q} onChange={(e) => setQ(e.target.value)} />
      </div>
      {failed > 0 && <p className="mb-2 text-xs text-ink-soft">{t('filter.someFailed')}</p>}
      <div className="max-h-[50vh] overflow-auto pr-1">
        {groups.map((g) => (
          <section key={g} className="mb-2">
            <div className="sticky top-0 bg-surface py-1 text-xs font-semibold uppercase tracking-wide text-ink-soft">{g}</div>
            {shown.filter((c) => c.group === g).map((c) => (
              <button key={c.key} className="flex w-full items-center gap-2 rounded px-2 py-1 text-left text-sm hover:bg-sunken" onClick={() => { setChosen(c); setOff(new Set()); setReuse(c.existing[0] ?? null); }}>
                <span className="flex-1">{c.path}</span>
                {c.existing.length > 0 && <span className="text-xs text-ink-faint">{t('filter.filteredBy', { names: c.existing.join(', ') })}</span>}
              </button>
            ))}
          </section>
        ))}
        {!shown.length && <p className="text-sm text-ink-soft">{t('filter.noMatch', { query: q })}</p>}
      </div>
      {onCancel && <div className="mt-2"><Button onClick={onCancel}>{t('common.cancel')}</Button></div>}
    </div>
  );
}

/** The picker on its own (Add widget → Filter for…): adds the filter to the page straight away. */
export function AddFilterDialog({ open, onClose, spec, pageId, onAdded }: { open: boolean; onClose: () => void; spec: DashboardSpec; pageId: string; onAdded: (next: DashboardSpec) => void }) {
  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('filter.dialogTitle')} description={t('filter.dialogDescription')} width={620}>
      {open && (
        <FilterPicker
          spec={spec}
          onCancel={onClose}
          onAdd={(c, binds, reuse) => {
            onAdded(reuse ? bindToExisting(spec, reuse, binds) : addFilterFor(spec, c, binds, pageId).spec);
            onClose();
          }}
        />
      )}
    </Modal>
  );
}
