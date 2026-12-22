import { useQuery } from '@tanstack/react-query';
import { Plus, X } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { FileDialog } from '@studio/common/components/FileDialog';
import { Button, Field, Modal, Select, Toggle, cx, inputCls } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { ChartTypeSelect } from '@studio/common/components/ChartTypeSelect';
import { chartMeasures } from '@studio/common/lib/chart';
import type { AnalysisSpec, BindingTarget, ContentParamMapping, KpiConfig, WidgetLink, ChartType, DashboardSpec, DashboardWidget, PromptControl, PromptSource, ReportSpec, WidgetBinding } from '@studio/common/lib/types';
import { narrowingProblem, paramSources, wouldCycle } from './cascade';
import { isAnalysis, isReport } from './links';
import { isValueControl, normalizeRange, rangeProblem } from './dates';
import { embedDecision, useEmbedHosts } from './embed';
import { hasParameterDefinition, loadContentParams } from './contentParams';
import { REFRESH_CHOICES, refreshLabel } from './refresh';
import { kpiProblem, timeLevels } from './kpi';
import { modelChartMeasures } from './modelChart';
import { bindingWarnings } from './params';
import { useSpecFile, useWidgetSpec } from './widgets';
import { hasData } from './builder';
import { assistantApi } from './assistant';
import { newContainer, setTabs } from './pages';

/** All levels of a cube or all columns of a model, as binding targets. */
function useTargets(widget: DashboardWidget) {
  // a chart on a model (CWBA-305) binds to the model's columns, like a table
  const modelChart = !widget.path && widget.query?.kind === 'chart' ? widget.query.spec.source : null;
  const an = useWidgetSpec<AnalysisSpec>((widget.type === 'analysis' || widget.type === 'kpi') && !modelChart ? widget : {});
  const rp = useWidgetSpec<ReportSpec>(widget.type === 'report' ? widget : {});
  const meta = useCubeMeta(an.data?.catalog, an.data?.cube);
  const src = modelChart ?? (rp.data ? { domain: rp.data.domain, model: rp.data.model } : null);
  const model = useQuery({ queryKey: ['metaModel', src?.domain, src?.model], queryFn: () => metaApi.model(src!.domain, src!.model), enabled: !!src });
  return useMemo<BindingTarget[]>(() => {
    if (meta.data)
      return meta.data.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels.map((l) => ({ kind: 'olapLevel' as const, level: l.uniqueName, hierarchy: h.uniqueName, caption: `${d.caption} › ${l.caption}` }))));
    if (model.data)
      return model.data.categories.flatMap((c) => c.columns.map((col) => ({ kind: 'metaColumn' as const, column: col.id, category: c.id, caption: `${c.name} › ${col.name}`, dataType: col.dataType })));
    return [];
  }, [meta.data, model.data]);
}

/** "Show as": the saved view or another one; a type that can't show the widget's measures says so (CWBA-417). */
function ViewSelect({ w, onChange }: { w: DashboardWidget; onChange: (v: ChartType | null) => void }) {
  const model = !w.path && w.query?.kind === 'chart' ? w.query.spec : null;
  const file = useWidgetSpec<AnalysisSpec>(model ? {} : w);
  const meta = useCubeMeta(file.data?.catalog, file.data?.cube);
  return (
    <ChartTypeSelect<ChartType | ''>
      table
      extra={[{ value: '', label: 'As saved' }]}
      value={w.viewOverride ?? ''}
      current={model ? model.view : file.data?.view}
      measures={model ? modelChartMeasures(model) : file.data ? chartMeasures(file.data, meta.data) : []}
      onChange={(v) => onChange(v || null)}
    />
  );
}

const targetKey = (t: BindingTarget) => (t.kind === 'olapLevel' ? `o|${t.level}` : `m|${t.column}`);

export function WidgetSettings({
  open,
  onClose,
  widget,
  dashboard,
  onSave,
}: {
  open: boolean;
  onClose: () => void;
  widget: DashboardWidget | null;
  dashboard: DashboardSpec;
  onSave: (w: DashboardWidget, dependsOn?: string[]) => void;
}) {
  const [w, setW] = useState<DashboardWidget | null>(widget);
  const [pick, setPick] = useState(false);
  const [deps, setDeps] = useState<string[]>([]);
  useEffect(() => {
    if (!open) return;
    setW(widget);
    setDeps(dashboard.parameters.find((p) => p.name === widget?.prompt?.parameter)?.dependsOn ?? []);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, widget]);
  if (!w) return null;
  const patch = (p: Partial<DashboardWidget>) => setW({ ...w, ...p });
  const exts = w.type === 'analysis' || w.type === 'kpi' ? ['xview'] : w.type === 'report' ? ['xtable', 'prpt'] : [];
  const paramNames = [...new Set([...dashboard.parameters.map((p) => p.name), ...(w.bindings ?? []).map((b) => b.parameter), w.linkParameter ?? '', w.prompt?.parameter ?? '', ...(w.contentParams ?? []).map((m) => m.parameter)].filter(Boolean))];

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title="Widget settings" width={620} footer={<><Button onClick={onClose}>Cancel</Button><Button variant="primary" onClick={() => { onSave(w, w.type === 'prompt' ? deps : undefined); onClose(); }}>Apply</Button></>}>
      <div className="grid grid-cols-[1fr_auto] items-end gap-3">
        <Field label="Title"><input className={inputCls} value={w.title} onChange={(e) => patch({ title: e.target.value })} /></Field>
        <div className="pb-3"><Toggle checked={w.showTitle} onChange={(showTitle) => patch({ showTitle })} label="Show title" /></div>
      </div>

      {w.query && !w.path && (
        <Field label="Data" hint="Built in this dashboard. Use Edit data… on the widget's menu to change it.">
          <input className={inputCls} readOnly value={w.query.dataset?.name ?? (w.query.kind === 'report' ? w.query.spec.modelName || w.query.spec.model : w.query.kind === 'chart' ? w.query.spec.source.modelName || w.query.spec.source.model : w.query.spec.cube)} />
        </Field>
      )}
      {(w.type === 'analysis' || w.type === 'kpi' || w.type === 'report' || w.type === 'embed') && !(w.query && !w.path) && (
        <Field label={w.type === 'embed' ? 'Repository content (any Pentaho file)' : 'Source file'}>
          <div className="flex gap-2">
            <input className={cx(inputCls, 'font-mono text-xs')} readOnly value={w.path ?? ''} placeholder="Not chosen" />
            <Button onClick={() => setPick(true)}>Browse…</Button>
            {w.path && <Button variant="ghost" onClick={() => patch({ path: undefined })}>Clear</Button>}
          </div>
        </Field>
      )}
      {w.type === 'embed' && !w.path && <EmbedUrlField url={w.url ?? ''} onChange={(url) => patch({ url })} />}
      {w.type === 'embed' && w.path && <ContentParamSettings w={w} patch={patch} paramNames={paramNames} dashboard={dashboard} />}
      {w.type === 'analysis' && (
        <Field label="Show as">
          <ViewSelect w={w} onChange={(viewOverride) => patch({ viewOverride })} />
        </Field>
      )}
      {w.type === 'analysis' && <InsightFields insight={w.insight} onChange={(insight) => patch({ insight })} />}
      {w.type === 'text' && <Field label="Text" hint="Supports # headings, **bold**, *italic*, - lists, and {parameter} values."><textarea className={cx(inputCls, 'h-40 py-2')} value={w.text ?? ''} onChange={(e) => patch({ text: e.target.value })} /></Field>}
      {w.type === 'section' && (
        <>
          <p className="mb-2 text-xs text-ink-soft">A heading across the page. Viewers can fold it to hide the widgets below it, down to the next section.</p>
          <Toggle checked={!!w.collapsed} onChange={(collapsed) => patch({ collapsed: collapsed || undefined })} label="Start folded" />
        </>
      )}
      {w.type === 'container' && <ContainerSettings w={w} patch={patch} />}
      {w.type === 'prompt' && <PromptSettings w={w} patch={patch} paramNames={paramNames} />}
      {w.type === 'kpi' && hasData(w) && <KpiSettings w={w} patch={patch} />}
      {w.type === 'prompt' && w.prompt && <NarrowedBy w={w} dashboard={dashboard} deps={deps} setDeps={setDeps} />}
      {(w.type === 'analysis' || w.type === 'kpi' || w.type === 'report') && hasData(w) && <BindingSettings w={w} patch={patch} paramNames={paramNames} dashboard={dashboard} />}
      {(w.type === 'analysis' || w.type === 'report') && hasData(w) && <LinkSettings w={w} patch={patch} paramNames={paramNames} />}
      {(w.type === 'analysis' || w.type === 'kpi' || w.type === 'report' || w.type === 'embed') && (
        <Field label="Auto refresh" hint="Re-runs only this widget. The whole-dashboard interval is in the toolbar.">
          <Select
            value={String(w.refreshSeconds ?? 0)}
            onChange={(v) => patch({ refreshSeconds: Number(v) || undefined })}
            options={[...new Set([...REFRESH_CHOICES, w.refreshSeconds ?? 0])].sort((x, y) => x - y).map((n) => ({ value: String(n), label: refreshLabel(n) }))}
          />
        </Field>
      )}
      <FileDialog open={pick} onOpenChange={setPick} mode="open" extensions={exts} title="Choose file" onChoose={(p) => { setPick(false); patch({ path: p, query: undefined, title: w.title.startsWith('New ') ? p.split('/').pop()!.replace(/\.[^.]+$/, '') : w.title }); }} />
    </Modal>
  );
}

/**
 * A parameter choice (CWBA-203): the dashboard's parameters in a list, or "New parameter…" to name one. Typing a name
 * is the exception, so nobody has to remember what exists.
 */
function ParamInput({ value, onChange, names }: { value: string; onChange: (v: string) => void; names: string[] }) {
  const [naming, setNaming] = useState(false);
  const known = names.filter(Boolean);
  if (naming || (value && !known.includes(value)) || !known.length) {
    return (
      <span className="flex items-center gap-1">
        <input className={cx(inputCls, 'font-mono text-xs')} autoFocus={naming} aria-label="New parameter name" value={value} onChange={(e) => onChange(e.target.value.replace(/[^\w-]/g, ''))} placeholder="new parameter name, e.g. territory" />
        {known.length > 0 && (
          <button className="whitespace-nowrap text-xs text-accent hover:underline" onClick={() => { setNaming(false); onChange(known[0]); }}>Pick existing</button>
        )}
      </span>
    );
  }
  return (
    <select className={inputCls} aria-label="Parameter" value={value} onChange={(e) => { if (e.target.value === '\u0000new') { setNaming(true); onChange(''); } else onChange(e.target.value); }}>
      {!value && <option value="">Choose…</option>}
      {known.map((n) => <option key={n} value={n}>{n}</option>)}
      <option value={'\u0000new'}>New parameter…</option>
    </select>
  );
}

function BindingSettings({ w, patch, paramNames, dashboard }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void; paramNames: string[]; dashboard: DashboardSpec }) {
  const targets = useTargets(w);
  const bindings = w.bindings ?? [];
  const warnings = bindingWarnings({ ...dashboard, widgets: dashboard.widgets.map((x) => (x.id === w.id ? w : x)) }, w);
  const upd = (i: number, b: Partial<WidgetBinding>) => patch({ bindings: bindings.map((x, j) => (j === i ? { ...x, ...b } : x)) });
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <div className="mb-1 text-sm font-medium">Interactions</div>
      <p className="mb-2 text-xs text-ink-soft">Listen: filter this widget when a parameter changes. Publish: clicking a row, member or chart point sets a parameter.</p>
      {bindings.map((b, i) => (
        <div key={i} className="mb-2 grid grid-cols-[1fr_1.4fr_auto] items-center gap-2">
          <ParamInput value={b.parameter} onChange={(parameter) => upd(i, { parameter })} names={paramNames} />
          <select className={inputCls} value={targetKey(b.target)} onChange={(e) => { const t = targets.find((x) => targetKey(x) === e.target.value); if (t) upd(i, { target: t }); }} aria-label="Filters field">
            {!targets.some((t) => targetKey(t) === targetKey(b.target)) && <option value={targetKey(b.target)}>{b.target.caption}</option>}
            {targets.map((t) => <option key={targetKey(t)} value={targetKey(t)}>{t.caption}</option>)}
          </select>
          <button aria-label="Remove" className="text-ink-faint hover:text-danger" onClick={() => patch({ bindings: bindings.filter((_, j) => j !== i) })}><X size={14} /></button>
          {(b.match === 'key' || warnings.some((x) => x.index === i)) && (
            <div className="col-span-3 -mt-1 flex flex-wrap items-center gap-2 pl-1 text-xs">
              <label className="flex items-center gap-1.5 whitespace-nowrap text-ink-soft">
                Match values from {b.target.kind === 'olapLevel' ? 'reports' : 'cubes'} by
                <select className={cx(inputCls, 'h-7 w-auto py-0 text-xs')} value={b.match ?? 'caption'} aria-label="Match values by"
                  onChange={(e) => upd(i, { match: e.target.value === 'key' ? 'key' : undefined })}>
                  <option value="caption">caption</option>
                  <option value="key">key</option>
                </select>
              </label>
              {warnings.filter((x) => x.index === i).map((x) => (
                <p key={x.text} role="note" className="basis-full text-[var(--hx-warning-fg,#b45309)]">{x.text}</p>
              ))}
            </div>
          )}
        </div>
      ))}
      <Button size="sm" variant="ghost" disabled={!targets.length} onClick={() => patch({ bindings: [...bindings, { parameter: paramNames[0] ?? 'param1', target: targets[0] }] })}><Plus size={14} /> Listen to a parameter</Button>
      <div className="mt-3 grid grid-cols-[auto_1fr] items-center gap-2">
        <span className="text-sm">On click, set</span>
        <ParamInput value={w.linkParameter ?? ''} onChange={(v) => patch({ linkParameter: v || null })} names={paramNames} />
      </div>
      {w.linkParameter && w.type !== 'report' && (
        <p className="mt-1 text-xs text-ink-soft">Shift-click adds more points. On charts, the brush tools (top right) select a range, an area or a lasso; a range of periods filters by its dates.</p>
      )}
    </div>
  );
}

function PromptSettings({ w, patch, paramNames }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void; paramNames: string[] }) {
  const p = w.prompt ?? { parameter: paramNames[0] ?? 'param1', control: 'dropdown' as PromptControl, multi: false, source: { type: 'static', values: [] } as PromptSource };
  const set = (x: Partial<typeof p>) => patch({ prompt: { ...p, ...x } });
  const cubes = useQuery({ queryKey: ['cubes'], queryFn: olapApi.cubes, enabled: p.source.type === 'olap' });
  const models = useQuery({ queryKey: ['metaModels'], queryFn: metaApi.models, enabled: p.source.type === 'meta' });
  const src = p.source;
  const meta = useCubeMeta(src.type === 'olap' ? src.catalog : undefined, src.type === 'olap' ? src.cube : undefined);
  const model = useQuery({ queryKey: ['metaModel', src.type === 'meta' ? src.domain : '', src.type === 'meta' ? src.model : ''], queryFn: () => metaApi.model((src as { domain: string }).domain, (src as { model: string }).model), enabled: src.type === 'meta' && !!src.domain });
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <div className="grid grid-cols-3 gap-2">
        <Field label="Sets parameter"><ParamInput value={p.parameter} onChange={(parameter) => set({ parameter })} names={paramNames} /></Field>
        <Field label="Control"><Select value={p.control} onChange={(control) => set({ control, ...(isValueControl(control) ? { multi: false, source: { type: 'static', values: [] } } : {}) })} options={[{ value: 'dropdown', label: 'Drop-down' }, { value: 'list', label: 'List' }, { value: 'radio', label: 'Radio buttons' }, { value: 'buttons', label: 'Button bar' }, { value: 'checkbox', label: 'Check boxes' }, { value: 'text', label: 'Text box' }, { value: 'date', label: 'Date' }, { value: 'dateRange', label: 'Date range' }, { value: 'relative', label: 'Relative period' }, { value: 'number', label: 'Number range' }, { value: 'scenario', label: 'What-if slider' }]} /></Field>
        {!isValueControl(p.control) && <div className="pt-5"><Toggle checked={p.multi || p.control === 'checkbox'} onChange={(multi) => set({ multi })} label="Several values" /></div>}
      </div>
      {isValueControl(p.control) && (
        <p className="mb-2 text-xs text-ink-soft">
          {p.control === 'scenario'
            ? `Sets one number for scenarios. In an analysis, use it in a calculated measure's formula as Param("${p.parameter || 'name'}", 0), where 0 is the value when the analysis runs on its own; for example [Measures].[Sales] * (1 + Param("${p.parameter || 'name'}", 0) / 100).`
            : p.control === 'number'
            ? 'Filters report columns bound to this parameter with a from–to range. On a report that totals the column, the range applies to the totals.'
            : 'Filters bound report date columns, and analysis time levels that have a date format (year, quarter, month or day).'}
        </p>
      )}
      {(p.control === 'number' || p.control === 'scenario') && (
        <div className="grid grid-cols-3 gap-2">
          {(['min', 'max', 'step'] as const).map((k) => (
            <Field key={k} label={k === 'min' ? 'Lowest' : k === 'max' ? 'Highest' : 'Step'}>
              <input type="number" className={cx(inputCls, rangeProblem(p.range) && 'border-danger')} value={p.range?.[k] ?? ''} placeholder={k === 'max' ? '100' : k === 'step' ? '1' : '0'}
                onChange={(e) => set({ range: { min: 0, max: 100, step: 1, ...p.range, [k]: e.target.value === '' || !Number.isFinite(Number(e.target.value)) ? undefined : Number(e.target.value) } })} />
            </Field>
          ))}
          {rangeProblem(p.range) && <p className="col-span-3 -mt-2 text-xs text-danger">{rangeProblem(p.range)} Until then the slider uses {(() => { const n = normalizeRange(p.range); return `${n.min} to ${n.max}, step ${n.step}`; })()}.</p>}
        </div>
      )}
      {!isValueControl(p.control) && (<>
      <Field label="Values come from">
        <Select value={src.type} onChange={(t) => set({ source: t === 'static' ? { type: 'static', values: [] } : t === 'olap' ? { type: 'olap', catalog: '', cube: '', level: '', hierarchy: '' } : { type: 'meta', domain: '', model: '', column: '', category: '' } })} options={[{ value: 'olap', label: 'A cube level' }, { value: 'meta', label: 'A report model column' }, { value: 'static', label: 'A fixed list' }]} />
      </Field>
      {src.type === 'static' && <Field label="Values (one per line)"><textarea className={cx(inputCls, 'h-24 py-2')} value={src.values.join('\n')} onChange={(e) => set({ source: { type: 'static', values: e.target.value.split('\n').map((s) => s.trim()).filter(Boolean) } })} /></Field>}
      {src.type === 'olap' && (
        <div className="grid grid-cols-2 gap-2">
          <Field label="Cube"><select className={inputCls} value={`${src.catalog}|${src.cube}`} onChange={(e) => { const [catalog, cube] = e.target.value.split('|'); set({ source: { ...src, catalog, cube, level: '', hierarchy: '' } }); }}><option value="|">Choose…</option>{cubes.data?.map((c) => <option key={`${c.catalog}|${c.cube}`} value={`${c.catalog}|${c.cube}`}>{c.catalog} · {c.cube}</option>)}</select></Field>
          <Field label="Level"><select className={inputCls} value={src.level} onChange={(e) => { const h = meta.data?.dimensions.flatMap((d) => d.hierarchies).find((x) => x.levels.some((l) => l.uniqueName === e.target.value)); set({ source: { ...src, level: e.target.value, hierarchy: h?.uniqueName ?? '' } }); }}><option value="">Choose…</option>{meta.data?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels.map((l) => <option key={l.uniqueName} value={l.uniqueName}>{d.caption} › {l.caption}</option>)))}</select></Field>
        </div>
      )}
      {src.type === 'meta' && (
        <div className="grid grid-cols-2 gap-2">
          <Field label="Model"><select className={inputCls} value={`${src.domain}|${src.model}`} onChange={(e) => { const [domain, m] = e.target.value.split('|'); set({ source: { ...src, domain, model: m, column: '', category: '' } }); }}><option value="|">Choose…</option>{models.data?.map((m) => <option key={`${m.domain}|${m.model}`} value={`${m.domain}|${m.model}`}>{m.name}</option>)}</select></Field>
          <Field label="Column"><select className={inputCls} value={src.column} onChange={(e) => { const cat = model.data?.categories.find((c) => c.columns.some((x) => x.id === e.target.value)); set({ source: { ...src, column: e.target.value, category: cat?.id ?? '' } }); }}><option value="">Choose…</option>{model.data?.categories.flatMap((c) => c.columns.map((col) => <option key={col.id} value={col.id}>{c.name} › {col.name}</option>))}</select></Field>
        </div>
      )}
      </>)}
    </div>
  );
}

function EmbedUrlField({ url, onChange }: { url: string; onChange: (url: string) => void }) {
  const hosts = useEmbedHosts();
  const d = url.trim() && hosts ? embedDecision(url, hosts, window.location.origin) : null;
  const hint =
    d?.kind === 'blocked' ? d.reason
      : d?.kind === 'sandboxed' ? 'Shown in a sandbox: it can run scripts but can’t reach this dashboard or your session. The site must allow being framed.'
        : 'Must allow being shown in a frame.';
  return (
    <Field label="…or web address" hint={hint}>
      <input className={cx(inputCls, d?.kind === 'blocked' && 'border-danger')} value={url} onChange={(e) => onChange(e.target.value)} placeholder="https://" aria-invalid={d?.kind === 'blocked' || undefined} />
    </Field>
  );
}

/** Cascading: which other filters narrow this filter's values. */
function NarrowedBy({ w, dashboard, deps, setDeps }: { w: DashboardWidget; dashboard: DashboardSpec; deps: string[]; setDeps: (d: string[]) => void }) {
  const p = w.prompt!;
  // this widget's unsaved source counts, so the check follows edits made in the dialog
  const sources = { ...paramSources(dashboard), [p.parameter]: p.source };
  const others = [...new Set([...dashboard.parameters.map((x) => x.name), ...Object.keys(sources)])].filter((n) => n !== p.parameter && sources[n]);
  if (p.source.type === 'static' || isValueControl(p.control)) return null;
  const label = (n: string) => dashboard.parameters.find((x) => x.name === n)?.label || n;
  return (
    <Field label="Narrowed by" hint="Show only values that go with what is chosen in these filters. Choices that no longer fit are cleared.">
      {others.length ? (
        <div className="flex flex-col gap-1">
          {others.map((n) => {
            const problem = narrowingProblem(p.source, sources[n]) ?? (wouldCycle(dashboard, p.parameter, n) ? `It already depends on ${label(p.parameter)}.` : null);
            const on = deps.includes(n);
            return (
              <label key={n} className={cx('flex items-center gap-2 text-sm', problem && !on && 'text-ink-faint')}>
                <input type="checkbox" checked={on} disabled={!!problem && !on} onChange={() => setDeps(on ? deps.filter((d) => d !== n) : [...deps, n])} />
                <span>{label(n)}</span>
                {problem && <span className={cx('text-xs', on ? 'text-danger' : 'text-ink-faint')}>{problem}</span>}
              </label>
            );
          })}
        </div>
      ) : (
        <p className="text-sm text-ink-faint">Add another filter to this dashboard first.</p>
      )}
    </Field>
  );
}

/** KPI tile: measure, time level, comparison, sparkline and status thresholds (CWBA-139). */
function KpiSettings({ w, patch }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void }) {
  const file = useWidgetSpec<AnalysisSpec>(w);
  const meta = useCubeMeta(file.data?.catalog, file.data?.cube);
  const levels = useMemo(() => timeLevels(meta.data), [meta.data]);
  const k: KpiConfig = w.kpi ?? { measure: '' };
  const set = (x: Partial<KpiConfig>) => patch({ kpi: { ...k, ...x } });
  // a new tile starts from the analysis's first measure and its first time level
  useEffect(() => {
    if (w.kpi?.measure || !meta.data || !file.data) return;
    const first = file.data.measures.find((m) => m.kind === 'base' && m.base)?.base ?? meta.data.measures[0]?.uniqueName;
    // the finest time level (months over quarters over years) makes the most useful latest-period tile
    const t = [...levels].filter((l) => l.level.dateFormat).sort((x, y) => y.level.depth - x.level.depth)[0];
    if (first) patch({ kpi: { measure: first, compareLevel: t?.level.uniqueName, compare: t ? 'yearAgo' : 'none', sparkline: !!t, thresholds: { good: 0, warn: -5 } } });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [meta.data, file.data]);
  const problem = w.kpi?.measure ? kpiProblem(k, meta.data) : null;
  const num = (v: string) => (v === '' || !Number.isFinite(Number(v)) ? undefined : Number(v));
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <div className="mb-1 text-sm font-medium">KPI tile</div>
      <div className="grid grid-cols-2 gap-2">
        <Field label="Measure">
          <select className={inputCls} value={k.measure} onChange={(e) => set({ measure: e.target.value })}>
            <option value="">Choose…</option>
            {meta.data?.measures.map((m) => <option key={m.uniqueName} value={m.uniqueName}>{m.caption}</option>)}
          </select>
        </Field>
        <Field label="Label"><input className={inputCls} value={k.label ?? ''} placeholder="Measure name" onChange={(e) => set({ label: e.target.value || undefined })} /></Field>
        <Field label="Latest period of" hint="The tile shows the latest period with data. Without a level it shows the total.">
          <select className={inputCls} value={k.compareLevel ?? ''} onChange={(e) => set({ compareLevel: e.target.value || undefined })}>
            <option value="">No time level (total)</option>
            {levels.map((l) => <option key={l.level.uniqueName} value={l.level.uniqueName}>{l.caption}</option>)}
          </select>
        </Field>
        <Field label="Compare with">
          <Select value={k.compare ?? 'none'} onChange={(compare) => set({ compare })} options={[{ value: 'none', label: 'Nothing' }, { value: 'previous', label: 'Previous period' }, { value: 'yearAgo', label: 'Same period a year earlier' }, { value: 'target', label: 'A target' }]} />
        </Field>
        {k.compare === 'target' && <Field label="Target"><input type="number" className={inputCls} value={k.target ?? ''} onChange={(e) => set({ target: num(e.target.value) })} /></Field>}
      </div>
      <div className="flex flex-wrap gap-4">
        <Toggle checked={!!k.sparkline} onChange={(sparkline) => set({ sparkline })} label="Sparkline (last 12 periods)" />
        <Toggle checked={k.higherIsBetter !== false} onChange={(v) => set({ higherIsBetter: v })} label="Higher is better" />
      </div>
      {k.compare && k.compare !== 'none' && (
        <div className="mt-2 grid grid-cols-2 gap-2">
          <Field label="Green at change of at least (%)"><input type="number" className={inputCls} value={k.thresholds?.good ?? ''} onChange={(e) => { const good = num(e.target.value); set({ thresholds: good === undefined ? undefined : { good, warn: Math.min(k.thresholds?.warn ?? good, good) } }); }} /></Field>
          <Field label="Amber at change of at least (%)" hint="Below that it is red. Leave green empty for no colours."><input type="number" className={inputCls} value={k.thresholds?.warn ?? ''} disabled={!k.thresholds} onChange={(e) => { const warn = num(e.target.value); if (k.thresholds && warn !== undefined) set({ thresholds: { good: k.thresholds.good, warn: Math.min(warn, k.thresholds.good) } }); }} /></Field>
        </div>
      )}
      {problem && <p className="mt-1 text-xs text-danger">{problem}</p>}
    </div>
  );
}

/** A container's look and its tabs (CWBA-150). Widgets go in from their own menu (Move into…). */
function ContainerSettings({ w, patch }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void }) {
  const c = w.container ?? newContainer();
  const [text, setText] = useState(() => c.tabs.map((t) => t.title).join('\n'));
  return (
    <>
      <Field label="Show as">
        <Select value={c.style} onChange={(style) => patch({ container: { ...c, style: style as 'card' | 'tabs' } })} options={[{ value: 'card', label: 'A card (one set of widgets)' }, { value: 'tabs', label: 'Tabs' }]} />
      </Field>
      {c.style === 'tabs' && (
        <Field label="Tabs (one per line)" hint="Renaming keeps each tab's widgets. Widgets on a removed tab move to the first tab.">
          <textarea className={cx(inputCls, 'h-24 py-2')} value={text} onChange={(e) => { setText(e.target.value); patch({ container: setTabs(c, e.target.value.split('\n')) }); }} />
        </Field>
      )}
      <p className="text-xs text-ink-soft">Put widgets in it from their menu: <b>Move into {w.title}</b>.</p>
    </>
  );
}

/**
 * Narrative insight (CWBA-153): a caption under the chart from facts computed from its data, worded by a template or,
 * when the widget assistant is on, by the language model (its numbers are checked against the facts).
 */
function InsightFields({ insight, onChange }: { insight: DashboardWidget['insight']; onChange: (i: DashboardWidget['insight']) => void }) {
  const status = useQuery({ queryKey: ['assistant-status'], queryFn: assistantApi.status, staleTime: 60_000 });
  const on = !!insight?.show;
  return (
    <div className="pb-3">
      <Toggle checked={on} onChange={(show) => onChange(show ? { ...insight, show } : undefined)} label="Show an insight under the chart" />
      {on && status.data?.insights && (
        <div className="mt-1 pl-1">
          <Toggle checked={insight?.style === 'assistant'} onChange={(v) => onChange({ ...insight!, style: v ? 'assistant' : 'facts' })} label="Word it with the assistant (its numbers are checked)" />
        </div>
      )}
    </div>
  );
}

const SEND: { value: NonNullable<ContentParamMapping['send']>; label: string }[] = [
  { value: 'match', label: 'Match its choices by label' },
  { value: 'caption', label: 'Caption as shown' },
  { value: 'key', label: 'Member key' },
  { value: 'value', label: 'Unique name' },
];

/** Pentaho content widgets (CWBA-200): which dashboard filters the content receives, under its own parameter names. */
function ContentParamSettings({ w, patch, paramNames, dashboard }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void; paramNames: string[]; dashboard: DashboardSpec }) {
  const def = useQuery({ queryKey: ['content-params', w.path], queryFn: () => loadContentParams(w.path!), enabled: hasParameterDefinition(w.path), staleTime: 5 * 60_000, retry: false });
  const own = def.data ?? [];
  const maps = w.contentParams ?? [];
  const set = (next: ContentParamMapping[]) => patch({ contentParams: next.length ? next : undefined });
  const upd = (i: number, m: Partial<ContentParamMapping>) => set(maps.map((x, j) => (j === i ? { ...x, ...m } : x)));
  const isRange = (param: string) => ['date', 'dateRange', 'number'].includes(dashboard.parameters.find((p) => p.name === param)?.type ?? '');
  const add = () => {
    const parameter = paramNames.find((n) => !maps.some((m) => m.parameter === n)) ?? paramNames[0] ?? '';
    const name = own.find((o) => !maps.some((m) => m.name === o.name))?.name ?? '';
    set([...maps, { parameter, name }]);
  };
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <div className="mb-1 text-sm font-medium">Pass filters to this content</div>
      <p className="mb-2 text-xs text-ink-soft">
        The content reloads with the dashboard's values as its own parameters. A filter at All passes nothing, so the content uses its own default.
        {hasParameterDefinition(w.path) && (def.isError ? ' Its parameters couldn’t be read; type their names.' : own.length ? ` It takes: ${own.map((o) => o.label === o.name ? o.name : `${o.label} (${o.name})`).join(', ')}.` : '')}
      </p>
      {maps.map((m, i) => (
        <div key={i} className="mb-2 grid grid-cols-[1fr_auto_1fr_auto] items-center gap-2" data-content-param={i}>
          <ParamInput value={m.parameter} onChange={(parameter) => upd(i, { parameter })} names={paramNames} />
          <span className="text-xs text-ink-soft">→</span>
          {own.length ? (
            <select className={inputCls} aria-label="Content parameter" value={m.name} onChange={(e) => upd(i, { name: e.target.value })}>
              {!own.some((o) => o.name === m.name) && <option value={m.name}>{m.name || 'Choose…'}</option>}
              {own.map((o) => <option key={o.name} value={o.name}>{o.label === o.name ? o.name : `${o.label} (${o.name})`}</option>)}
            </select>
          ) : (
            <input className={cx(inputCls, 'font-mono text-xs')} aria-label="Content parameter" placeholder="Its parameter name" value={m.name} onChange={(e) => upd(i, { name: e.target.value.trim() })} />
          )}
          <button aria-label="Remove" className="text-ink-faint hover:text-danger" onClick={() => set(maps.filter((_, j) => j !== i))}><X size={14} /></button>
          <div className="col-span-4 flex flex-wrap items-center gap-2 pl-1 text-xs text-ink-soft">
            {isRange(m.parameter) ? (
              <>
                <span>Sends the start as {m.name || 'it'}; the end as</span>
                <input className={cx(inputCls, 'h-7 font-mono text-xs')} style={{ width: '10rem' }} aria-label="Content parameter for the end" placeholder="(not sent)" value={m.toName ?? ''} onChange={(e) => upd(i, { toName: e.target.value.trim() || undefined })} />
              </>
            ) : (
              <>
                <span>Send</span>
                <span className="inline-block w-56"><select className={cx(inputCls, 'h-7 text-xs')} aria-label="How values are sent" value={m.send ?? 'match'} onChange={(e) => upd(i, { send: e.target.value === 'match' ? undefined : (e.target.value as ContentParamMapping['send']) })}>
                  {SEND.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
                </select></span>
              </>
            )}
          </div>
        </div>
      ))}
      <div className="flex flex-wrap items-center gap-3">
        <Button size="sm" variant="ghost" disabled={!paramNames.length} onClick={add}><Plus size={14} /> Pass a filter</Button>
        <Toggle checked={!!w.hideContentPrompts} onChange={(v) => patch({ hideContentPrompts: v || undefined })} label="Hide the content's own prompts" />
      </div>
    </div>
  );
}

/** An analysis's prompts as link targets (CWBA-202): its "Ask viewers" member filters, by filter id. */
function analysisPrompts(spec: AnalysisSpec): { name: string; label?: string }[] {
  return (spec.filters ?? []).flatMap((f) => (f.kind === 'members' && f.prompt ? [{ name: f.id, label: f.prompt.label }] : []));
}

/** A report's prompts as link targets: by filter id, or a query report's parameters by name (CWBA-201). */
function reportPrompts(spec: ReportSpec): { name: string; label?: string }[] {
  const source = (spec as { source?: { params?: { name: string; label?: string }[] } }).source;
  if (source) return (source.params ?? []).map((p) => ({ name: p.name, label: p.label }));
  return (spec.filters ?? []).filter((f) => f.prompt).map((f) => ({ name: f.id, label: f.prompt?.label }));
}

/**
 * Linked dashboards (CWBA-155): which dashboard a click on a member or a row opens, filtered to it. A Studio report
 * can be the target too (CWBA-201): the clicked value then sets one of its prompts.
 */
function LinkSettings({ w, patch, paramNames }: { w: DashboardWidget; patch: (p: Partial<DashboardWidget>) => void; paramNames: string[] }) {
  const [pick, setPick] = useState(false);
  const link = w.clickOpen;
  const report = !!link?.path && isReport(link.path);
  const analysis = !!link?.path && isAnalysis(link.path);
  const target = useSpecFile<DashboardSpec | ReportSpec | AnalysisSpec>(link?.path);
  // a dashboard's parameters, or a report's prompts (a query report's are its query parameters, CWBA-104)
  const choices: { name: string; label?: string }[] = !target.data
    ? []
    : report
      ? reportPrompts(target.data as ReportSpec)
      : analysis
        ? analysisPrompts(target.data as AnalysisSpec)
      : ((target.data as DashboardSpec).parameters ?? []).map((p) => ({ name: p.name, label: p.label }));
  const targetParams = choices.map((p) => p.name);
  const set = (l: Partial<WidgetLink>) => patch({ clickOpen: { path: '', parameter: '', ...link, ...l } });
  const carry = link?.carry ?? [];
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <div className="mb-1 text-sm font-medium">Open a dashboard, analysis or report on click</div>
      <p className="mb-2 text-xs text-ink-soft">Clicking a {w.type === 'report' ? 'row' : 'member or point'} offers to open another dashboard, an analysis or a report, filtered to it.</p>
      <div className="mb-2 flex gap-2">
        <input className={cx(inputCls, 'font-mono text-xs')} readOnly aria-label="Linked dashboard, analysis or report" value={link?.path ?? ''} placeholder="No linked dashboard, analysis or report" />
        <Button onClick={() => setPick(true)}>Browse…</Button>
        {link && <Button variant="ghost" onClick={() => patch({ clickOpen: undefined })}>Clear</Button>}
      </div>
      {link?.path && (
        <div className="grid grid-cols-2 gap-2">
          <Field label={report || analysis ? 'The clicked value sets its prompt' : 'The clicked value sets its'} hint={target.isError ? `Its ${report || analysis ? 'prompts' : 'parameters'} couldn’t be read.` : targetParams.length ? undefined : analysis ? 'It has no prompts yet: in the analysis, mark a filter “Ask viewers”.' : `It has no ${report ? 'prompts' : 'parameters'} yet.`}>
            {targetParams.length ? (
              <select className={inputCls} aria-label="Target parameter" value={link.parameter} onChange={(e) => set({ parameter: e.target.value })}>
                {!targetParams.includes(link.parameter) && <option value={link.parameter}>{link.parameter || 'Choose…'}</option>}
                {choices.map((p) => <option key={p.name} value={p.name}>{report || analysis ? p.label || p.name : p.label && p.label !== p.name ? `${p.label} (${p.name})` : p.name}</option>)}
              </select>
            ) : (
              <input className={cx(inputCls, 'font-mono text-xs')} aria-label="Target parameter" value={link.parameter} onChange={(e) => set({ parameter: e.target.value.replace(/[^\w-]/g, '') })} />
            )}
          </Field>
          <Field label="Opens in">
            <Select value={link.open ?? 'same'} onChange={(v) => set({ open: v === 'same' ? undefined : (v as WidgetLink['open']) })} options={[{ value: 'same', label: 'This tab, with a link back' }, { value: 'tab', label: 'A new tab' }, { value: 'panel', label: 'A side panel' }]} />
          </Field>
          {paramNames.length > 0 && (
            <div className="col-span-2 text-xs">
              <span className="mr-2 text-ink-soft" title={report ? 'Each sets the report prompt named like it (its label in lower case, spaces as dashes)' : undefined}>Also pass this dashboard’s</span>
              {paramNames.map((n) => (
                <label key={n} className="mr-3 inline-flex items-center gap-1">
                  <input type="checkbox" checked={carry.includes(n)} onChange={(e) => set({ carry: e.target.checked ? [...carry, n] : carry.filter((x) => x !== n) })} /> {n}
                </label>
              ))}
            </div>
          )}
        </div>
      )}
      <FileDialog open={pick} onOpenChange={setPick} mode="open" extensions={['xboard', 'xview', 'xtable']} title="Choose a dashboard, analysis or report" onChoose={(p) => { setPick(false); set({ path: p }); }} />
    </div>
  );
}
