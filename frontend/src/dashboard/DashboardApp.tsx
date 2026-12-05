import { useQueryClient } from '@tanstack/react-query';
import {
  BarChart3,
  Copy,
  ExternalLink,
  FileSpreadsheet,
  Gauge,
  GripVertical,
  LayoutDashboard,
  ListFilter,
  MoreVertical,
  Palette,
  Plus,
  Redo2,
  RefreshCw,
  Check,
  Link2,
  TimerReset,
  FileInput,
  Clock3,
  Settings2,
  SquareArrowOutUpRight,
  Type,
  Undo2,
  CalendarRange,
  Monitor,
  RotateCcw,
  SlidersHorizontal,
  Smartphone,
  Tablet,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import ReactGridLayout, { useContainerWidth, type Layout } from 'react-grid-layout';
import { AppHeader } from '@studio/common/components/AppHeader';
import { FileDialog } from '@studio/common/components/FileDialog';
import { Button, Divider, Empty, ErrorBox, IconButton, Menu, Spinner, cx, type MenuItem } from '@studio/common/components/ui';
import { studioUrl } from '@studio/common/lib/route';
import { useFileDocument } from '@studio/common/lib/useFile';
import type { DashboardBreakpoint, DashboardSpec, DashboardWidget, ParamValue, WidgetType } from '@studio/common/lib/types';
import { COLS, DEVICE_LABEL, DEVICE_WIDTH, breakpointFor, isCustomLayout, isSheetWidget, resetLayout } from './responsive';
import { paramTypeFor } from './dates';
import { readUrlParams, writeUrlParams } from './urlState';
import { FilterBar } from './FilterBar';
import { TimeBar } from './TimeBar';
import { DEFAULT_PERIOD, resolvedParams, timeWindows, type Compare } from './time';
import { withScenarioDefaults } from './scenario';
import { FreshnessBadge } from './FreshnessBadge';
import { FreshnessContext, STALE_CHOICES, createFreshnessStore, sourceLoadLabel, staleLabel, useSourceLoad, withStaleAfter } from './freshness';
import { SourceLoadDialog } from './SourceLoadDialog';
import { ensureParam, initialParams, interpolateTitle, setParamType, type ParamState } from './params';
import { ImportDialog } from './importer/ImportDialog';
import { addWidget as addToSpec, duplicateWidget, migrateDashboard, newDashboard, placedWidgets, removeWidget, setDependsOn, setLayout, withDashboardRefresh } from './spec';
import { REFRESH_CHOICES, refreshLabel, useDashboardRefresh } from './refresh';
import { WidgetBody } from './widgets';
import { WidgetSettings } from './WidgetSettings';
import { safeName } from '@studio/common/lib/export';
import { ScheduleDialog } from '@studio/common/components/ScheduleDialog';
import type { ParamSource, ScheduleParamDef } from '@studio/common/lib/schedule';
import { dashboardExec } from './exec';

/** Widgets whose data has a fetch time (CWBA-143). */
const DATA_WIDGETS = new Set(['analysis', 'kpi', 'report']);

export function DashboardApp({ path, mode }: { path: string | null; mode: 'edit' | 'view' }) {
  const file = useFileDocument<DashboardSpec>('dashboard', path, migrateDashboard);
  useEffect(() => {
    if (!path && !file.doc.value) file.doc.replace(newDashboard());
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [path]);
  if (file.loading) return <div className="flex h-full items-center justify-center"><Spinner label="Opening dashboard…" /></div>;
  if (file.loadError) return <ErrorBox error={file.loadError} />;
  if (!file.doc.value) return null;
  return <Board file={file} spec={file.doc.value} initialMode={path ? mode : 'edit'} />;
}

type FileDoc = ReturnType<typeof useFileDocument<DashboardSpec>>;

const ADD: { type: WidgetType; label: string; icon: React.ReactNode; w: number; h: number }[] = [
  { type: 'analysis', label: 'Analysis (chart or pivot)', icon: <BarChart3 size={15} />, w: 6, h: 8 },
  { type: 'report', label: 'Report (table)', icon: <FileSpreadsheet size={15} />, w: 6, h: 8 },
  { type: 'kpi', label: 'KPI tiles', icon: <Gauge size={15} />, w: 6, h: 4 },
  { type: 'prompt', label: 'Filter control', icon: <ListFilter size={15} />, w: 3, h: 3 },
  { type: 'text', label: 'Text', icon: <Type size={15} />, w: 4, h: 3 },
  { type: 'embed', label: 'Pentaho content or web page', icon: <SquareArrowOutUpRight size={15} />, w: 6, h: 8 },
];

function Board({ file, spec, initialMode }: { file: FileDoc; spec: DashboardSpec; initialMode: 'edit' | 'view' }) {
  // where widgets report when their data was fetched (CWBA-143)
  const [freshnessStore] = useState(createFreshnessStore);
  const set = file.doc.set;
  const [mode, setMode] = useState(initialMode);
  const edit = mode === 'edit';
  const [params, setParams] = useState<ParamState>(() => ({ ...initialParams(spec), ...readUrlParams(window.location.hash, spec.parameters.map((p) => p.name)) }));
  // keep the address bar in step with the filters, so the view can be bookmarked or shared (no history entries)
  useEffect(() => {
    const hash = writeUrlParams(window.location.hash, params, initialParams(spec));
    if (hash !== window.location.hash && !(hash === '' && window.location.hash === '#')) {
      window.history.replaceState(window.history.state, '', `${window.location.pathname}${window.location.search}${hash}`);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [params]);
  const [copied, setCopied] = useState(false);
  const copyLink = async () => {
    try {
      await navigator.clipboard.writeText(window.location.href);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 2000);
    } catch {
      window.prompt('Copy this link', window.location.href);
    }
  };
  const [settings, setSettings] = useState<DashboardWidget | null>(null);
  const [openDlg, setOpenDlg] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  const qc = useQueryClient();
  const { width, containerRef, mounted } = useContainerWidth();
  const [scheduleOpen, setScheduleOpen] = useState(false);
  const [sourceLoadOpen, setSourceLoadOpen] = useState(false);
  const sourceLoad = useSourceLoad(spec.freshness?.sourceLoad, spec.freshness?.staleFrom);
  // Saved with the dashboard: query snapshots for parameter-bound widgets, so the server can render it.
  const { setPrepare } = file;
  useEffect(() => {
    setPrepare(async (s: DashboardSpec) => ({ ...s, exec: await dashboardExec(s, qc) }));
    return () => setPrepare(null);
  }, [setPrepare, qc]);
  const scheduleParams = useMemo<ScheduleParamDef[]>(
    () =>
      spec.parameters.map((p) => {
        const prompt = spec.widgets.find((w) => w.type === 'prompt' && w.prompt?.parameter === p.name)?.prompt?.source;
        const source: ParamSource | undefined =
          prompt?.type === 'olap'
            ? { type: 'olap', catalog: prompt.catalog, cube: prompt.cube, level: prompt.level }
            : prompt?.type === 'meta'
              ? { type: 'meta', domain: prompt.domain, model: prompt.model, column: prompt.column }
              : prompt?.type === 'static'
                ? { type: 'static', values: prompt.values }
                : undefined;
        return { name: p.name, label: p.label || p.name, values: p.defaults ?? [], allowAll: true, source };
      }),
    [spec.parameters, spec.widgets],
  );

  // which widget's click or selection set each parameter (CWBA-145), for the filter chips
  const [sources, setSources] = useState<Record<string, string>>({});
  const setParam = useCallback((name: string, v: ParamValue[], from?: string) => {
    setParams((p) => ({ ...p, [name]: v }));
    setSources((s) => {
      if (from && v.length) return s[name] === from ? s : { ...s, [name]: from };
      if (!(name in s)) return s;
      const { [name]: _, ...rest } = s;
      return rest;
    });
  }, []);
  const sourceOf = useCallback((name: string) => sources[name], [sources]);
  // the dashboard period (CWBA-147): viewers may switch the comparison without changing the saved one
  const [compareView, setCompareView] = useState<Compare | 'none' | null>(null);
  const time = useMemo(
    () => (spec.time ? { ...spec.time, compare: compareView === null ? spec.time.compare : compareView === 'none' ? undefined : compareView } : undefined),
    [spec.time, compareView],
  );
  const windows = useMemo(() => timeWindows(time, time ? params[time.parameter] : undefined), [time, params]);
  // widgets see the period as a date range, and the comparison window in compareParams
  // an unset what-if slider is at its default (CWBA-148)
  const widgetParams = useMemo(() => withScenarioDefaults(resolvedParams(params, time, windows?.current), spec), [params, time, windows, spec]);
  const compareParams = useMemo(() => (windows?.compare ? withScenarioDefaults(resolvedParams(params, time, windows.compare), spec) : undefined), [params, time, windows, spec]);
  const setCompare = (c: Compare | undefined) => {
    if (edit) {
      set((s) => (s.time ? { ...s, time: { ...s.time, compare: c } } : s));
      setCompareView(null);
    } else setCompareView(c ?? 'none');
  };
  const addPeriod = () =>
    set((s) => {
      if (s.time) return s;
      let next = ensureParam(s, 'period');
      next = setParamType(next, 'period', 'dateRange');
      next = { ...next, parameters: next.parameters.map((p) => (p.name === 'period' ? { ...p, label: 'Period', defaults: DEFAULT_PERIOD } : p)) };
      return { ...next, time: { parameter: 'period' } };
    });
  // a chip's source widget is outlined for a moment
  const [flash, setFlash] = useState<string | null>(null);
  useEffect(() => {
    if (!flash) return;
    const t = window.setTimeout(() => setFlash(null), 1600);
    return () => window.clearTimeout(t);
  }, [flash]);
  const showWidget = (id: string) => {
    document.querySelector(`[data-widget-id="${CSS.escape(id)}"]`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    setFlash(id);
  };
  const { keyFor, refreshAll, refreshWidget } = useDashboardRefresh(spec);

  // One page for now; page tabs arrive with CWBA-150.
  const pageId = spec.pages[0].id;
  // the device (CWBA-149): chosen with the toggle when editing, from the width when viewing
  const [device, setDevice] = useState<DashboardBreakpoint>('lg');
  const bp: DashboardBreakpoint = edit ? device : breakpointFor(width - 16);
  const gridWidth = edit && DEVICE_WIDTH[bp] ? Math.min(width - 16, DEVICE_WIDTH[bp]!) : width - 16;
  const placed = useMemo(() => placedWidgets(spec, pageId, bp), [spec, pageId, bp]);
  // on a phone, filters go into a sheet instead of the grid
  const sheet = useMemo(() => (bp === 'sm' ? placedWidgets(spec, pageId, 'lg').filter(({ widget }) => isSheetWidget(widget.type)).map(({ widget }) => widget) : []), [spec, pageId, bp]);
  const [sheetOpen, setSheetOpen] = useState(false);
  const page = spec.pages.find((p) => p.id === pageId) ?? spec.pages[0];
  const layout: Layout = useMemo(() => placed.map(({ item }) => ({ ...item, minW: Math.min(2, COLS[bp]), minH: 2 })), [placed, bp]);
  const store = (l: Layout) => set((s) => setLayout(s, pageId, bp, l.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }))));
  // desktop keeps every change (as before); tablet and phone are stored only once the designer moves something, so
  // the automatic arrangement isn't saved by merely looking at it
  const onLayoutChange = (l: Layout) => bp === 'lg' && store(l);
  const onArranged = (l: Layout) => bp !== 'lg' && edit && store(l);
  const addWidget = (type: WidgetType) => {
    const def = ADD.find((a) => a.type === type)!;
    const partial = { type, title: `New ${def.label.split(' (')[0].toLowerCase()}`, showTitle: type !== 'text', text: type === 'text' ? '## Heading\n\nWrite a note. Use {parameter} to show a filter value.' : undefined };
    const { spec: next, widget } = addToSpec(spec, partial, { w: def.w, h: def.h }, pageId);
    set(() => next);
    if (type !== 'text') setSettings(widget);
  };
  const saveWidget = (w: DashboardWidget, dependsOn?: string[]) => {
    // a filter switched between member lists, dates and numbers starts empty
    if (w.prompt && (spec.parameters.find((p) => p.name === w.prompt!.parameter)?.type ?? 'members') !== paramTypeFor(w.prompt.control)) setParam(w.prompt.parameter, []);
    set((s) => {
      let next = { ...s, widgets: s.widgets.map((x) => (x.id === w.id ? w : x)) };
      for (const n of [...(w.bindings ?? []).map((b) => b.parameter), w.linkParameter ?? '', w.prompt?.parameter ?? '']) next = ensureParam(next, n);
      if (w.prompt && dependsOn) next = setDependsOn(next, w.prompt.parameter, dependsOn);
      if (w.prompt) next = setParamType(next, w.prompt.parameter, paramTypeFor(w.prompt.control));
      return next;
    });
  };
  const widgetMenu = (w: DashboardWidget): MenuItem[] => [
    ...(edit ? [{ label: 'Settings…', icon: <Settings2 size={14} />, onSelect: () => setSettings(w) }] : []),
    ...(w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report') ? [{ label: 'Open in editor', icon: <ExternalLink size={14} />, onSelect: () => window.open(studioUrl(null, w.path, 'edit'), '_blank') }] : []),
    { label: 'Refresh', icon: <RefreshCw size={14} />, onSelect: () => refreshWidget(w.id) },
    ...(edit
      ? [
          { label: 'Duplicate', icon: <Copy size={14} />, onSelect: () => set((s) => duplicateWidget(s, w.id)) },
          { separator: true },
          { label: 'Remove', danger: true, onSelect: () => set((s) => removeWidget(s, w.id)) },
        ]
      : []),
  ];

  return (
    <FreshnessContext.Provider value={freshnessStore}>
    <div className={cx('flex h-full flex-col', spec.theme !== 'light' && `theme-${spec.theme}`)} style={{ background: 'var(--color-canvas)' }}>
      <AppHeader kind="dashboard" title={spec.title} onTitle={(t) => set((s) => ({ ...s, title: t }))} path={file.path} dirty={file.dirty} mode={mode} onMode={setMode} onOpen={() => setOpenDlg(true)} onSave={file.save} onSaveAs={() => file.setSaveAsOpen(true)}
        onSchedule={() => setScheduleOpen(true)}
        right={
          <>
            <IconButton label={copied ? 'Link copied' : 'Copy link to this view (with filters)'} onClick={copyLink}>{copied ? <Check size={16} /> : <Link2 size={16} />}</IconButton>
            <IconButton label="Refresh all" onClick={refreshAll}><RefreshCw size={16} /></IconButton>
          </>
        }
      >
        {edit && (
          <>
            <IconButton label="Undo" disabled={!file.doc.canUndo} onClick={file.doc.undo}><Undo2 size={17} /></IconButton>
            <IconButton label="Redo" disabled={!file.doc.canRedo} onClick={file.doc.redo}><Redo2 size={17} /></IconButton>
            <Divider vertical />
            <Menu items={ADD.map((a) => ({ label: a.label, icon: a.icon, onSelect: () => addWidget(a.type) }))} trigger={<Button size="sm" variant="primary"><Plus size={15} /> Add widget</Button>} />
            <Menu
              items={[
                { label: 'Auto refresh whole dashboard', disabled: true },
                ...REFRESH_CHOICES.map((n) => ({ label: refreshLabel(n), checked: (spec.refresh?.seconds ?? 0) === n, onSelect: () => set((s) => withDashboardRefresh(s, n)) })),
              ]}
              trigger={<IconButton label="Auto refresh"><TimerReset size={17} /></IconButton>}
            />
            <Menu
              items={[
                { label: 'Warn when data is older than', disabled: true },
                ...STALE_CHOICES.map((n) => ({ label: staleLabel(n), checked: (spec.freshness?.staleAfterMinutes ?? 0) === n, onSelect: () => set((s) => ({ ...s, freshness: withStaleAfter(s.freshness, n) })) })),
                { label: spec.freshness?.sourceLoad ? `Source load time: ${sourceLoadLabel(spec.freshness.sourceLoad)}…` : 'Source load time…', onSelect: () => setSourceLoadOpen(true) },
              ]}
              trigger={<IconButton label="Data freshness"><Clock3 size={17} /></IconButton>}
            />
            {/* a radio group (one device at a time): arrow keys move the choice, Tab enters and leaves the group */}
            <div role="radiogroup" aria-label="Device layout" className="flex items-center rounded-lg border border-line p-0.5"
              onKeyDown={(e) => {
                const order = ['lg', 'md', 'sm'] as const;
                const step = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
                if (!step) return;
                e.preventDefault();
                const next = order[(order.indexOf(device) + step + order.length) % order.length];
                setDevice(next);
                (e.currentTarget.querySelector(`[data-device-choice="${next}"]`) as HTMLElement | null)?.focus();
              }}>
              {(['lg', 'md', 'sm'] as const).map((d) => (
                <button key={d} role="radio" aria-checked={device === d} tabIndex={device === d ? 0 : -1} data-device-choice={d} title={`${DEVICE_LABEL[d]} layout`} aria-label={DEVICE_LABEL[d]} onClick={() => setDevice(d)}
                  className={cx('rounded-md p-1', device === d ? 'bg-accent text-white' : 'text-ink-soft hover:bg-sunken')}>
                  {d === 'lg' ? <Monitor size={15} /> : d === 'md' ? <Tablet size={15} /> : <Smartphone size={15} />}
                </button>
              ))}
            </div>
            {!spec.time && <IconButton label="Add a period control (applies to every time-aware widget)" onClick={addPeriod}><CalendarRange size={17} /></IconButton>}
            <IconButton label="Import Dashboard Designer file" onClick={() => setImportOpen(true)}><FileInput size={17} /></IconButton>
            <Menu items={(['light', 'dark', 'slate', 'ocean'] as const).map((t) => ({ label: t[0].toUpperCase() + t.slice(1), checked: spec.theme === t, onSelect: () => set((s) => ({ ...s, theme: t })) }))} trigger={<IconButton label="Theme"><Palette size={17} /></IconButton>} />
          </>
        )}
      </AppHeader>

      {time && (
        <TimeBar
          time={time}
          value={params[time.parameter]}
          onValue={(v) => setParam(time.parameter, v)}
          onCompare={setCompare}
          edit={edit}
          onAsOf={(asOf) => set((s) => (s.time ? { ...s, time: { ...s.time, asOf } } : s))}
          onRemove={() => set((s) => ({ ...s, time: undefined }))}
        />
      )}
      <FilterBar
        // a what-if value always shows, at its default when unset (CWBA-148); clearing it goes back to the default
        params={withScenarioDefaults(time ? Object.fromEntries(Object.entries(params).filter(([k]) => k !== time.parameter)) : params, spec)}
        parameters={spec.parameters}
        sourceOf={(k) => spec.widgets.find((w) => w.id === sources[k])}
        onShowSource={showWidget}
        onClear={(k) => setParam(k, [])}
        onClearAll={() => {
          // the period stays: it has its own bar
          setParams(Object.fromEntries(Object.keys(params).map((k) => [k, time && k === time.parameter ? params[k] : []])));
          setSources({});
        }}
      />

      <div ref={containerRef} className="min-h-0 flex-1 overflow-auto p-2">
        {edit && bp !== 'lg' && (
          <div className="mx-auto mb-2 flex items-center gap-2 text-xs text-ink-soft" style={{ width: gridWidth }}>
            <span>
              {DEVICE_LABEL[bp]} layout, {isCustomLayout(page, bp) ? 'arranged by you' : 'worked out from the desktop layout; drag or resize to arrange it yourself'}.
              {bp === 'sm' && sheet.length > 0 && ' Filters go in a Filters sheet on phones.'}
            </span>
            {isCustomLayout(page, bp) && (
              <button className="ml-auto inline-flex items-center gap-1 text-accent hover:underline" onClick={() => set((s) => resetLayout(s, pageId, bp as 'md' | 'sm'))}>
                <RotateCcw size={12} /> Back to automatic
              </button>
            )}
          </div>
        )}
        {!edit && sheet.length > 0 && (
          <button className="mb-2 inline-flex items-center gap-1.5 rounded-full border border-line bg-surface px-3 py-1.5 text-sm font-medium" onClick={() => setSheetOpen(true)}>
            <SlidersHorizontal size={14} /> Filters
            {sheet.filter((w) => (params[w.prompt?.parameter ?? ''] ?? []).length).length > 0 && (
              <span className="rounded-full bg-accent px-1.5 text-xs text-white">{sheet.filter((w) => (params[w.prompt?.parameter ?? ''] ?? []).length).length}</span>
            )}
          </button>
        )}
        {!placed.length ? (
          <Empty icon={<LayoutDashboard size={40} />} title="An empty dashboard">
            {edit ? <>Use <b>Add widget</b> to place saved analyses, reports, KPI tiles, filter controls, text or other Pentaho content. Drag a widget by its title bar and resize it from the corner.</> : 'Nothing to show yet.'}
          </Empty>
        ) : (
          mounted && (
            <div className={cx('mx-auto', edit && bp !== 'lg' && 'rounded-xl outline outline-1 outline-dashed outline-line')} style={{ width: gridWidth }} data-device={bp}>
            <ReactGridLayout
              key={bp}
              width={gridWidth}
              layout={layout}
              gridConfig={{ cols: COLS[bp], rowHeight: spec.rowHeight, margin: [10, 10] }}
              dragConfig={{ enabled: edit, handle: '.widget-drag' }}
              resizeConfig={{ enabled: edit }}
              onLayoutChange={onLayoutChange}
              onDragStop={onArranged}
              onResizeStop={onArranged}
            >
              {placed.map(({ widget: w }) => (
                <div key={w.id} data-widget-id={w.id} className={cx('flex flex-col overflow-hidden rounded-[14px] border border-line bg-surface shadow-sm transition-shadow', flash === w.id && 'ring-2 ring-accent ring-offset-2')}>
                  {(w.showTitle || edit) && (
                    <div className={cx('flex h-9 shrink-0 items-center gap-1 px-2', w.showTitle && 'border-b border-line')}>
                      {edit && <GripVertical size={14} className="widget-drag cursor-move text-ink-faint" />}
                      <span className={cx('widget-drag min-w-0 flex-1 truncate text-sm font-semibold', !w.showTitle && 'text-ink-faint', edit && 'cursor-move')}>{w.showTitle ? (edit ? w.title : interpolateTitle(w.title, params)) : `${w.title} (title hidden)`}</span>
                      {DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} />}
                      <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={`${w.title} menu`} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
                    </div>
                  )}
                  <div className="relative min-h-0 flex-1 p-1.5">
                    <WidgetBody widget={w} params={widgetParams} setParam={setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={spec} time={time} compareParams={compareParams} />
                    {!(w.showTitle || edit) && DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} floating />}
                  </div>
                </div>
              ))}
            </ReactGridLayout>
            </div>
          )
        )}
      </div>
      {sheetOpen && !edit && sheet.length > 0 && (
        <div className="fixed inset-0 z-40 flex flex-col justify-end bg-black/30" onClick={() => setSheetOpen(false)}>
          <div role="dialog" aria-label="Filters" className="max-h-[80vh] overflow-auto rounded-t-2xl bg-surface p-3 shadow-xl" onClick={(e) => e.stopPropagation()}>
            <div className="mb-2 flex items-center">
              <span className="text-sm font-semibold">Filters</span>
              <button aria-label="Close filters" className="ml-auto rounded p-1 text-ink-soft hover:bg-sunken" onClick={() => setSheetOpen(false)}><X size={16} /></button>
            </div>
            {sheet.map((w) => (
              <section key={w.id} aria-label={w.title} className="mb-3 rounded-xl border border-line">
                {w.showTitle && <div className="border-b border-line px-2 py-1.5 text-sm font-semibold">{w.title}</div>}
                <div className="min-h-24 p-1.5">
                  <WidgetBody widget={w} params={widgetParams} setParam={setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={spec} time={time} compareParams={compareParams} />
                </div>
              </section>
            ))}
            <Button className="w-full" variant="primary" onClick={() => setSheetOpen(false)}>Show results</Button>
          </div>
        </div>
      )}

      <WidgetSettings open={!!settings} onClose={() => setSettings(null)} widget={settings} dashboard={spec} onSave={saveWidget} />
      <ImportDialog open={importOpen} onClose={() => setImportOpen(false)} onOpenDashboard={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <FileDialog open={openDlg} onOpenChange={setOpenDlg} mode="open" extensions={['xview', 'xtable', 'xboard']} title="Open" initialPath={file.path ?? undefined} onChoose={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <SourceLoadDialog open={sourceLoadOpen} onClose={() => setSourceLoadOpen(false)} freshness={spec.freshness} onSave={(freshness) => set((s) => ({ ...s, freshness }))} />
      <ScheduleDialog open={scheduleOpen} onClose={() => setScheduleOpen(false)} path={file.dirty ? null : file.path} title={spec.title} params={scheduleParams} />
      <FileDialog open={file.saveAsOpen} onOpenChange={file.setSaveAsOpen} mode="save" extensions={['xboard']} title="Save dashboard as" initialPath={file.path ?? undefined} defaultName={file.path ? file.path.split('/').pop() : safeName(spec.title)} onChoose={(p) => { file.setSaveAsOpen(false); file.saveTo(p); }} />
    </div>
    </FreshnessContext.Provider>
  );
}
