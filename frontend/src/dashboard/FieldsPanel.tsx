/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { GripVertical, Hash, Layers, Search, Type, X } from 'lucide-react';
import { useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { Button, IconButton, Spinner, cx, inputCls } from '@studio/common/components/ui';
import { metaApi } from '@studio/common/lib/api';
import type { DashboardSpec, InlineQuery } from '@studio/common/lib/types';
import { isNoAccess, noAccessText } from './builder';
import { DataPicker } from './DataPicker';
import { FIELD_MIME, type DraggedField } from './fieldStart';
import { useWidgetSources } from './FilterPicker';
import { fieldsOf, isNumeric } from './tableSpec';
import { buildersTexts as t } from '../i18n/builders';

type Source = { kind: 'cube'; catalog: string; cube: string; name: string } | { kind: 'model'; domain: string; model: string; name: string; dataset?: { id: string; name: string } };

const sourceOf = (q: InlineQuery, title: string): Source =>
  q.kind === 'analysis'
    ? { kind: 'cube', catalog: q.spec.catalog, cube: q.spec.cube, name: q.dataset?.name ?? q.spec.cube }
    : q.kind === 'report'
      ? { kind: 'model', domain: q.spec.domain, model: q.spec.model, name: q.dataset?.name ?? (q.spec.modelName || title), dataset: q.dataset }
      : { kind: 'model', domain: q.spec.source.domain, model: q.spec.source.model, name: q.dataset?.name ?? (q.spec.source.modelName || title), dataset: q.dataset };

/**
 * Drag to start (CWBA-306): a panel beside the dashboard listing one source's fields, read as the user. Dragging a
 * field onto the page starts a widget there with a sensible view (DashboardApp's grid takes the drop).
 */
export function FieldsPanel({ open, onClose, spec }: { open: boolean; onClose: () => void; spec: DashboardSpec }) {
  const { sources } = useWidgetSources(spec, open);
  const used: Source[] = useMemo(
    () => sources.map((s) => (s.kind === 'olap' ? { kind: 'cube' as const, catalog: s.catalog, cube: s.cube, name: s.cube } : { kind: 'model' as const, domain: s.domain, model: s.model, name: s.model })),
    [sources],
  );
  const [chosen, setChosen] = useState<Source | null>(null);
  const [picking, setPicking] = useState(false);
  const [q, setQ] = useState('');
  const source = chosen ?? used[0] ?? null;
  const cube = useCubeMeta(source?.kind === 'cube' ? source.catalog : undefined, source?.kind === 'cube' ? source.cube : undefined);
  const model = useQuery({ queryKey: ['metaModel', source?.kind === 'model' ? source.domain : null, source?.kind === 'model' ? source.model : null], queryFn: () => metaApi.model((source as Extract<Source, { kind: 'model' }>).domain, (source as Extract<Source, { kind: 'model' }>).model), enabled: open && source?.kind === 'model', staleTime: 10 * 60_000, retry: false });
  if (!open) return null;

  type Item = { key: string; label: string; group: string; icon: 'measure' | 'level' | 'number' | 'text'; field: DraggedField };
  const items: Item[] = [];
  if (source?.kind === 'cube' && cube.data) {
    cube.data.measures.forEach((m) => items.push({ key: m.uniqueName, label: m.caption, group: t('fields.measures'), icon: 'measure', field: { kind: 'measure', catalog: source.catalog, cube: source.cube, measure: m.uniqueName } }));
    cube.data.dimensions.forEach((d) => d.hierarchies.forEach((h) => h.levels.forEach((l) => items.push({ key: l.uniqueName, label: l.caption, group: d.caption, icon: 'level', field: { kind: 'level', catalog: source.catalog, cube: source.cube, level: l.uniqueName } }))));
  }
  if (source?.kind === 'model' && model.data) {
    fieldsOf(model.data).forEach((f) => items.push({ key: f.id, label: f.name, group: f.categoryName, icon: isNumeric(f.dataType) ? 'number' : 'text', field: { kind: 'column', domain: source.domain, model: source.model, column: f.id, ...(source.dataset ? { dataset: source.dataset } : {}) } }));
  }
  const shown = items.filter((i) => !q || i.label.toLowerCase().includes(q.toLowerCase()));
  const groups = [...new Set(shown.map((i) => i.group))];
  const error = cube.error ?? model.error;
  const Icon = { measure: Hash, number: Hash, level: Layers, text: Type };

  return createPortal(
    <div className="fixed inset-y-0 right-0 z-30 flex w-[min(300px,90vw)] flex-col border-l border-line bg-surface shadow-xl" role="complementary" aria-label={t('common.fields')}>
      <div className="flex h-11 shrink-0 items-center gap-2 border-b border-line px-3">
        <span className="flex-1 text-sm font-semibold">{t('common.fields')}</span>
        <IconButton label={t('common.close')} onClick={onClose}><X size={16} /></IconButton>
      </div>
      <div className="space-y-2 border-b border-line p-3">
        <p className="text-xs text-ink-soft">{t('fields.hint')}</p>
        <div className="flex gap-1">
          <select className={cx(inputCls, 'h-8 min-w-0 flex-1 text-sm')} aria-label={t('fields.data')} value={source ? JSON.stringify(source) : ''} onChange={(e) => setChosen(e.target.value ? (JSON.parse(e.target.value) as Source) : null)}>
            {!source && <option value="">{t('fields.noData')}</option>}
            {[...(chosen && !used.some((u) => JSON.stringify(u) === JSON.stringify(chosen)) ? [chosen] : []), ...used].map((s) => <option key={JSON.stringify(s)} value={JSON.stringify(s)}>{s.name}</option>)}
          </select>
          <Button size="sm" onClick={() => setPicking(true)}>{t('fields.other')}</Button>
        </div>
        <label className="relative block">
          <Search size={13} className="pointer-events-none absolute left-2.5 top-2.5 text-ink-soft" />
          <input className={cx(inputCls, 'h-8 pl-7 text-sm')} placeholder={t('common.searchFields')} aria-label={t('common.searchFieldsLabel')} value={q} onChange={(e) => setQ(e.target.value)} />
        </label>
      </div>
      <div className="min-h-0 flex-1 overflow-auto p-2 text-sm">
        {(cube.isLoading || model.isLoading) && <Spinner label={t('fields.reading')} />}
        {error && <p className="p-2 text-xs text-ink-soft">{isNoAccess(error) ? noAccessText(error) : (error as Error).message}</p>}
        {!source && <p className="p-2 text-xs text-ink-soft">{t('fields.chooseData')}</p>}
        {groups.map((g) => (
          <section key={g}>
            <h3 className="px-1 pb-0.5 pt-2 text-xs font-semibold uppercase tracking-wide text-ink-soft">{g}</h3>
            <ul>
              {shown.filter((i) => i.group === g).map((i) => {
                const I = Icon[i.icon];
                return (
                  <li
                    key={i.key}
                    draggable
                    data-rgl-draggable
                    data-field={i.label}
                    onDragStart={(e) => {
                      e.dataTransfer.setData(FIELD_MIME, JSON.stringify(i.field));
                      e.dataTransfer.setData('text/plain', i.label);
                      e.dataTransfer.effectAllowed = 'copy';
                    }}
                    className="flex cursor-grab items-center gap-1.5 rounded px-1 py-1 hover:bg-sunken"
                    title={t('fields.drag')}
                  >
                    <GripVertical size={12} className="shrink-0 text-ink-faint" />
                    <I size={13} className={cx('shrink-0', i.icon === 'measure' || i.icon === 'number' ? 'text-accent' : 'text-ink-soft')} />
                    <span className="min-w-0 flex-1 truncate">{i.label}</span>
                  </li>
                );
              })}
            </ul>
          </section>
        ))}
      </div>
      <DataPicker open={picking} pickOnly onClose={() => setPicking(false)} spec={spec} onPick={(query, title) => setChosen(sourceOf(query, title))} />
    </div>,
    document.body,
  );
}
