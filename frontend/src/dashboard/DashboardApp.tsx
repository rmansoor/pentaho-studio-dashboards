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
  Settings2,
  SquareArrowOutUpRight,
  Type,
  Undo2,
  X,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import ReactGridLayout, { useContainerWidth, type Layout } from 'react-grid-layout';
import { AppHeader } from '@studio/common/components/AppHeader';
import { FileDialog } from '@studio/common/components/FileDialog';
import { Button, Divider, Empty, ErrorBox, IconButton, Menu, Spinner, cx, type MenuItem } from '@studio/common/components/ui';
import { uid } from '@studio/common/lib/history';
import { studioUrl } from '@studio/common/lib/route';
import { useFileDocument } from '@studio/common/lib/useFile';
import type { DashboardSpec, DashboardWidget, ParamValue, WidgetType } from '@studio/common/lib/types';
import { ensureParam, initialParams, newDashboard, placeWidget, type ParamState } from './params';
import { WidgetBody } from './widgets';
import { WidgetSettings } from './WidgetSettings';
import { safeName } from '@studio/common/lib/export';
import { ScheduleDialog } from '@studio/common/components/ScheduleDialog';
import type { ParamSource, ScheduleParamDef } from '@studio/common/lib/schedule';
import { dashboardExec } from './exec';

export function DashboardApp({ path, mode }: { path: string | null; mode: 'edit' | 'view' }) {
  const file = useFileDocument<DashboardSpec>('dashboard', path);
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
  const set = file.doc.set;
  const [mode, setMode] = useState(initialMode);
  const edit = mode === 'edit';
  const [params, setParams] = useState<ParamState>(() => initialParams(spec));
  const [settings, setSettings] = useState<DashboardWidget | null>(null);
  const [openDlg, setOpenDlg] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);
  const qc = useQueryClient();
  const { width, containerRef, mounted } = useContainerWidth();
  const [scheduleOpen, setScheduleOpen] = useState(false);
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

  const setParam = (name: string, v: ParamValue[]) => setParams((p) => ({ ...p, [name]: v }));
  const refreshAll = () => {
    qc.invalidateQueries({ queryKey: ['mdx'] });
    qc.invalidateQueries({ queryKey: ['meta-query'] });
    setRefreshKey((k) => k + 1);
  };
  // per-widget auto refresh: the shortest interval drives a dashboard-wide refresh of query widgets
  const interval = Math.min(...spec.widgets.map((w) => w.refreshSeconds ?? Infinity));
  useEffect(() => {
    if (!Number.isFinite(interval)) return;
    const t = window.setInterval(refreshAll, interval * 1000);
    return () => window.clearInterval(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [interval]);

  const layout: Layout = useMemo(() => spec.widgets.map((w) => ({ i: w.id, x: w.x, y: w.y, w: w.w, h: w.h, minW: 2, minH: 2 })), [spec.widgets]);
  const onLayoutChange = (l: Layout) => {
    const changed = l.some((it) => { const w = spec.widgets.find((x) => x.id === it.i); return w && (w.x !== it.x || w.y !== it.y || w.w !== it.w || w.h !== it.h); });
    if (changed) set((s) => ({ ...s, widgets: s.widgets.map((w) => { const it = l.find((x) => x.i === w.id); return it ? { ...w, x: it.x, y: it.y, w: it.w, h: it.h } : w; }) }));
  };
  const addWidget = (type: WidgetType) => {
    const def = ADD.find((a) => a.type === type)!;
    const w = placeWidget(spec, { type, title: `New ${def.label.split(' (')[0].toLowerCase()}`, showTitle: type !== 'text', w: def.w, h: def.h, text: type === 'text' ? '## Heading\n\nWrite a note. Use {parameter} to show a filter value.' : undefined });
    set((s) => ({ ...s, widgets: [...s.widgets, w] }));
    if (type !== 'text') setSettings(w);
  };
  const saveWidget = (w: DashboardWidget) =>
    set((s) => {
      let next = { ...s, widgets: s.widgets.map((x) => (x.id === w.id ? w : x)) };
      for (const n of [...(w.bindings ?? []).map((b) => b.parameter), w.linkParameter ?? '', w.prompt?.parameter ?? '']) next = ensureParam(next, n);
      return next;
    });
  const widgetMenu = (w: DashboardWidget): MenuItem[] => [
    ...(edit ? [{ label: 'Settings…', icon: <Settings2 size={14} />, onSelect: () => setSettings(w) }] : []),
    ...(w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report') ? [{ label: 'Open in editor', icon: <ExternalLink size={14} />, onSelect: () => window.open(studioUrl(null, w.path, 'edit'), '_blank') }] : []),
    { label: 'Refresh', icon: <RefreshCw size={14} />, onSelect: refreshAll },
    ...(edit
      ? [
          { label: 'Duplicate', icon: <Copy size={14} />, onSelect: () => set((s) => ({ ...s, widgets: [...s.widgets, { ...w, id: uid('w'), y: w.y + w.h }] })) },
          { separator: true },
          { label: 'Remove', danger: true, onSelect: () => set((s) => ({ ...s, widgets: s.widgets.filter((x) => x.id !== w.id) })) },
        ]
      : []),
  ];
  const active = Object.entries(params).filter(([, v]) => v.length);

  return (
    <div className={cx('flex h-full flex-col', spec.theme !== 'light' && `theme-${spec.theme}`)} style={{ background: 'var(--color-canvas)' }}>
      <AppHeader kind="dashboard" title={spec.title} onTitle={(t) => set((s) => ({ ...s, title: t }))} path={file.path} dirty={file.dirty} mode={mode} onMode={setMode} onOpen={() => setOpenDlg(true)} onSave={file.save} onSaveAs={() => file.setSaveAsOpen(true)}
        onSchedule={() => setScheduleOpen(true)}
        right={<IconButton label="Refresh all" onClick={refreshAll}><RefreshCw size={16} /></IconButton>}
      >
        {edit && (
          <>
            <IconButton label="Undo" disabled={!file.doc.canUndo} onClick={file.doc.undo}><Undo2 size={17} /></IconButton>
            <IconButton label="Redo" disabled={!file.doc.canRedo} onClick={file.doc.redo}><Redo2 size={17} /></IconButton>
            <Divider vertical />
            <Menu items={ADD.map((a) => ({ label: a.label, icon: a.icon, onSelect: () => addWidget(a.type) }))} trigger={<Button size="sm" variant="primary"><Plus size={15} /> Add widget</Button>} />
            <Menu items={(['light', 'dark', 'slate', 'ocean'] as const).map((t) => ({ label: t[0].toUpperCase() + t.slice(1), checked: spec.theme === t, onSelect: () => set((s) => ({ ...s, theme: t })) }))} trigger={<IconButton label="Theme"><Palette size={17} /></IconButton>} />
          </>
        )}
      </AppHeader>

      {active.length > 0 && (
        <div className="no-print flex flex-wrap items-center gap-1.5 border-b border-line bg-surface px-4 py-1.5 text-xs">
          <span className="text-ink-soft">Filtered by</span>
          {active.map(([k, v]) => (
            <span key={k} className="inline-flex items-center gap-1 rounded-full bg-accent-soft px-2 py-0.5 text-accent-strong">
              {spec.parameters.find((p) => p.name === k)?.label ?? k}: {v.map((x) => x.c).join(', ')}
              <button aria-label={`Clear ${k}`} onClick={() => setParam(k, [])}><X size={12} /></button>
            </span>
          ))}
          <button className="ml-1 text-ink-soft hover:text-accent" onClick={() => setParams(Object.fromEntries(Object.keys(params).map((k) => [k, []])))}>Clear all</button>
        </div>
      )}

      <div ref={containerRef} className="min-h-0 flex-1 overflow-auto p-2">
        {!spec.widgets.length ? (
          <Empty icon={<LayoutDashboard size={40} />} title="An empty dashboard">
            {edit ? <>Use <b>Add widget</b> to place saved analyses, reports, KPI tiles, filter controls, text or other Pentaho content. Drag a widget by its title bar and resize it from the corner.</> : 'Nothing to show yet.'}
          </Empty>
        ) : (
          mounted && (
            <ReactGridLayout
              width={width - 16}
              layout={layout}
              gridConfig={{ cols: 12, rowHeight: spec.rowHeight, margin: [10, 10] }}
              dragConfig={{ enabled: edit, handle: '.widget-drag' }}
              resizeConfig={{ enabled: edit }}
              onLayoutChange={onLayoutChange}
            >
              {spec.widgets.map((w) => (
                <div key={w.id} className="flex flex-col overflow-hidden rounded-[14px] border border-line bg-surface shadow-sm">
                  {(w.showTitle || edit) && (
                    <div className={cx('flex h-9 shrink-0 items-center gap-1 px-2', w.showTitle && 'border-b border-line')}>
                      {edit && <GripVertical size={14} className="widget-drag cursor-move text-ink-faint" />}
                      <span className={cx('widget-drag min-w-0 flex-1 truncate text-sm font-semibold', !w.showTitle && 'text-ink-faint', edit && 'cursor-move')}>{w.showTitle ? w.title : `${w.title} (title hidden)`}</span>
                      <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={`${w.title} menu`} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
                    </div>
                  )}
                  <div className="min-h-0 flex-1 p-1.5">
                    <WidgetBody widget={w} params={params} setParam={setParam} refreshKey={refreshKey} />
                  </div>
                </div>
              ))}
            </ReactGridLayout>
          )
        )}
      </div>

      <WidgetSettings open={!!settings} onClose={() => setSettings(null)} widget={settings} dashboard={spec} onSave={saveWidget} />
      <FileDialog open={openDlg} onOpenChange={setOpenDlg} mode="open" extensions={['xview', 'xtable', 'xboard']} title="Open" initialPath={file.path ?? undefined} onChoose={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <ScheduleDialog open={scheduleOpen} onClose={() => setScheduleOpen(false)} path={file.dirty ? null : file.path} title={spec.title} params={scheduleParams} />
      <FileDialog open={file.saveAsOpen} onOpenChange={file.setSaveAsOpen} mode="save" extensions={['xboard']} title="Save dashboard as" initialPath={file.path ?? undefined} defaultName={file.path ? file.path.split('/').pop() : safeName(spec.title)} onChoose={(p) => { file.setSaveAsOpen(false); file.saveTo(p); }} />
    </div>
  );
}
