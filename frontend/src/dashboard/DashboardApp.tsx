import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  BarChart3,
  Copy,
  CopyPlus,
  FileOutput,
  Database,
  Table2,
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
  Variable,
  CalendarRange,
  Monitor,
  RotateCcw,
  SlidersHorizontal,
  MessageCircleQuestion,
  Smartphone,
  Tablet,
  X,
  ChevronDown,
  ChevronRight,
  Heading,
  PanelsTopLeft,
  FilePlus,
  ArrowRightLeft,
  Sparkles,
  LayoutTemplate,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import ReactGridLayout, { useContainerWidth, type Layout } from 'react-grid-layout';
import { AppHeader } from '@studio/common/components/AppHeader';
import { FileDialog } from '@studio/common/components/FileDialog';
import { Button, Divider, Empty, ErrorBox, IconButton, Menu, Spinner, cx, toast, type MenuItem } from '@studio/common/components/ui';
import { studioUrl } from '@studio/common/lib/route';
import { useFileDocument } from '@studio/common/lib/useFile';
import type { DashboardBreakpoint, DashboardSpec, DashboardWidget, InlineQuery, ParamValue, WidgetType } from '@studio/common/lib/types';
import { COLS, DEVICE_LABEL, DEVICE_WIDTH, breakpointFor, isCustomLayout, isSheetWidget, resetLayout } from './responsive';
import { addPage, deletePage, hiddenBySections, homeOf, movePage, moveToContainer, moveToPage, newContainer, pageFromHash, renamePage, setTabLayout, withPageInHash } from './pages';
import { ContainerBody, INNER_HANDLE } from './Container';
import { AssistantDialog } from './AssistantDialog';
import { DataPicker } from './DataPicker';
import { TableBuilder } from './TableBuilder';
import { ChartBuilder } from './ChartBuilder';
import { FieldsPanel } from './FieldsPanel';
import { SettingsRestoreBar } from './SettingsRestoreBar';
import { FIELD_MIME, readDragged, startFromField } from './fieldStart';
import { copyHere, extOf, savable, saveInlineAs } from './saveInline';
import { isPrpt, quickReportsArePrpt } from './prptReports';
import { isNoAccess, widgetTypeOf, noAccessText } from './builder';
import { CONTEXT, metaApi, olapApi } from '@studio/common/lib/api';
import { StarterDialog } from './StarterDialog';
import { ViewsMenu } from './ViewsMenu';
import { applyStarter } from './starter';
import { paramTypeFor } from './dates';
import { readUrlParams, writeUrlParams } from './urlState';
import { useHostBridge, type Bridge } from './hostBridge';
import { FilterBar } from './FilterBar';
import { TimeBar } from './TimeBar';
import { DEFAULT_PERIOD, resolvedParams, timeWindows, type Compare } from './time';
import { withScenarioDefaults } from './scenario';
import { FreshnessBadge } from './FreshnessBadge';
import { FreshnessContext, STALE_CHOICES, createFreshnessStore, sourceLoadLabel, staleLabel, useSourceLoad, withStaleAfter } from './freshness';
import { SourceLoadDialog } from './SourceLoadDialog';
import { ParametersDialog } from './ParametersDialog';
import { AddFilterDialog } from './FilterPicker';
import { AskPanel } from './AskPanel';
import { assistantApi } from './assistant';
import { appliesOnButton, changed, drop, hold, shown } from './pending';
import { backLink, go } from './links';
import { ensureParam, initialParams, interpolateTitle, setParamType, type ParamState } from './params';
import { ImportDialog } from './importer/ImportDialog';
import { addWidget as addToSpec, duplicateWidget, migrateDashboard, newDashboard, placedWidgets, removeWidget, setDependsOn, setLayout, withDashboardRefresh } from './spec';
import { REFRESH_CHOICES, refreshLabel, useDashboardRefresh } from './refresh';
import { WidgetBody } from './widgets';
import { WidgetSettings } from './WidgetSettings';
import { safeName } from '@studio/common/lib/export';
import { ScheduleDialog } from '@studio/common/components/ScheduleDialog';
import type { ParamSource, ScheduleParamDef } from '@studio/common/lib/schedule';
import { dashboardExec, withInsightUnits } from './exec';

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
  { type: 'section', label: 'Section heading (folds the widgets below it)', icon: <Heading size={15} />, w: 12, h: 1 },
  { type: 'container', label: 'Container (card or tabs holding widgets)', icon: <PanelsTopLeft size={15} />, w: 12, h: 8 },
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
  const [assistantOpen, setAssistantOpen] = useState(false);
  // "Chart or table from data…" (CWBA-299): adding a widget, or changing the data of the one with this id
  const [dataPick, setDataPick] = useState<{ widgetId?: string } | null>(null);
  // drag to start (CWBA-306): the Fields panel, and the grid taking a dropped field
  const [fieldsOpen, setFieldsOpen] = useState(false);
  // the table builder (CWBA-300): a new table from the picker, or an inline table being edited
  // "Save as file…" for an inline widget (CWBA-301)
  const [saveAsWidget, setSaveAsWidget] = useState<DashboardWidget | null>(null);
  // the chart builder (CWBA-303): a new chart on a cube, or an inline chart being edited
  const [chartEdit, setChartEdit] = useState<{ query: Extract<InlineQuery, { kind: 'analysis' }>; title: string; widgetId?: string } | null>(null);
  // the table builder, which also makes charts on a model (CWBA-305)
  const [tableEdit, setTableEdit] = useState<{ query: Extract<InlineQuery, { kind: 'report' }> | Extract<InlineQuery, { kind: 'chart' }>; title: string; widgetId?: string } | null>(null);
  const [starterOpen, setStarterOpen] = useState(false);
  // CWBA-706: once Quick reports are .prpt files, a table is saved as a .prpt
  const quickPrpt = useQuery({ queryKey: ['quickReportsArePrpt'], queryFn: () => quickReportsArePrpt(), staleTime: Infinity });
  const [paramsOpen, setParamsOpen] = useState(false);
  const [filterForOpen, setFilterForOpen] = useState(false);
  // ask this dashboard (CWBA-157): shown when an administrator allowed it
  const assistantStatus = useQuery({ queryKey: ['assistant-status'], queryFn: assistantApi.status, staleTime: 60_000, retry: false });
  const [askOpen, setAskOpen] = useState(false);
  // opened from a linked dashboard in this tab (CWBA-155): the way back, read once
  const [back] = useState(() => backLink(window.location.hash));
  const qc = useQueryClient();
  const { width, containerRef, mounted } = useContainerWidth();
  const [scheduleOpen, setScheduleOpen] = useState(false);
  const [sourceLoadOpen, setSourceLoadOpen] = useState(false);
  const sourceLoad = useSourceLoad(spec.freshness?.sourceLoad, spec.freshness?.staleFrom);
  // Saved with the dashboard: query snapshots for parameter-bound widgets, so the server can render it.
  const { setPrepare } = file;
  useEffect(() => {
    setPrepare(async (s: DashboardSpec) => {
      const next = await withInsightUnits(s, qc);
      return { ...next, exec: await dashboardExec(next, qc) };
    });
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
  // filters applied with a button (CWBA-199): filter controls hold their changes here until Apply
  const onButton = appliesOnButton(spec);
  const [pending, setPending] = useState<ParamState>({});
  useEffect(() => {
    if (!onButton) setPending({});
  }, [onButton]);
  const paramsRef = useRef(params);
  useEffect(() => {
    paramsRef.current = params;
  }, [params]);
  const holdParam = useCallback((name: string, v: ParamValue[]) => setPending((p) => hold(p, paramsRef.current, name, v)), []);
  // CWBA-156: the page embedding this view (if any) hears filter changes and widget clicks
  const hostBridge = useRef<Bridge | null>(null);
  const setParam = useCallback((name: string, v: ParamValue[], from?: string) => {
    if (from) hostBridge.current?.widgetClick(from, name, v);
    setParams((p) => ({ ...p, [name]: v }));
    setPending((p) => drop(p, [name]));
    setSources((s) => {
      if (from && v.length) return s[name] === from ? s : { ...s, [name]: from };
      if (!(name in s)) return s;
      const { [name]: _, ...rest } = s;
      return rest;
    });
  }, []);
  const sourceOf = useCallback((name: string) => sources[name], [sources]);
  // a saved view applies at once, dropping any held changes
  const setAllParams = useCallback((p: ParamState) => {
    setParams(p);
    setPending({});
  }, []);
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
  // what filter controls show and narrow by: the applied values with any pending changes over them
  const promptParams = useMemo(() => shown(widgetParams, pending), [widgetParams, pending]);
  const pendingNames = useMemo(() => changed(pending, params), [pending, params]);
  const applyPending = () => {
    const names = pendingNames;
    if (names.length) setParams((p) => ({ ...p, ...Object.fromEntries(names.map((n) => [n, pending[n]])) }));
    setPending({});
    setSources((s) => (names.some((n) => n in s) ? Object.fromEntries(Object.entries(s).filter(([k]) => !names.includes(k))) : s));
  };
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
    // a widget on another page: go there first (CWBA-150)
    const home = homeOf(spec, id);
    const onPage = home?.kind === 'page' ? home.pageId : home?.kind === 'container' ? (homeOf(spec, home.containerId) as { pageId?: string } | null)?.pageId : undefined;
    if (onPage && onPage !== pageId) {
      setPageChoice(onPage);
      window.setTimeout(() => showWidget(id), 300);
      return;
    }
    document.querySelector(`[data-widget-id="${CSS.escape(id)}"]`)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    setFlash(id);
  };
  const { keyFor, refreshAll, refreshWidget } = useDashboardRefresh(spec);
  useHostBridge(
    !edit,
    {
      known: spec.parameters.map((p) => p.name),
      setParameters: (p) => setAllParams({ ...paramsRef.current, ...p }),
      refresh: refreshAll,
      current: () => paramsRef.current,
    },
    hostBridge,
  );
  useEffect(() => {
    hostBridge.current?.parametersChanged(params);
  }, [params]);

  // pages as tabs (CWBA-150): the one in the address bar, else the first
  const [pageChoice, setPageChoice] = useState<string | null>(() => pageFromHash(window.location.hash, spec));
  const pageId = (spec.pages.find((p) => p.id === pageChoice) ?? spec.pages[0]).id;
  useEffect(() => {
    const hash = withPageInHash(window.location.hash, pageId, spec.pages[0].id);
    if (hash !== window.location.hash && !(hash === '' && window.location.hash === '#')) window.history.replaceState(window.history.state, '', `${window.location.pathname}${window.location.search}${hash}`);
  }, [pageId, spec.pages]);
  const [renaming, setRenaming] = useState<string | null>(null);
  // folded sections, when viewing; editing shows everything
  const [folded, setFolded] = useState<Set<string>>(() => new Set(spec.widgets.filter((w) => w.type === 'section' && w.collapsed).map((w) => w.id)));
  const toggleFold = (id: string) => setFolded((f) => { const n = new Set(f); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const byId = useMemo(() => new Map(spec.widgets.map((w) => [w.id, w])), [spec.widgets]);
  // the device (CWBA-149): chosen with the toggle when editing, from the width when viewing
  const [device, setDevice] = useState<DashboardBreakpoint>('lg');
  const bp: DashboardBreakpoint = edit ? device : breakpointFor(width - 16);
  const gridWidth = edit && DEVICE_WIDTH[bp] ? Math.min(width - 16, DEVICE_WIDTH[bp]!) : width - 16;
  const allPlaced = useMemo(() => placedWidgets(spec, pageId, bp), [spec, pageId, bp]);
  const placed = useMemo(() => {
    if (edit || !folded.size) return allPlaced;
    const hidden = hiddenBySections(allPlaced.map(({ item }) => item), spec.widgets, folded);
    return allPlaced.filter(({ widget }) => !hidden.has(widget.id));
  }, [allPlaced, edit, folded, spec.widgets]);
  // on a phone, filters go into a sheet instead of the grid
  const sheet = useMemo(() => (bp === 'sm' ? placedWidgets(spec, pageId, 'lg').filter(({ widget }) => isSheetWidget(widget.type)).map(({ widget }) => widget) : []), [spec, pageId, bp]);
  const [sheetOpen, setSheetOpen] = useState(false);
  const page = spec.pages.find((p) => p.id === pageId) ?? spec.pages[0];
  const layout: Layout = useMemo(() => placed.map(({ item, widget }) => ({ ...item, minW: Math.min(2, COLS[bp]), minH: widget.type === 'section' ? 1 : 2 })), [placed, bp]);
  const store = (l: Layout) => set((s) => setLayout(s, pageId, bp, l.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }))));
  // desktop keeps every change (as before); tablet and phone are stored only once the designer moves something, so
  // the automatic arrangement isn't saved by merely looking at it
  // only edits are stored: viewing (with folded sections, say) never rewrites the layout
  const onLayoutChange = (l: Layout) => edit && bp === 'lg' && store(l);
  const onArranged = (l: Layout) => bp !== 'lg' && edit && store(l);
  /** A field dropped from the Fields panel: read its source as the user, start a widget where it landed (CWBA-306). */
  const dropField = async (item: { x: number; y: number } | undefined, e: Event) => {
    const f = readDragged(e);
    if (!f || !item) return;
    try {
      const read = f.kind === 'column' ? { model: await metaApi.model(f.domain, f.model) } : { cube: await olapApi.cube(f.catalog, f.cube) };
      const { query, title } = startFromField(f, read);
      const { spec: added, widget } = addToSpec(spec, { type: widgetTypeOf(query), title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
      const at = { x: Math.max(0, Math.min(item.x, COLS.lg - 6)), y: item.y };
      set(() => ({ ...added, pages: added.pages.map((p) => (p.id === pageId ? { ...p, layouts: { ...p.layouts, lg: p.layouts.lg.map((it) => (it.i === widget.id ? { ...it, ...at } : it)) } } : p)) }));
      toast(`“${title}” added. Use its menu to change it; save the dashboard to keep it.`);
    } catch (err) {
      toast(isNoAccess(err) ? noAccessText(err) : err instanceof Error ? err.message : String(err), 'error');
    }
  };
  const addWidget = (type: WidgetType) => {
    const def = ADD.find((a) => a.type === type)!;
    const partial = {
      type,
      title: type === 'section' ? 'New section' : `New ${def.label.split(' (')[0].toLowerCase()}`,
      showTitle: type !== 'text',
      text: type === 'text' ? '## Heading\n\nWrite a note. Use {parameter} to show a filter value.' : undefined,
      ...(type === 'container' ? { container: newContainer() } : {}),
    };
    const { spec: next, widget } = addToSpec(spec, partial, { w: def.w, h: def.h }, pageId);
    set(() => next);
    if (type !== 'text' && type !== 'section') setSettings(widget);
  };
  const saveWidget = (w: DashboardWidget, dependsOn?: string[]) => {
    // a filter switched between member lists, dates and numbers starts empty
    if (w.prompt && (spec.parameters.find((p) => p.name === w.prompt!.parameter)?.type ?? 'members') !== paramTypeFor(w.prompt.control)) setParam(w.prompt.parameter, []);
    set((s) => {
      let next = { ...s, widgets: s.widgets.map((x) => (x.id === w.id ? w : x)) };
      for (const n of [...(w.bindings ?? []).map((b) => b.parameter), w.linkParameter ?? '', w.prompt?.parameter ?? '', ...(w.contentParams ?? []).map((m) => m.parameter)]) next = ensureParam(next, n);
      if (w.prompt && dependsOn) next = setDependsOn(next, w.prompt.parameter, dependsOn);
      if (w.prompt) next = setParamType(next, w.prompt.parameter, paramTypeFor(w.prompt.control));
      return next;
    });
  };
  /** Move to another page, or into (or out of) a container (CWBA-150). */
  const moveItems = (w: DashboardWidget): MenuItem[] => {
    const home = homeOf(spec, w.id);
    const pages = spec.pages.filter((p) => !(home?.kind === 'page' && home.pageId === p.id));
    const targets =
      w.type === 'container' || w.type === 'section'
        ? []
        : spec.widgets.flatMap((c) => (c.container ? c.container.tabs.filter((t) => !(home?.kind === 'container' && home.tabId === t.id)).map((t) => ({ c, t })) : []));
    if (!pages.length && !targets.length) return [];
    return [
      { separator: true },
      ...pages.map((p) => ({ label: home?.kind === 'container' ? `Move out to ${p.title}` : `Move to ${p.title}`, icon: <ArrowRightLeft size={14} />, onSelect: () => { set((s) => moveToPage(s, w.id, p.id)); setPageChoice(p.id); } })),
      ...targets.map(({ c, t }) => ({ label: `Move into ${c.title}${c.container!.tabs.length > 1 ? ` › ${t.title}` : ''}`, icon: <PanelsTopLeft size={14} />, onSelect: () => set((s) => moveToContainer(s, w.id, c.id, t.id)) })),
    ];
  };
  const widgetMenu = (w: DashboardWidget): MenuItem[] => [
    ...(edit ? [{ label: 'Settings…', icon: <Settings2 size={14} />, onSelect: () => setSettings(w) }] : []),
    ...(edit && w.query?.kind === 'report' && !w.path ? [{ label: 'Edit table…', icon: <Table2 size={14} />, onSelect: () => setTableEdit({ query: w.query as Extract<InlineQuery, { kind: 'report' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query?.kind === 'chart' && !w.path ? [{ label: 'Edit chart…', icon: <BarChart3 size={14} />, onSelect: () => setTableEdit({ query: w.query as Extract<InlineQuery, { kind: 'chart' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query?.kind === 'analysis' && w.type === 'analysis' && !w.path ? [{ label: 'Edit chart…', icon: <BarChart3 size={14} />, onSelect: () => setChartEdit({ query: w.query as Extract<InlineQuery, { kind: 'analysis' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query && !w.path ? [{ label: 'Edit data…', icon: <Database size={14} />, onSelect: () => setDataPick({ widgetId: w.id }) }] : []),
    ...(edit && w.query && !w.path && savable(w.query) ? [{ label: 'Save as file…', icon: <FileOutput size={14} />, onSelect: () => setSaveAsWidget(w) }] : []),
    ...(edit && w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report')
      ? [{
          label: 'Make a copy here',
          icon: <CopyPlus size={14} />,
          onSelect: () => {
            const path = w.path!;
            copyHere(path, w.type === 'report' ? 'report' : 'analysis')
              .then((query) => {
                set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === w.id ? { ...x, query, path: undefined } : x)) }));
                toast(`“${w.title}” is now a copy in this dashboard. ${path.split('/').pop()} is unchanged.`);
              })
              .catch((e) => toast(e instanceof Error ? e.message : String(e), 'error'));
          },
        }]
      : []),
    ...(w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report') ? [{ label: 'Open in editor', icon: <ExternalLink size={14} />, onSelect: () => window.open(isPrpt(w.path) ? `${CONTEXT}/api/repos/studio-reporting/reporting.new?type=designer&path=${encodeURIComponent(w.path!)}` : studioUrl(null, w.path, 'edit'), '_blank') }] : []),
    { label: 'Refresh', icon: <RefreshCw size={14} />, onSelect: () => refreshWidget(w.id) },
    ...(edit
      ? [
          ...(w.type !== 'container' ? [{ label: 'Duplicate', icon: <Copy size={14} />, onSelect: () => set((s) => duplicateWidget(s, w.id)) }] : []),
          ...moveItems(w),
          { separator: true },
          { label: 'Remove', danger: true, onSelect: () => set((s) => removeWidget(s, w.id)) },
        ]
      : []),
  ];

  /**
   * One widget's card: title bar (drag handle and menu when editing) and body. A section is a heading bar that folds
   * the widgets below it when viewing; a container draws its own grid of cards. `inner` is a card inside a container,
   * dragged by its own handle.
   */
  const renderCard = (w: DashboardWidget, inner = false): ReactNode => {
    const handle = inner ? INNER_HANDLE : 'widget-drag';
    if (w.type === 'section') {
      const isFolded = !edit && folded.has(w.id);
      const title = <span className="truncate">{edit ? w.title : interpolateTitle(w.title, params)}</span>;
      return (
        <div key={w.id} data-widget-id={w.id} className={cx('flex items-center gap-1 border-b-2 border-line px-1', flash === w.id && 'ring-2 ring-accent')}>
          {edit ? (
            <>
              <GripVertical size={14} className={cx(handle, 'cursor-move text-ink-faint')} />
              <span className={cx(handle, 'flex min-w-0 flex-1 cursor-move items-center text-base font-semibold text-ink')}>{title}</span>
              <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={`${w.title} menu`} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
            </>
          ) : (
            <button aria-expanded={!isFolded} onClick={() => toggleFold(w.id)} className="flex min-w-0 flex-1 items-center gap-1 text-left text-base font-semibold text-ink">
              {isFolded ? <ChevronRight size={16} /> : <ChevronDown size={16} />}
              {title}
            </button>
          )}
        </div>
      );
    }
    return (
      <div key={w.id} data-widget-id={w.id} className={cx('flex flex-col overflow-hidden rounded-[14px] border border-line bg-surface shadow-sm transition-shadow', flash === w.id && 'ring-2 ring-accent ring-offset-2')}>
        {(w.showTitle || edit) && (
          <div className={cx('flex h-9 shrink-0 items-center gap-1 px-2', w.showTitle && 'border-b border-line')}>
            {edit && <GripVertical size={14} className={cx(handle, 'cursor-move text-ink-faint')} />}
            <span className={cx(handle, 'min-w-0 flex-1 truncate text-sm font-semibold', !w.showTitle && 'text-ink-faint', edit && 'cursor-move')}>{w.showTitle ? (edit ? w.title : interpolateTitle(w.title, params)) : `${w.title} (title hidden)`}</span>
            {DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} />}
            <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={`${w.title} menu`} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
          </div>
        )}
        <div className={cx('relative min-h-0 flex-1', w.type === 'container' ? '' : 'p-1.5')}>
          {w.type === 'container' ? (
            <ContainerBody widget={w} edit={edit} bp={bp} rowHeight={spec.rowHeight} byId={byId} renderCard={(c) => renderCard(c, true)} onLayout={(tabId, items) => set((s) => setTabLayout(s, w.id, tabId, items))} />
          ) : (
            <WidgetBody widget={w} params={onButton && w.type === 'prompt' ? promptParams : widgetParams} setParam={onButton && w.type === 'prompt' ? holdParam : setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={spec} time={time} compareParams={compareParams} />
          )}
          {!(w.showTitle || edit) && DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} floating />}
        </div>
      </div>
    );
  };
  const pageIndex = spec.pages.findIndex((p) => p.id === pageId);
  const neighbour = spec.pages[pageIndex > 0 ? pageIndex - 1 : 1];

  return (
    <FreshnessContext.Provider value={freshnessStore}>
    <div className={cx('flex h-full flex-col', spec.theme !== 'light' && `theme-${spec.theme}`)} style={{ background: 'var(--color-canvas)' }}>
      <AppHeader kind="dashboard" title={spec.title} onTitle={(t) => set((s) => ({ ...s, title: t }))} path={file.path} dirty={file.dirty} mode={mode} onMode={setMode} onOpen={() => setOpenDlg(true)} onSave={file.save} onSaveAs={() => file.setSaveAsOpen(true)}
        onSchedule={() => setScheduleOpen(true)}
        right={
          <>
            {file.path && <ViewsMenu path={file.path} spec={spec} params={params} setAll={setAllParams} pageId={pageId} setPage={setPageChoice} />}
            <IconButton label={copied ? 'Link copied' : 'Copy link to this view (with filters)'} onClick={copyLink}>{copied ? <Check size={16} /> : <Link2 size={16} />}</IconButton>
            {assistantStatus.data?.ask && <IconButton label="Ask this dashboard" active={askOpen} onClick={() => setAskOpen(!askOpen)}><MessageCircleQuestion size={16} /></IconButton>}
            <IconButton label="Refresh all" onClick={refreshAll}><RefreshCw size={16} /></IconButton>
          </>
        }
      >
        {edit && (
          <>
            <IconButton label="Undo" disabled={!file.doc.canUndo} onClick={file.doc.undo}><Undo2 size={17} /></IconButton>
            <IconButton label="Redo" disabled={!file.doc.canRedo} onClick={file.doc.redo}><Redo2 size={17} /></IconButton>
            <Divider vertical />
            <Menu items={[{ label: 'Chart or table from data…', icon: <Database size={15} />, onSelect: () => setDataPick({}) }, { label: 'Drag fields onto the page…', icon: <GripVertical size={15} />, onSelect: () => setFieldsOpen(true) }, { label: 'Ask for a widget (describe it in words)…', icon: <Sparkles size={15} />, onSelect: () => setAssistantOpen(true) }, { label: 'Start from a cube or model (a first dashboard)…', icon: <LayoutTemplate size={15} />, onSelect: () => setStarterOpen(true) }, { label: 'Filter for a level or column of this data…', icon: <ListFilter size={15} />, onSelect: () => setFilterForOpen(true) }, { separator: true }, ...ADD.map((a) => ({ label: a.label, icon: a.icon, onSelect: () => addWidget(a.type) }))]} trigger={<Button size="sm" variant="primary"><Plus size={15} /> Add widget</Button>} />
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
            <IconButton label="Parameters (labels, defaults, names)" onClick={() => setParamsOpen(true)}><Variable size={17} /></IconButton>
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
      {back && !edit && (
        <nav aria-label="Back" className="no-print border-b border-line bg-surface px-4 py-1 text-xs">
          <a className="text-accent hover:underline" href={back.href} onClick={(e) => { e.preventDefault(); go(back.href); }}>← Back to {back.title}</a>
        </nav>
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
          setPending({});
        }}
      />
      {edit && <SettingsRestoreBar />}
      {onButton && pendingNames.length > 0 && <ApplyBar count={pendingNames.length} onApply={applyPending} onReset={() => setPending({})} />}

      {(spec.pages.length > 1 || edit) && (
        <div role="tablist" aria-label="Pages" className="no-print flex shrink-0 items-center gap-1 overflow-x-auto border-b border-line bg-surface px-3">
          {spec.pages.map((p) =>
            renaming === p.id ? (
              <input key={p.id} autoFocus defaultValue={p.title} aria-label="Page name" className="my-1 h-7 w-40 rounded border border-accent bg-surface px-1.5 text-sm outline-none"
                onBlur={(e) => { set((s) => renamePage(s, p.id, e.target.value)); setRenaming(null); }}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') e.currentTarget.blur();
                  if (e.key === 'Escape') { e.currentTarget.value = p.title; e.currentTarget.blur(); }
                }} />
            ) : (
              <button key={p.id} role="tab" aria-selected={p.id === pageId} onClick={() => setPageChoice(p.id)} onDoubleClick={() => edit && setRenaming(p.id)}
                onKeyDown={(e) => { if (edit && e.key === 'F2') { e.preventDefault(); setPageChoice(p.id); setRenaming(p.id); } }}
                title={edit ? 'Double-click or press F2 to rename' : undefined}
                className={cx('-mb-px whitespace-nowrap border-b-2 px-3 py-2 text-sm font-medium', p.id === pageId ? 'border-accent text-ink' : 'border-transparent text-ink-soft hover:text-ink')}>
                {p.title}
              </button>
            ),
          )}
          {edit && (
            <>
              <Menu
                items={[
                  { label: 'Rename page', onSelect: () => setRenaming(pageId) },
                  { label: 'Move page left', disabled: pageIndex <= 0, onSelect: () => set((s) => movePage(s, pageId, -1)) },
                  { label: 'Move page right', disabled: pageIndex >= spec.pages.length - 1, onSelect: () => set((s) => movePage(s, pageId, 1)) },
                  { separator: true },
                  spec.pages.length < 2
                    ? { label: 'Delete page (a dashboard keeps at least one)', disabled: true }
                    : { label: page.layouts.lg.length ? `Delete page (its widgets move to ${neighbour.title})` : 'Delete page', danger: true, onSelect: () => { set((s) => deletePage(s, pageId)); setPageChoice(neighbour.id); } },
                ]}
                trigger={<IconButton label="Page options"><MoreVertical size={15} /></IconButton>}
              />
              <IconButton label="Add page" onClick={() => { const r = addPage(spec); set(() => r.spec); setPageChoice(r.pageId); }}><FilePlus size={15} /></IconButton>
            </>
          )}
        </div>
      )}
      <div ref={containerRef} data-embed-scroll className="min-h-0 flex-1 overflow-auto p-2">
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
            {edit ? (
              <>
                Use <b>Add widget</b> to place saved analyses, reports, KPI tiles, filter controls, text or other Pentaho content. Drag a widget by its title bar and resize it from the corner.
                <div className="mt-3"><Button variant="primary" onClick={() => setStarterOpen(true)}><LayoutTemplate size={15} /> Start from a cube or model</Button></div>
              </>
            ) : 'Nothing to show yet.'}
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
              dropConfig={{ enabled: edit && bp === 'lg', defaultItem: { w: 6, h: 8 }, onDragOver: (e) => (e.dataTransfer?.types.includes(FIELD_MIME) ? undefined : false) }}
              onDrop={(_l, item, e) => void dropField(item, e)}
            >
              {placed.map(({ widget: w }) => renderCard(w))}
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
                  <WidgetBody widget={w} params={onButton && w.type === 'prompt' ? promptParams : widgetParams} setParam={onButton && w.type === 'prompt' ? holdParam : setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={spec} time={time} compareParams={compareParams} />
                </div>
              </section>
            ))}
            {onButton ? (
              <Button className="w-full" variant="primary" onClick={() => { applyPending(); setSheetOpen(false); }}>
                {pendingNames.length ? `Apply ${pendingNames.length === 1 ? '1 change' : `${pendingNames.length} changes`}` : 'Show results'}
              </Button>
            ) : (
              <Button className="w-full" variant="primary" onClick={() => setSheetOpen(false)}>Show results</Button>
            )}
          </div>
        </div>
      )}

      <WidgetSettings open={!!settings} onClose={() => setSettings(null)} widget={settings} dashboard={spec} onSave={saveWidget} />
      <DataPicker
        open={!!dataPick}
        editing={!!dataPick?.widgetId}
        onClose={() => setDataPick(null)}
        spec={spec}
        onPick={(query, title) => {
          const id = dataPick?.widgetId;
          // a table goes on to the builder; it's added (or changed) when the builder applies it
          if (query.kind === 'report') {
            setTableEdit({ query, title, widgetId: id });
            return;
          }
          // and a chart to the chart builder
          if (query.kind === 'analysis') {
            setChartEdit({ query, title, widgetId: id });
            return;
          }
          if (id) {
            // new data: its filters and links pointed at the old source's fields, so they start again
            set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === id ? { ...x, type: widgetTypeOf(query), query, path: undefined, bindings: undefined, linkParameter: null, viewOverride: null } : x)) }));
            toast('Data changed. Connect its filters again in Settings if it should follow them.');
            return;
          }
          const { spec: next } = addToSpec(spec, { type: widgetTypeOf(query), title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(`“${title}” added. Save the dashboard to keep it.`);
        }}
      />
      <FileDialog
        open={!!saveAsWidget}
        onOpenChange={(o) => !o && setSaveAsWidget(null)}
        mode="save"
        extensions={saveAsWidget?.query ? [extOf(saveAsWidget.query, quickPrpt.data === true)] : []}
        title={saveAsWidget?.query?.kind === 'report' ? 'Save table as' : 'Save chart as'}
        initialPath={file.path ?? undefined}
        defaultName={saveAsWidget ? `${safeName(saveAsWidget.title)}.${saveAsWidget.query ? extOf(saveAsWidget.query, quickPrpt.data === true) : 'xview'}` : undefined}
        onChoose={(p) => {
          const w = saveAsWidget;
          setSaveAsWidget(null);
          if (!w?.query) return;
          saveInlineAs(w.query, p, w.title)
            .then((saved) => {
              // the widget now shows the file, so other dashboards can share it; its filters and links stay
              set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === w.id ? { ...x, path: saved, query: undefined } : x)) }));
              toast(`Saved as ${saved.split('/').pop()}. The widget now uses that file.`);
            })
            .catch((e) => toast(e instanceof Error ? e.message : String(e), 'error'));
        }}
      />
      <FieldsPanel open={fieldsOpen && edit} onClose={() => setFieldsOpen(false)} spec={spec} />
      <ChartBuilder
        open={!!chartEdit}
        initial={chartEdit}
        editing={!!chartEdit?.widgetId}
        onClose={() => setChartEdit(null)}
        onSave={(query, title) => {
          const id = chartEdit?.widgetId;
          if (id) {
            const before = spec.widgets.find((x) => x.id === id)?.query;
            const now = query.kind === 'analysis' ? query.spec : null;
            // a different cube means the old filters and links point at levels it doesn't have
            const moved = before?.kind !== 'analysis' || !now || before.spec.catalog !== now.catalog || before.spec.cube !== now.cube;
            set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === id ? { ...x, type: 'analysis' as const, title, query, path: undefined, viewOverride: null, ...(moved ? { bindings: undefined, linkParameter: null } : {}) } : x)) }));
            if (moved) toast('Data changed. Connect its filters again in Settings if it should follow them.');
            return;
          }
          const { spec: next } = addToSpec(spec, { type: 'analysis', title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(`“${title}” added. Save the dashboard to keep it.`);
        }}
      />
      <TableBuilder
        open={!!tableEdit}
        initial={tableEdit}
        editing={!!tableEdit?.widgetId}
        onClose={() => setTableEdit(null)}
        onSave={(query, title) => {
          const id = tableEdit?.widgetId;
          if (id) {
            const before = spec.widgets.find((x) => x.id === id)?.query;
            // a different model means the old filters and links point at fields it doesn't have
            const modelOf = (q?: InlineQuery) => (q?.kind === 'report' ? `${q.spec.domain}|${q.spec.model}` : q?.kind === 'chart' ? `${q.spec.source.domain}|${q.spec.source.model}` : '');
            const moved = !modelOf(before) || modelOf(before) !== modelOf(query);
            set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === id ? { ...x, type: widgetTypeOf(query), title, query, path: undefined, viewOverride: null, ...(moved ? { bindings: undefined, linkParameter: null } : {}) } : x)) }));
            if (moved) toast('Data changed. Connect its filters again in Settings if it should follow them.');
            return;
          }
          const { spec: next } = addToSpec(spec, { type: widgetTypeOf(query), title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(`“${title}” added. Save the dashboard to keep it.`);
        }}
      />
      <AssistantDialog
        open={assistantOpen}
        onClose={() => setAssistantOpen(false)}
        folder={file.path ? file.path.slice(0, file.path.lastIndexOf('/')) || null : null}
        onCreated={(made, note) => {
          const { spec: next, widget } = addToSpec(spec, { type: made.type, title: made.title, showTitle: true, query: made.query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          setSettings(widget);
          if (note) toast(note);
        }}
      />
      <AskPanel
        open={askOpen}
        onClose={() => setAskOpen(false)}
        spec={spec}
        params={widgetParams}
        folder={file.path ? file.path.slice(0, file.path.lastIndexOf('/')) || null : null}
        onCreated={(made) => {
          const { spec: next } = addToSpec(spec, { type: 'analysis', title: made.title, showTitle: true, query: made.query, bindings: made.bindings }, { w: 6, h: 8 }, pageId);
          set(() => next);
          setMode('edit');
          toast(`“${made.title}” added. Save the dashboard to keep it.`);
        }}
      />
      <AddFilterDialog open={filterForOpen} onClose={() => setFilterForOpen(false)} spec={spec} pageId={pageId} onAdded={(next) => set(() => next)} />
      <ParametersDialog
        pageId={pageId}
        open={paramsOpen}
        onClose={() => setParamsOpen(false)}
        spec={spec}
        params={params}
        onApply={(next, renamed) => {
          set(() => next);
          if (!Object.keys(renamed).length) return;
          // the editor's current filters follow their parameters' new names
          const move = <T,>(o: Record<string, T>) => Object.fromEntries(Object.entries(o).map(([k, v]) => [renamed[k] ?? k, v]));
          setParams((p) => move(p));
          setSources((s) => move(s));
          setPending({});
        }}
      />
      <StarterDialog
        open={starterOpen}
        onClose={() => setStarterOpen(false)}
        folder={file.path ? file.path.slice(0, file.path.lastIndexOf('/')) || null : null}
        onCreated={(plan, paths) => {
          const { spec: next, pageId: onPage } = applyStarter(spec, plan, paths, pageId);
          set(() => next);
          setPageChoice(onPage);
          toast(`Added ${plan.widgets.length} widgets from ${plan.title.replace(/ overview$/, '')}. Save the dashboard to keep them.`);
        }}
      />
      <ImportDialog open={importOpen} onClose={() => setImportOpen(false)} onOpenDashboard={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <FileDialog open={openDlg} onOpenChange={setOpenDlg} mode="open" extensions={['xview', 'xtable', 'xboard']} title="Open" initialPath={file.path ?? undefined} onChoose={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <SourceLoadDialog open={sourceLoadOpen} onClose={() => setSourceLoadOpen(false)} freshness={spec.freshness} onSave={(freshness) => set((s) => ({ ...s, freshness }))} />
      <ScheduleDialog open={scheduleOpen} onClose={() => setScheduleOpen(false)} path={file.dirty ? null : file.path} title={spec.title} params={scheduleParams} />
      <FileDialog open={file.saveAsOpen} onOpenChange={file.setSaveAsOpen} mode="save" extensions={['xboard']} title="Save dashboard as" initialPath={file.path ?? undefined} defaultName={file.path ? file.path.split('/').pop() : safeName(spec.title)} onChoose={(p) => { file.setSaveAsOpen(false); file.saveTo(p); }} />
    </div>
    </FreshnessContext.Provider>
  );
}

/** Filters applied with a button (CWBA-199): how many filter changes are waiting, with Apply and Reset. */
function ApplyBar({ count, onApply, onReset }: { count: number; onApply: () => void; onReset: () => void }) {
  return (
    <div role="region" aria-label="Filter changes not applied" className="no-print flex items-center gap-2 border-b border-line bg-accent-soft px-4 py-1.5 text-xs">
      <span className="text-accent-strong">{count === 1 ? '1 filter change' : `${count} filter changes`} not applied yet</span>
      <Button size="sm" variant="ghost" className="ml-auto" onClick={onReset}>Reset</Button>
      <Button size="sm" variant="primary" onClick={onApply}>Apply</Button>
    </div>
  );
}
