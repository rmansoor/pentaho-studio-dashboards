import { DndContext, DragOverlay, PointerSensor, useSensor, useSensors, type DragEndEvent, type DragStartEvent } from '@dnd-kit/core';
import { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { describeFilter } from '@studio/common/analyzer/describe';
import { FieldList, LayoutPanel } from '@studio/common/analyzer/FieldPanels';
import { removeLevel, removeMeasure, setLevelSort, setMeasureSort, type DragItem, type Zone } from '@studio/common/analyzer/fields';
import { useAnalysisResult, useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { Button, Modal, Spinner, Toggle, cx, inputCls, toast, type MenuItem } from '@studio/common/components/ui';
import { CHART_TYPES, PALETTES } from '@studio/common/lib/chart';
import type { AnalysisSpec, ChartType, InlineQuery } from '@studio/common/lib/types';
import { NO_ACCESS, inlineChartRunner, isNoAccess } from './builder';
import { applyDrop } from './cubeDrop';
import { cubeShape } from './fieldStart';
import { SuggestedViews } from './SuggestedViews';

const sel = cx(inputCls, 'h-8 text-sm');

/**
 * The chart builder for cubes (CWBA-303): Analytics Studio's field list and layout (shared through studio-common),
 * a preview run through the server as the user (checked against the cube, at most 1,000 points for a chart or 5,000
 * cells for a pivot table), and the chart's type, palette, legend and labels. Table and Chart switch the view without
 * touching the fields. The definition stays in the dashboard.
 */
export function ChartBuilder({ open, onClose, initial, editing, onSave }: {
  open: boolean;
  onClose: () => void;
  initial: { query: Extract<InlineQuery, { kind: 'analysis' }>; title: string } | null;
  editing?: boolean;
  onSave: (query: InlineQuery, title: string) => void;
}) {
  const [spec, setSpec] = useState<AnalysisSpec | null>(initial?.query.spec ?? null);
  const [title, setTitle] = useState(initial?.title ?? '');
  const [dragging, setDragging] = useState<string | null>(null);
  // the chart type to come back to from Table: the user's last choice, not the starting one
  const [lastChart, setLastChart] = useState<ChartType>('column');
  useEffect(() => {
    if (!open || !initial) return;
    setSpec(initial.query.spec);
    setTitle(initial.title);
    setLastChart(initial.query.spec.view !== 'table' ? initial.query.spec.view : 'column');
  }, [open, initial]);
  const meta = useCubeMeta(open ? spec?.catalog : undefined, open ? spec?.cube : undefined);
  const run = useMemo(() => (spec ? inlineChartRunner(spec) : undefined), [spec]);
  // the server's cap differs by view (a pivot table may show more), so the view is part of the cache key
  const res = useAnalysisResult(open ? spec : null, meta.data, undefined, true, run, spec?.view === 'table' ? 'inline-pivot' : 'inline-chart');
  const sensors = useSensors(useSensor(PointerSensor, { activationConstraint: { distance: 5 } }));
  if (!open || !spec || !initial) return null;

  const set = (f: (s: AnalysisSpec) => AnalysisSpec) => setSpec((s) => (s ? f(s) : s));
  const drop = (item: DragItem, zone: Zone, index?: number) => {
    const r = applyDrop(spec, item, zone, index);
    setSpec(r.spec);
    if (r.message) toast(r.message);
  };
  const onDragEnd = (e: DragEndEvent) => {
    setDragging(null);
    const item = e.active.data.current as DragItem | undefined;
    const over = e.over?.data.current as { zone?: Zone; before?: DragItem } | undefined;
    if (!item || !over) return;
    if (over.zone) drop(item, over.zone);
    else if (over.before && 'index' in over.before) drop(item, over.before.from as Zone, over.before.index);
  };
  const onDragStart = (e: DragStartEvent) => {
    const item = e.active.data.current as DragItem;
    setDragging(item.from === 'list' ? (item.kind === 'level' ? item.level.caption : item.measure.caption) : item.kind === 'level' ? spec[item.from as 'rows' | 'columns']?.[item.index]?.caption ?? '' : spec.measures[item.index]?.caption ?? '');
  };
  const measureCaption = (u: string) => meta.data?.measures.find((m) => m.uniqueName === u)?.caption ?? u;
  const levelMenu = (level: string, axis: 'rows' | 'columns'): MenuItem[] => {
    const lf = spec[axis].find((l) => l.level === level);
    return [
      { label: 'Sort A → Z', checked: lf?.sort === 'ASC', onSelect: () => set((s) => setLevelSort(s, level, 'ASC')) },
      { label: 'Sort Z → A', checked: lf?.sort === 'DESC', onSelect: () => set((s) => setLevelSort(s, level, 'DESC')) },
      ...(lf?.sort ? [{ label: 'Clear sort', onSelect: () => set((s) => setLevelSort(s, level, null)) }] : []),
    ];
  };
  const measureMenu = (id: string): MenuItem[] => {
    const m = spec.measures.find((x) => x.id === id);
    return [
      { label: 'Sort largest first', checked: m?.sort === 'DESC', onSelect: () => set((s) => setMeasureSort(s, id, 'DESC')) },
      { label: 'Sort smallest first', checked: m?.sort === 'ASC', onSelect: () => set((s) => setMeasureSort(s, id, 'ASC')) },
      ...(m?.sort ? [{ label: 'Clear sort', onSelect: () => set((s) => setMeasureSort(s, id, null)) }] : []),
    ];
  };
  const chart = spec.view !== 'table';
  const options = spec.options;
  const setOptions = (o: Partial<AnalysisSpec['options']>) => set((s) => ({ ...s, options: { ...s.options, ...o } }));
  const save = () => {
    if (!spec.measures.length) return;
    onSave({ ...initial.query, spec: { ...spec, title: title || spec.title, exec: undefined } }, title || spec.title);
    onClose();
  };
  const error = meta.error ?? res.buildError ?? res.queryError;

  return (
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title={editing ? 'Edit chart' : 'New chart'}
      width={1180}
      footer={
        <>
          <label className="flex min-w-0 flex-1 items-center gap-2 text-sm">
            <span className="shrink-0 text-ink-soft">Title</span>
            <input className={cx(inputCls, 'h-8')} value={title} onChange={(e) => setTitle(e.target.value)} aria-label="Title" />
          </label>
          {!spec.measures.length && <span className="text-xs text-danger">Add at least one measure.</span>}
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" disabled={!spec.measures.length} onClick={save}>{editing ? 'Apply' : 'Add'}</Button>
        </>
      }
    >
      <DndContext sensors={sensors} onDragStart={onDragStart} onDragEnd={onDragEnd} onDragCancel={() => setDragging(null)}>
        <div className="grid h-[64vh] min-h-[420px] grid-cols-1 gap-3 lg:grid-cols-[230px_minmax(0,1fr)_280px]">
          <aside className="min-h-0 min-w-0 overflow-auto rounded-md border border-line" aria-label="Fields">
            {meta.isLoading && <Spinner label="Reading the cube…" />}
            {meta.data && <FieldList meta={meta.data} spec={spec} onAdd={(item, zone) => drop(item, zone)} />}
          </aside>
          <section className="flex min-h-0 min-w-0 flex-col rounded-md border border-line" aria-label="Preview">
            <div className="flex items-center gap-2 border-b border-line px-2 py-1.5 text-xs text-ink-soft">
              <div role="tablist" className="inline-flex rounded-md border border-line p-0.5">
                {(['table', 'chart'] as const).map((t) => (
                  <button
                    key={t}
                    role="tab"
                    aria-selected={t === 'table' ? !chart : chart}
                    className={cx('rounded px-2.5 py-0.5', (t === 'table' ? !chart : chart) ? 'bg-accent-soft font-medium text-ink' : '')}
                    onClick={() => set((s) => ({ ...s, view: t === 'table' ? 'table' : s.view === 'table' ? lastChart : s.view }))}
                  >
                    {t === 'table' ? 'Table' : 'Chart'}
                  </button>
                ))}
              </div>
              {res.loading && <Spinner label="Running…" />}
              {!res.loading && res.model && <span>run as you{res.truncated ? ` · cut at ${typeof res.truncated === 'number' ? res.truncated.toLocaleString() : 'the cap'} ${chart ? 'points' : 'cells'}; narrow it with fewer levels or filters` : ''}</span>}
            </div>
            <div className={cx('relative min-h-0 flex-1 p-2', res.loading && 'opacity-60')}>
              {error ? (
                <p role="alert" className="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">{isNoAccess(error) ? NO_ACCESS : (error as Error).message}</p>
              ) : res.model ? (
                <AnalysisView compact model={res.model} view={spec.view} options={options} />
              ) : (
                !res.loading && <p className="text-sm text-ink-soft">Drag a measure and a level onto the layout.</p>
              )}
            </div>
          </section>
          <aside className="flex min-h-0 min-w-0 flex-col gap-3 overflow-auto pr-1 text-sm" aria-label="Chart settings">
            <div className="shrink-0 [&>div]:h-auto [&>div]:overflow-visible [&>div]:p-0">
            <LayoutPanel
              spec={spec}
              chartMode={chart}
              levelMenu={levelMenu}
              measureMenu={measureMenu}
              filterMenu={(id) => [{ label: 'Remove', onSelect: () => set((s) => ({ ...s, filters: s.filters.filter((f) => f.id !== id) })) }]}
              onRemoveLevel={(l) => set((s) => removeLevel(s, l))}
              onRemoveMeasure={(id) => set((s) => removeMeasure(s, id))}
              onRemoveFilter={(id) => set((s) => ({ ...s, filters: s.filters.filter((f) => f.id !== id) }))}
              filterLabel={(id) => { const f = spec.filters.find((x) => x.id === id); return f ? describeFilter(f, measureCaption) : ''; }}
            />
            </div>
            {chart && (
              <section className="space-y-2" aria-label="Look">
                <h3 className="text-[11px] font-semibold uppercase tracking-wide text-ink-soft">Look</h3>
                <SuggestedViews shape={cubeShape(spec, meta.data)} current={spec.view} onPick={(v) => { setLastChart(v); set((s) => ({ ...s, view: v })); }} />
                <label className="block text-xs">Chart type
                  <select className={sel} value={spec.view} onChange={(e) => { const v = e.target.value as ChartType; setLastChart(v); set((s) => ({ ...s, view: v })); }} aria-label="Chart type">
                    {CHART_TYPES.filter((c) => c.id !== 'table').map((c) => <option key={c.id} value={c.id}>{c.label}</option>)}
                  </select>
                </label>
                <label className="block text-xs">Colours
                  <select className={sel} value={options.palette} onChange={(e) => setOptions({ palette: e.target.value })} aria-label="Colours">
                    {Object.keys(PALETTES).map((p) => <option key={p} value={p}>{p[0].toUpperCase() + p.slice(1)}</option>)}
                  </select>
                </label>
                <label className="block text-xs">Legend
                  <select className={sel} value={options.legend} onChange={(e) => setOptions({ legend: e.target.value as AnalysisSpec['options']['legend'] })} aria-label="Legend">
                    <option value="top">Top</option>
                    <option value="right">Right</option>
                    <option value="bottom">Bottom</option>
                    <option value="none">None</option>
                  </select>
                </label>
                <Toggle checked={options.dataLabels} onChange={(dataLabels) => setOptions({ dataLabels })} label="Show values on the chart" />
              </section>
            )}
            <p className="text-xs text-ink-soft">To have the dashboard’s filters narrow this chart, use the widget’s Settings after adding it.</p>
          </aside>
        </div>
        {createPortal(<DragOverlay>{dragging ? <div className="rounded-md bg-accent px-2 py-1 text-xs text-white shadow">{dragging}</div> : null}</DragOverlay>, document.body)}
      </DndContext>
    </Modal>
  );
}
