/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useConsoleModal } from '@studio/common/lib/consoleModal';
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
  Tv,
  Maximize,
  LogOut,
  History,
  TrendingUp,
  MessageSquareText,
  Sigma,
  Bell,
  BellPlus,
  MessageSquare,
  MoreHorizontal,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import ReactGridLayout, { useContainerWidth, type Layout } from 'react-grid-layout';
import { AppHeader } from '@studio/common/components/AppHeader';
import { FileDialog } from '@studio/common/components/FileDialog';
import { Button, Divider, Empty, ErrorBox, IconButton, Menu, Spinner, cx, toast, type MenuItem } from '@studio/common/components/ui';
import { studioUrl } from '@studio/common/lib/route';
import { useFileDocument } from '@studio/common/lib/useFile';
import type { DashboardBreakpoint, DashboardSpec, DashboardWidget, InlineQuery, ParamValue, WidgetType } from '@studio/common/lib/types';
import { COLS, DEVICE_LABEL, DEVICE_WIDTH, breakpointFor, isCustomLayout, isFilterBar, barPrompts, oneRow, sheetFilters, resetLayout } from './responsive';
import { addPage, deletePage, hiddenBySections, homeOf, movePage, moveToContainer, moveToPage, newContainer, pageFromHash, renamePage, setTabLayout, withPageInHash } from './pages';
import { ContainerBody, INNER_HANDLE } from './Container';
import { AssistantDialog } from './AssistantDialog';
import { DataPicker } from './DataPicker';
import { TableBuilder } from './TableBuilder';
import { ChartBuilder } from './ChartBuilder';
import { FieldsPanel } from './FieldsPanel';
import { dashboardShows, SettingsRestoreBar } from './SettingsRestoreBar';
import { FIELD_MIME, readDragged, startFromField } from './fieldStart';
import { copyHere, extOf, savable, saveInlineAs } from './saveInline';
import { isPrpt, quickReportsArePrpt } from './prptReports';
import { isNoAccess, useBuilderSettings, widgetTypeOf, noAccessText } from './builder';
import { AdminTools, PreviewBanner, usePreviewSwitch } from './AdminTools';
import { usePreview } from './preview';
import { recordUsage, useUsageRecorder } from './usage';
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
import { importFromHash, withoutImport } from './importer/importTarget';
import { addWidget as addToSpec, duplicateWidget, migrateDashboard, newDashboard, placedWidgets, removeWidget, setDependsOn, setLayout, withDashboardRefresh } from './spec';
import { REFRESH_CHOICES, refreshLabel, useDashboardRefresh } from './refresh';
import { WidgetBody } from './widgets';
import { WidgetSettings } from './WidgetSettings';
import { safeName } from '@studio/common/lib/export';
import { ScheduleDialog } from '@studio/common/components/ScheduleDialog';
import type { ParamSource, ScheduleParamDef } from '@studio/common/lib/schedule';
import { dashboardExec, withInsightUnits } from './exec';
import { dashboardTexts as t } from '../i18n/dashboard';
import { withNode } from './withNode';
import { BUILT_IN_THEMES, COMPANY_THEME, brandApi, companyTheme, resolveTheme, themesApi } from './themes';
import { BrandThemesDialog } from './BrandThemesDialog';
import { MetricsDialog } from './MetricsDialog';
import { AlertDialog, GroupStopBanner, alertStopJob } from './AlertDialog';
import { alertable, useAlertsMe } from './alerts';
import { widgetsTexts as tw } from '../i18n/widgets';
import { KioskDialog } from './KioskDialog';
import { kioskFromHash, useKiosk, type KioskOptions } from './kiosk';
import { EmbedSitesDialog, EmbedSitesIcon, useEmbedStatus } from './EmbedSites';
import { ChartExtrasDialog } from './ChartExtrasDialog';
import { TableExtrasDialog } from './TableExtrasDialog';
import { VersionHistory, versionAuthor, versionDate, versionsKey } from './VersionHistory';
import type { SavedVersion } from './versions';
import { AnnotationLayer, AnnotationsDialog } from './Annotations';
import { isArrow, nudge, placeText } from './a11y';
import { CommentsContext, commentsApi, commentsKey, type CommentAnchor, type CommentsContextValue } from './comments';
import { CommentStrip, CommentsPanel, MentionsButton } from './CommentsPanel';
import type { PivotModel } from '@studio/common/lib/pivot';

/** Widgets whose data has a fetch time (CWBA-143). */
const DATA_WIDGETS = new Set(['analysis', 'kpi', 'report']);

export function DashboardApp({ path, mode }: { path: string | null; mode: 'edit' | 'view' }) {
  const file = useFileDocument<DashboardSpec>('dashboard', path, migrateDashboard);
  // a kiosk address (CWBA-166): read once, as the page opens
  const [kiosk] = useState<KioskOptions | null>(() => kioskFromHash(window.location.hash));
  useEffect(() => {
    if (!path && !file.doc.value) file.doc.replace(newDashboard());
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [path]);
  if (file.loading) return <div className="flex h-full items-center justify-center"><Spinner label={t('app.opening')} /></div>;
  if (file.loadError) return <ErrorBox error={file.loadError} />;
  if (!file.doc.value) return null;
  return <Board file={file} spec={file.doc.value} initialMode={path ? (kiosk ? 'view' : mode) : 'edit'} kiosk={path ? kiosk : null} />;
}

type FileDoc = ReturnType<typeof useFileDocument<DashboardSpec>>;

/** An old version shown read only (CWBA-163): a document that can't be changed or saved. */
function readOnlyFile(spec: DashboardSpec, path: string | null): FileDoc {
  const none = () => {};
  return {
    doc: { value: spec, set: none, replace: none, undo: none, redo: none, canUndo: false, canRedo: false, dirtyCount: 0 },
    path,
    dirty: false,
    loading: false,
    loadError: null,
    save: async () => {},
    saveTo: async () => {},
    saveAsOpen: false,
    setSaveAsOpen: none,
    setPrepare: none,
    ext: 'xboard',
  } as unknown as FileDoc;
}

/** What the read-only preview of an old version shows and offers (CWBA-163). */
interface PreviewOf {
  version: SavedVersion;
  onBack: () => void;
  onRestore: () => void;
}

type AddType = 'analysis' | 'report' | 'kpi' | 'prompt' | 'text' | 'embed' | 'section' | 'container';
/** The widgets "Add widget" offers; labels come from t('add.<type>') when the menu is drawn. */
const ADD: { type: AddType & WidgetType; icon: React.ReactNode; w: number; h: number }[] = [
  { type: 'analysis', icon: <BarChart3 size={15} />, w: 6, h: 8 },
  { type: 'report', icon: <FileSpreadsheet size={15} />, w: 6, h: 8 },
  { type: 'kpi', icon: <Gauge size={15} />, w: 6, h: 4 },
  { type: 'prompt', icon: <ListFilter size={15} />, w: 3, h: 3 },
  { type: 'text', icon: <Type size={15} />, w: 4, h: 3 },
  { type: 'embed', icon: <SquareArrowOutUpRight size={15} />, w: 6, h: 8 },
  { type: 'section', icon: <Heading size={15} />, w: 12, h: 1 },
  { type: 'container', icon: <PanelsTopLeft size={15} />, w: 12, h: 8 },
];

function Board({ file, spec, initialMode, previewOf, kiosk = null }: { file: FileDoc; spec: DashboardSpec; initialMode: 'edit' | 'view'; previewOf?: PreviewOf; kiosk?: KioskOptions | null }) {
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
      window.prompt(t('copyPrompt'), window.location.href);
    }
  };
  const [settings, setSettings] = useState<DashboardWidget | null>(null);
  const [openDlg, setOpenDlg] = useState(false);
  const [importOpen, setImportOpen] = useState(false);
  // Files' "Import as Helix dashboard" (CWBA-1018): #import=<path> proposes an import, confirmed in the dialog. It is
  // taken off the address at once, so a reload or Back doesn't ask again.
  const [importSource, setImportSource] = useState<string | null>(() => {
    const source = importFromHash(window.location.hash);
    if (source) window.history.replaceState(window.history.state, '', `${window.location.pathname}${window.location.search}${withoutImport(window.location.hash)}`);
    return source;
  });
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
  // CWBA-164: administrators may preview as a role and read the usage report; views of saved dashboards are recorded
  const builderSettings = useBuilderSettings();
  const switchPreview = usePreviewSwitch();
  useEffect(() => () => switchPreview(null, null), []); // a preview ends with the dashboard
  // a preview is for viewing: editing tools (assistant, starter, builders) would read sources as the administrator
  useEffect(() => {
    if (edit) switchPreview(null, null);
  }, [edit]);
  const rolePreview = usePreview();
  useUsageRecorder(file.path, !edit);
  const [askOpen, setAskOpen] = useState(false);
  // opened from a linked dashboard in this tab (CWBA-155): the way back, read once
  const [back] = useState(() => backLink(window.location.hash));
  const qc = useQueryClient();
  const { width, containerRef, mounted } = useContainerWidth();
  const [scheduleOpen, setScheduleOpen] = useState(false);
  // brand themes (CWBA-166): the administrator's list, and the theme this dashboard shows
  const brand = useQuery({ queryKey: ['brand-themes'], queryFn: themesApi.list, staleTime: 300_000, retry: false });
  // CWBA-1492: the Company theme, from the server's published brand
  const serverBrand = useQuery({ queryKey: ['helix-brand'], queryFn: brandApi.get, staleTime: 300_000, retry: false });
  const company = companyTheme(serverBrand.data);
  const look = resolveTheme(String(spec.theme), brand.data?.themes, company);
  // charts take the brand theme's colours (CWBA-796); the dashboard's palette, when picked, wins in the widget
  const brandColors = look.theme?.chart;
  const widgetSpec = useMemo(() => (brandColors?.length ? { ...spec, chartColors: brandColors } : spec), [spec, brandColors]);
  const [brandOpen, setBrandOpen] = useState(false);
  // the certified metrics catalog (CWBA-160)
  const [metricsOpen, setMetricsOpen] = useState(false);
  // smart alerts (CWBA-158): the reader's own, on a saved dashboard they're viewing
  const [alertFor, setAlertFor] = useState<DashboardWidget | null>(null);
  const alertsOn = !!file.path && !edit && !previewOf && !file.dirty;
  // a group alert's stop link (CWBA-809)
  const [stopJob] = useState(() => alertStopJob(window.location.search));
  const alertsMe = useAlertsMe(file.path, alertsOn);
  const alertWidgets = new Set(alertsMe.data?.widgets ?? []);
  const [kioskOpen, setKioskOpen] = useState(false);
  // version history (CWBA-163): the list, an old version being looked at, and a restore waiting to be saved
  const [historyOpen, setHistoryOpen] = useState(false);
  const embedStatus = useEmbedStatus(file.path);
  const [embedOpen, setEmbedOpen] = useState(false);
  // comments on points (CWBA-162): on a saved dashboard, not on an old version's preview
  const commentsOn = !!file.path && !previewOf;
  const commentList = useQuery({ queryKey: commentsKey(file.path ?? ''), queryFn: () => commentsApi.list(file.path!), enabled: commentsOn, retry: false, staleTime: 30_000 });
  // every comment control waits for the server to answer: a server without comments (or a failed list) shows none
  const commentsReady = commentsOn && commentList.isSuccess;
  const [commenting, setCommenting] = useState<{ widget: string; anchor: CommentAnchor | null } | null>(null);
  const commentModels = useRef(new Map<string, PivotModel | undefined>());
  const setCommentModel = useCallback((id: string, m: PivotModel | undefined) => void commentModels.current.set(id, m), []);
  const openComments = useCallback((widget: string, anchor?: CommentAnchor | null) => setCommenting({ widget, anchor: anchor ?? null }), []);
  const commentsCtx = useMemo<CommentsContextValue | null>(
    () => (commentsReady ? { comments: commentList.data?.comments ?? [], open: openComments, setModel: setCommentModel } : null),
    [commentsReady, commentList.data, openComments, setCommentModel],
  );
  const [preview, setPreview] = useState<{ version: SavedVersion; spec: DashboardSpec } | null>(null);
  const [restoring, setRestoring] = useState<DashboardSpec | null>(null);
  const restore = (v: SavedVersion, old: DashboardSpec) => {
    const date = versionDate(v);
    if (!window.confirm(t(file.dirty ? 'history.restoreDirty' : 'history.restoreConfirm', { date }))) return;
    // an edit like any other (Undo takes it back), saved at once as the newest version; the snapshots are made again
    const { exec: _, ...rest } = old;
    const next = rest as DashboardSpec;
    setHistoryOpen(false);
    setPreview(null);
    set(() => next);
    setRestoring(next);
  };
  useEffect(() => {
    if (!restoring || spec !== restoring) return;
    setRestoring(null);
    void file.save().then(() => {
      if (file.path) void qc.invalidateQueries({ queryKey: versionsKey(file.path) });
    });
  }, [restoring, spec, file, qc]);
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
    recordUsage({ type: 'filter', parameter: name, count: v.length, ...(from ? { widget: from } : {}) }); // CWBA-164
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
      next = { ...next, parameters: next.parameters.map((p) => (p.name === 'period' ? { ...p, label: t('defaults.period'), defaults: DEFAULT_PERIOD } : p)) };
      return { ...next, time: { parameter: 'period' } };
    });
  // a chip's source widget is outlined for a moment
  const [flash, setFlash] = useState<string | null>(null);
  // the chart widget whose forecast, targets and events are being edited (CWBA-168)
  const [extrasFor, setExtrasFor] = useState<string | null>(null);
  // the table widget whose trend column and data bars are being edited (CWBA-793)
  const [tableFor, setTableFor] = useState<string | null>(null);
  // accessibility (CWBA-167): the widget whose annotations are being edited, and what a keyboard move announced
  const [annotating, setAnnotating] = useState<string | null>(null);
  const [announced, setAnnounced] = useState('');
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
  // kiosk mode (CWBA-166): pages in turn, data refreshed, session kept alive
  useKiosk(kiosk, spec.pages.map((p) => p.id), pageId, setPageChoice, refreshAll);
  useEffect(() => {
    if (spec.pages.length > 1) recordUsage({ type: 'page', page: pageId }); // CWBA-164
  }, [pageId, spec.pages.length]);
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
  const sheet = useMemo(() => (bp === 'sm' ? placedWidgets(spec, pageId, 'lg').flatMap(({ widget }) => sheetFilters(widget, byId)) : []), [spec, pageId, bp, byId]);
  const [sheetOpen, setSheetOpen] = useState(false);
  // CWBA-829: the phone filters sheet covers the page, so the Helix console is blocked behind it too.
  useConsoleModal(sheetOpen && !edit && sheet.length > 0);
  const page = spec.pages.find((p) => p.id === pageId) ?? spec.pages[0];
  const layout: Layout = useMemo(() => placed.map(({ item, widget }) => ({ ...item, minW: Math.min(2, COLS[bp]), minH: oneRow(widget, byId) ? 1 : 2 })), [placed, bp, byId]);
  const store = (l: Layout) => set((s) => setLayout(s, pageId, bp, l.map(({ i, x, y, w, h }) => ({ i, x, y, w, h }))));
  // desktop keeps every change (as before); tablet and phone are stored only once the designer moves something, so
  // the automatic arrangement isn't saved by merely looking at it
  // only edits are stored: viewing (with folded sections, say) never rewrites the layout
  // a keyboard move (CWBA-167) waits for the grid to show it: a layout the grid reports before then is an older one
  const keyed = useRef<{ i: string; x: number; w: number; h: number; at: number } | null>(null);
  const onLayoutChange = (l: Layout) => {
    const k = keyed.current;
    if (k && Date.now() - k.at < 2000) {
      const it = l.find((x) => x.i === k.i);
      if (!it || it.x !== k.x || it.w !== k.w || it.h !== k.h) return;
      keyed.current = null;
    }
    if (edit && bp === 'lg') store(l);
  };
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
      toast(t('toast.addedDropped', { title }));
    } catch (err) {
      toast(isNoAccess(err) ? noAccessText(err) : err instanceof Error ? err.message : String(err), 'error');
    }
  };
  const addWidget = (type: WidgetType) => {
    const def = ADD.find((a) => a.type === type)!;
    const partial = {
      type,
      title: t(`newWidget.${def.type}`),
      showTitle: type !== 'text',
      text: type === 'text' ? t('newWidget.textBody', { example: '{parameter}' }) : undefined,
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
        : spec.widgets.flatMap((c) => (c.container ? c.container.tabs.filter((x) => !(home?.kind === 'container' && home.tabId === x.id)).map((tab) => ({ c, tab })) : []));
    if (!pages.length && !targets.length) return [];
    return [
      { separator: true },
      ...pages.map((p) => ({ label: home?.kind === 'container' ? t('widgetMenu.moveOut', { page: p.title }) : t('widgetMenu.moveTo', { page: p.title }), icon: <ArrowRightLeft size={14} />, onSelect: () => { set((s) => moveToPage(s, w.id, p.id)); setPageChoice(p.id); } })),
      ...targets.map(({ c, tab }) => ({ label: c.container!.tabs.length > 1 ? t('widgetMenu.moveIntoTab', { container: c.title, tab: tab.title }) : t('widgetMenu.moveInto', { container: c.title }), icon: <PanelsTopLeft size={14} />, onSelect: () => set((s) => moveToContainer(s, w.id, c.id, tab.id)) })),
    ];
  };
  const widgetMenu = (w: DashboardWidget): MenuItem[] => [
    ...(commentsReady && w.type !== 'container' && w.type !== 'section' ? [{ label: t('comments.menu'), icon: <MessageSquare size={14} />, onSelect: () => openComments(w.id) }] : []),
    ...(edit ? [{ label: t('widgetMenu.settings'), icon: <Settings2 size={14} />, onSelect: () => setSettings(w) }] : []),
    ...(edit && w.query?.kind === 'report' && !w.path ? [{ label: t('widgetMenu.editTable'), icon: <Table2 size={14} />, onSelect: () => setTableEdit({ query: w.query as Extract<InlineQuery, { kind: 'report' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query?.kind === 'chart' && !w.path ? [{ label: t('widgetMenu.editChart'), icon: <BarChart3 size={14} />, onSelect: () => setTableEdit({ query: w.query as Extract<InlineQuery, { kind: 'chart' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query?.kind === 'analysis' && w.type === 'analysis' && !w.path ? [{ label: t('widgetMenu.editChart'), icon: <BarChart3 size={14} />, onSelect: () => setChartEdit({ query: w.query as Extract<InlineQuery, { kind: 'analysis' }>, title: w.title, widgetId: w.id }) }] : []),
    ...(edit && w.query && !w.path ? [{ label: t('widgetMenu.editData'), icon: <Database size={14} />, onSelect: () => setDataPick({ widgetId: w.id }) }] : []),
    ...(edit && w.query && !w.path && savable(w.query) ? [{ label: t('widgetMenu.saveAsFile'), icon: <FileOutput size={14} />, onSelect: () => setSaveAsWidget(w) }] : []),
    ...(edit && w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report')
      ? [{
          label: t('widgetMenu.copyHere'),
          icon: <CopyPlus size={14} />,
          onSelect: () => {
            const path = w.path!;
            copyHere(path, w.type === 'report' ? 'report' : 'analysis')
              .then((query) => {
                set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === w.id ? { ...x, query, path: undefined } : x)) }));
                toast(t('toast.copiedHere', { title: w.title, file: path.split('/').pop() }));
              })
              .catch((e) => toast(e instanceof Error ? e.message : String(e), 'error'));
          },
        }]
      : []),
    ...(w.path && (w.type === 'analysis' || w.type === 'kpi' || w.type === 'report') ? [{ label: t('widgetMenu.openEditor'), icon: <ExternalLink size={14} />, onSelect: () => window.open(isPrpt(w.path) ? `${CONTEXT}/api/repos/studio-reporting/reporting.new?type=designer&path=${encodeURIComponent(w.path!)}` : studioUrl(null, w.path, 'edit'), '_blank') }] : []),
    { label: t('widgetMenu.refresh'), icon: <RefreshCw size={14} />, onSelect: () => refreshWidget(w.id) },
    ...(alertsOn && alertable(w) ? [{ label: tw('alerts.menu'), icon: <BellPlus size={14} />, onSelect: () => setAlertFor(w) }] : []),
    ...(edit
      ? [
          ...(w.type !== 'container' ? [{ label: t('widgetMenu.duplicate'), icon: <Copy size={14} />, onSelect: () => set((s) => duplicateWidget(s, w.id)) }] : []),
          ...(w.type === 'analysis' ? [{ label: t('extras.menu'), icon: <TrendingUp size={14} />, onSelect: () => setExtrasFor(w.id) }] : []),
          ...(w.type === 'analysis' ? [{ label: t('tableExtras.menu'), icon: <Table2 size={14} />, onSelect: () => setTableFor(w.id) }] : []),
          ...(w.type !== 'container' && w.type !== 'section' ? [{ label: t('annotate.menu'), icon: <MessageSquareText size={14} />, onSelect: () => setAnnotating(w.id) }] : []),
          ...moveItems(w),
          { separator: true },
          { label: t('widgetMenu.remove'), danger: true, onSelect: () => set((s) => removeWidget(s, w.id)) },
        ]
      : []),
  ];

  /**
   * One widget's card: title bar (drag handle and menu when editing) and body. A section is a heading bar that folds
   * the widgets below it when viewing; a container draws its own grid of cards. `inner` is a card inside a container,
   * dragged by its own handle.
   */
  /** A widget moved or resized one grid step with the keyboard (CWBA-167): arrows move, Shift and arrows resize. */
  const keyArrange = (w: DashboardWidget, e: React.KeyboardEvent) => {
    if (!isArrow(e.key)) return;
    e.preventDefault();
    const next = nudge(placed.map(({ item }) => item), w.id, e.key, e.shiftKey, COLS[bp], { w: Math.min(2, COLS[bp]), h: oneRow(w, byId) ? 1 : 2 });
    if (!next) {
      setAnnounced(t('a11y.edge', { title: w.title }));
      return;
    }
    const moved = next.find((it) => it.i === w.id)!;
    keyed.current = { ...moved, at: Date.now() };
    set((s) => setLayout(s, pageId, bp, next));
    setAnnounced(placeText(w.title, moved, e.shiftKey));
  };
  /** The drag handle: a button on the page's grid, so the keyboard can move the widget too; inside a container, drag only. */
  const grip = (w: DashboardWidget, handle: string, inner: boolean) =>
    inner ? (
      <GripVertical size={14} className={cx(handle, 'cursor-move text-ink-faint')} />
    ) : (
      <button
        type="button"
        className={cx(handle, 'cursor-move rounded text-ink-faint hover:text-ink focus-visible:outline focus-visible:outline-2 focus-visible:outline-accent')}
        aria-label={t('a11y.handle', { title: w.title })}
        aria-describedby="widget-move-hint"
        data-move-handle={w.id}
        onKeyDown={(e) => keyArrange(w, e)}
      >
        <GripVertical size={14} aria-hidden />
      </button>
    );
  const renderCard = (w: DashboardWidget, inner = false): ReactNode => {
    const handle = inner ? INNER_HANDLE : 'widget-drag';
    if (w.type === 'section') {
      const isFolded = !edit && folded.has(w.id);
      const title = <span className="truncate">{edit ? w.title : interpolateTitle(w.title, params)}</span>;
      return (
        <div key={w.id} data-widget-id={w.id} className={cx('flex items-center gap-1 border-b-2 border-line px-1', flash === w.id && 'ring-2 ring-accent')}>
          {edit ? (
            <>
              {grip(w, handle, inner)}
              <span className={cx(handle, 'flex min-w-0 flex-1 cursor-move items-center text-base font-semibold text-ink')}>{title}</span>
              <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={t('widgetMenu.menu', { title: w.title })} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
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
    const menuButton = (x: DashboardWidget) => <Menu items={widgetMenu(x)} align="end" trigger={<button aria-label={t('widgetMenu.menu', { title: x.title })} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />;
    // a filter with its label beside the box, in one row with no title bar (CWBA-849); in a filter bar it has no card
    if (w.type === 'prompt' && w.prompt?.inline) {
      return (
        <div key={w.id} data-widget-id={w.id} data-inline-prompt className={cx('flex h-full min-w-0 items-center gap-2', !inner && 'rounded-[14px] border border-line bg-surface px-2 shadow-sm', flash === w.id && 'ring-2 ring-accent')}>
          {edit && !inner && grip(w, handle, inner)}
          <span className="max-w-[45%] shrink-0 truncate text-sm font-medium text-ink-soft">{edit ? w.title : interpolateTitle(w.title, params)}</span>
          <div className="h-8 min-w-0 flex-1">
            <WidgetBody widget={w} params={onButton ? promptParams : widgetParams} setParam={onButton ? holdParam : setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={widgetSpec} time={time} compareParams={compareParams} />
          </div>
          {edit && menuButton(w)}
        </div>
      );
    }
    // a filter bar: its filters side by side in one row, wrapping when the page is narrow (CWBA-849)
    if (isFilterBar(w, byId)) {
      return (
        <div key={w.id} data-widget-id={w.id} data-filter-bar className={cx('flex items-center gap-1 overflow-auto rounded-[14px] border border-line bg-surface px-2 shadow-sm', flash === w.id && 'ring-2 ring-accent')}>
          {edit && grip(w, handle, inner)}
          <div role="group" aria-label={w.title} className="flex min-w-0 flex-1 flex-wrap items-center gap-x-4 gap-y-1 py-0.5">
            {barPrompts(w, byId).map(({ widget, w: cols }) => (
              <div key={widget.id} className="h-8 min-w-[12rem]" style={{ flex: `1 1 calc(${((cols / 12) * 100).toFixed(2)}% - 1rem)` }}>{renderCard(widget, true)}</div>
            ))}
          </div>
          {edit && menuButton(w)}
        </div>
      );
    }
    return (
      <div key={w.id} data-widget-id={w.id} className={cx('flex flex-col overflow-hidden rounded-[14px] border border-line bg-surface shadow-sm transition-shadow', flash === w.id && 'ring-2 ring-accent ring-offset-2')}>
        {(w.showTitle || edit) && (
          <div className={cx('flex h-9 shrink-0 items-center gap-1 px-2', w.showTitle && 'border-b border-line')}>
            {edit && grip(w, handle, inner)}
            {/* a hidden title shows greyed with a badge, not as part of the text (CWBA-785, DB2) */}
            <span className={cx(handle, 'flex min-w-0 flex-1 items-center gap-1.5 text-sm font-semibold', !w.showTitle && 'text-ink-faint', edit && 'cursor-move')}>
              <span className="min-w-0 truncate">{w.showTitle && !edit ? interpolateTitle(w.title, params) : w.title}</span>
              {!w.showTitle && <span className="shrink-0 rounded bg-sunken px-1.5 py-px text-xs font-medium text-ink-soft" title={t('widgetMenu.titleHidden', { title: w.title })}>{t('widgetMenu.hiddenBadge')}</span>}
            </span>
            {DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} />}
            {alertsOn && alertWidgets.has(w.id) && <span role="img" aria-label={tw('alerts.bell', { widget: w.title })} title={tw('alerts.bell', { widget: w.title })} className="text-ink-faint"><Bell size={13} /></span>}
            <Menu items={widgetMenu(w)} align="end" trigger={<button aria-label={t('widgetMenu.menu', { title: w.title })} className="rounded p-1 text-ink-faint hover:bg-sunken hover:text-ink"><MoreVertical size={15} /></button>} />
          </div>
        )}
        <div className={cx('relative min-h-0 flex-1', w.type === 'container' ? '' : 'p-1.5')}>
          {w.type === 'container' ? (
            <ContainerBody widget={w} edit={edit} bp={bp} rowHeight={spec.rowHeight} byId={byId} renderCard={(c) => renderCard(c, true)} onLayout={(tabId, items) => set((s) => setTabLayout(s, w.id, tabId, items))} />
          ) : (
            <WidgetBody widget={w} params={onButton && w.type === 'prompt' ? promptParams : widgetParams} setParam={onButton && w.type === 'prompt' ? holdParam : setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={widgetSpec} time={time} compareParams={compareParams} />
          )}
          {w.type !== 'container' && <AnnotationLayer marks={w.annotations} />}
          {!(w.showTitle || edit) && DATA_WIDGETS.has(w.type) && <FreshnessBadge widgetId={w.id} staleAfterMinutes={spec.freshness?.staleAfterMinutes} load={sourceLoad} floating />}
        </div>
        {commentsCtx && w.type !== 'container' && <CommentStrip widget={w.id} comments={commentsCtx.comments} onOpen={(a) => openComments(w.id, a)} />}
      </div>
    );
  };
  const pageIndex = spec.pages.findIndex((p) => p.id === pageId);
  const neighbour = spec.pages[pageIndex > 0 ? pageIndex - 1 : 1];

  // an old version, read only, in place of the dashboard; this one keeps its state (and unsaved changes) meanwhile
  if (preview) {
    const p = preview;
    return (
      <Board
        key={`preview-${p.version.id}`}
        file={readOnlyFile(p.spec, file.path)}
        spec={p.spec}
        initialMode="view"
        previewOf={{ version: p.version, onBack: () => setPreview(null), onRestore: () => restore(p.version, p.spec) }}
      />
    );
  }

  return (
    <FreshnessContext.Provider value={freshnessStore}>
    <CommentsContext.Provider value={commentsCtx}>
    <div data-dashboard-theme={String(spec.theme)} className={cx('flex h-full flex-col', look.className, kiosk && 'kiosk')} style={{ background: 'var(--color-canvas)', ...look.style }}>
      {!kiosk && <AppHeader kind="dashboard" title={spec.title} onTitle={previewOf ? undefined : (t) => set((s) => ({ ...s, title: t }))} path={file.path} dirty={file.dirty} mode={mode} onMode={previewOf ? undefined : setMode} onOpen={() => setOpenDlg(true)} onSave={file.save} onSaveAs={() => file.setSaveAsOpen(true)}
        onSchedule={previewOf ? undefined : () => setScheduleOpen(true)}
        right={
          <>
            {file.path && !previewOf && <ViewsMenu path={file.path} spec={spec} params={params} setAll={setAllParams} pageId={pageId} setPage={setPageChoice} />}
            {!previewOf && !edit && <AdminTools path={file.path} admin={!!builderSettings.data?.admin} />}
            {commentsReady && <MentionsButton />}
            {assistantStatus.data?.ask && !previewOf && !rolePreview && <IconButton label={t('header.ask')} active={askOpen} onClick={() => setAskOpen(!askOpen)}><MessageCircleQuestion size={16} /></IconButton>}
            {!edit && <IconButton label={t('header.refreshAll')} onClick={refreshAll}><RefreshCw size={16} /></IconButton>}
            {copied && <span role="status" className="text-xs text-ink-soft">{t('header.linkCopied')}</span>}
            {/* the rarer actions in one menu with text (CWBA-785, DB1) */}
            <Menu
              align="end"
              items={[
                ...(file.path && !previewOf ? [{ label: t('history.button'), icon: <History size={15} />, onSelect: () => setHistoryOpen(true) }] : []),
                { label: t('header.copyLink'), icon: <Link2 size={15} />, onSelect: copyLink },
                ...(file.path && !previewOf ? [{ label: t('kiosk.button'), icon: <Tv size={15} />, onSelect: () => setKioskOpen(true) }] : []),
                ...(!previewOf && !rolePreview && embedStatus.data?.enabled ? [{ label: t('embedSites.button'), icon: <EmbedSitesIcon size={15} />, onSelect: () => setEmbedOpen(true) }] : []),
                ...(edit
                  ? [
                      { separator: true },
                      { label: tw('metrics.title'), icon: <Sigma size={15} />, onSelect: () => setMetricsOpen(true) },
                      { label: t('header.importXdash'), icon: <FileInput size={15} />, onSelect: () => setImportOpen(true) },
                    ]
                  : []),
              ]}
              trigger={<IconButton label={t('header.more')}><MoreHorizontal size={16} /></IconButton>}
            />
            {embedStatus.data && <EmbedSitesDialog open={embedOpen} onClose={() => setEmbedOpen(false)} status={embedStatus.data} path={file.path} />}
          </>
        }
      >
        {edit && (
          <>
            <IconButton label={t('header.undo')} disabled={!file.doc.canUndo} onClick={file.doc.undo}><Undo2 size={17} /></IconButton>
            <IconButton label={t('header.redo')} disabled={!file.doc.canRedo} onClick={file.doc.redo}><Redo2 size={17} /></IconButton>
            <Divider vertical />
            <Menu items={[{ label: t('add.fromData'), icon: <Database size={15} />, onSelect: () => setDataPick({}) }, { label: t('add.dragFields'), icon: <GripVertical size={15} />, onSelect: () => setFieldsOpen(true) }, { label: t('add.ask'), icon: <Sparkles size={15} />, onSelect: () => setAssistantOpen(true) }, { label: t('add.starter'), icon: <LayoutTemplate size={15} />, onSelect: () => setStarterOpen(true) }, { label: t('add.filterFor'), icon: <ListFilter size={15} />, onSelect: () => setFilterForOpen(true) }, { separator: true }, ...ADD.map((a) => ({ label: t(`add.${a.type}`), icon: a.icon, onSelect: () => addWidget(a.type) }))]} trigger={<Button size="sm" variant="primary"><Plus size={15} /> {t('add.button')}</Button>} />
            {/* Layout and Data as labelled menus; Theme stays (CWBA-785, DB1) */}
            <Menu
              items={[
                { label: t('header.deviceLayout'), disabled: true },
                ...(['lg', 'md', 'sm'] as const).map((d) => ({
                  label: DEVICE_LABEL[d](),
                  icon: d === 'lg' ? <Monitor size={15} /> : d === 'md' ? <Tablet size={15} /> : <Smartphone size={15} />,
                  checked: device === d,
                  onSelect: () => setDevice(d),
                })),
              ]}
              trigger={
                <Button size="sm" aria-label={t('header.layoutMenu', { device: DEVICE_LABEL[device]() })}>
                  {device === 'lg' ? <Monitor size={15} /> : device === 'md' ? <Tablet size={15} /> : <Smartphone size={15} />}
                  {t('header.layout')}
                  <ChevronDown size={13} />
                </Button>
              }
            />
            <Menu
              items={[
                { label: t('header.refreshAll'), icon: <RefreshCw size={15} />, onSelect: refreshAll },
                {
                  label: t('header.autoRefresh'),
                  icon: <TimerReset size={15} />,
                  children: [
                    { label: t('header.autoRefreshHeading'), disabled: true },
                    ...REFRESH_CHOICES.map((n) => ({ label: refreshLabel(n), checked: (spec.refresh?.seconds ?? 0) === n, onSelect: () => set((s) => withDashboardRefresh(s, n)) })),
                  ],
                },
                {
                  label: t('header.freshness'),
                  icon: <Clock3 size={15} />,
                  children: [
                    { label: t('header.warnOlder'), disabled: true },
                    ...STALE_CHOICES.map((n) => ({ label: staleLabel(n), checked: (spec.freshness?.staleAfterMinutes ?? 0) === n, onSelect: () => set((s) => ({ ...s, freshness: withStaleAfter(s.freshness, n) })) })),
                    { label: spec.freshness?.sourceLoad ? t('header.sourceLoadOf', { source: sourceLoadLabel(spec.freshness.sourceLoad) }) : t('header.sourceLoad'), onSelect: () => setSourceLoadOpen(true) },
                  ],
                },
                { separator: true },
                ...(!spec.time ? [{ label: t('header.addPeriod'), icon: <CalendarRange size={15} />, onSelect: addPeriod }] : []),
                { label: t('header.parameters'), icon: <Variable size={15} />, onSelect: () => setParamsOpen(true) },
              ]}
              trigger={
                <Button size="sm">
                  <Database size={15} />
                  {t('header.data')}
                  <ChevronDown size={13} />
                </Button>
              }
            />
            <Menu
              items={[
                ...BUILT_IN_THEMES.map((th) => ({ label: t(`header.themes.${th}`), checked: spec.theme === th, onSelect: () => set((s) => ({ ...s, theme: th })) })),
                ...(company ? [{ label: company.name, hint: t('header.themes.company'), checked: spec.theme === COMPANY_THEME, onSelect: () => set((s) => ({ ...s, theme: COMPANY_THEME })) }] : []),
                ...(brand.data?.themes.length ? [{ separator: true }, { label: t('brand.heading'), disabled: true }] : []),
                ...(brand.data?.themes ?? []).map((th) => ({ label: th.name, checked: spec.theme === th.id, onSelect: () => set((s) => ({ ...s, theme: th.id })) })),
                ...(brand.data?.admin ? [{ separator: true }, { label: t('brand.manage'), onSelect: () => setBrandOpen(true) }] : []),
                // chart colours for every chart (CWBA-167): a colour-blind-safe palette, or each chart's own
                { separator: true },
                { label: `${t('palette.heading')}: ${t('palette.own')}`, checked: !spec.palette, onSelect: () => set(({ palette: _, ...s }) => s as DashboardSpec) },
                { label: `${t('palette.heading')}: ${t('palette.colorblind')}`, checked: spec.palette === 'colorblind', onSelect: () => set((s) => ({ ...s, palette: 'colorblind' })) },
              ]}
              trigger={
                <Button size="sm">
                  <Palette size={15} />
                  {t('header.theme')}
                  <ChevronDown size={13} />
                </Button>
              }
            />
          </>
        )}
      </AppHeader>}
      {look.theme?.logo && (
        <div className="flex shrink-0 items-center gap-3 border-b border-line bg-surface px-4 py-1.5">
          <img src={look.theme.logo} alt={t('brand.logoAlt', { name: look.theme.name })} className={cx('max-w-[200px] object-contain', kiosk ? 'h-12' : 'h-8')} />
          {kiosk && <span className="truncate text-2xl font-semibold text-ink">{interpolateTitle(spec.title, params)}</span>}
        </div>
      )}
      <PreviewBanner />

      {!previewOf && !kiosk && stopJob && <GroupStopBanner job={stopJob} />}
      {previewOf && (
        <div role="status" className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-accent-soft px-4 py-2 text-sm text-ink">
          <History size={15} aria-hidden />
          <span className="min-w-0 flex-1">{t('history.previewBanner', { date: versionDate(previewOf.version), author: versionAuthor(previewOf.version) })}</span>
          <Button size="sm" onClick={previewOf.onBack}>{t('history.backToCurrent')}</Button>
          <Button size="sm" variant="primary" onClick={previewOf.onRestore}><RotateCcw size={14} /> {t('history.restore')}</Button>
        </div>
      )}
      {time && !kiosk && (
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
      {back && !edit && !kiosk && (
        <nav aria-label={t('back.label')} className="no-print border-b border-line bg-surface px-4 py-1 text-xs">
          <a className="text-accent hover:underline" href={back.href} onClick={(e) => { e.preventDefault(); go(back.href); }}>{t('back.link', { title: back.title })}</a>
        </nav>
      )}
      {!kiosk && <FilterBar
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
      />}
      {edit && <SettingsRestoreBar shows={dashboardShows(spec.freshness?.sourceLoad)} />}
      {onButton && !kiosk && pendingNames.length > 0 && <ApplyBar count={pendingNames.length} onApply={applyPending} onReset={() => setPending({})} />}

      {(spec.pages.length > 1 || edit) && !kiosk && (
        <div className="no-print flex shrink-0 items-center gap-1 overflow-x-auto border-b border-line bg-surface px-3">
          {/* Only the page tabs are in the tablist; the page actions sit beside it (CWBA-750: aria-required-children). */}
          <div role="tablist" aria-label={t('pages.label')} className="flex items-center gap-1">
          {spec.pages.map((p) =>
            renaming === p.id ? (
              <input key={p.id} autoFocus defaultValue={p.title} aria-label={t('pages.name')} className="my-1 h-7 w-40 rounded border border-accent bg-surface px-1.5 text-sm outline-none"
                onBlur={(e) => { set((s) => renamePage(s, p.id, e.target.value)); setRenaming(null); }}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') e.currentTarget.blur();
                  if (e.key === 'Escape') { e.currentTarget.value = p.title; e.currentTarget.blur(); }
                }} />
            ) : (
              <button key={p.id} role="tab" aria-selected={p.id === pageId} onClick={() => setPageChoice(p.id)} onDoubleClick={() => edit && setRenaming(p.id)}
                onKeyDown={(e) => { if (edit && e.key === 'F2') { e.preventDefault(); setPageChoice(p.id); setRenaming(p.id); } }}
                title={edit ? t('pages.renameHint') : undefined}
                className={cx('-mb-px whitespace-nowrap border-b-2 px-3 py-2 text-sm font-medium', p.id === pageId ? 'border-accent text-ink' : 'border-transparent text-ink-soft hover:text-ink')}>
                {p.title}
              </button>
            ),
          )}
          </div>
          {edit && (
            <>
              <Menu
                items={[
                  { label: t('pages.rename'), onSelect: () => setRenaming(pageId) },
                  { label: t('pages.left'), disabled: pageIndex <= 0, onSelect: () => set((s) => movePage(s, pageId, -1)) },
                  { label: t('pages.right'), disabled: pageIndex >= spec.pages.length - 1, onSelect: () => set((s) => movePage(s, pageId, 1)) },
                  { separator: true },
                  spec.pages.length < 2
                    ? { label: t('pages.keepOne'), disabled: true }
                    : { label: page.layouts.lg.length ? t('pages.deleteMoving', { page: neighbour.title }) : t('pages.delete'), danger: true, onSelect: () => { set((s) => deletePage(s, pageId)); setPageChoice(neighbour.id); } },
                ]}
                trigger={<IconButton label={t('pages.options')}><MoreVertical size={15} /></IconButton>}
              />
              <IconButton label={t('pages.add')} onClick={() => { const r = addPage(spec); set(() => r.spec); setPageChoice(r.pageId); }}><FilePlus size={15} /></IconButton>
            </>
          )}
        </div>
      )}
      <div ref={containerRef} data-embed-scroll className="min-h-0 flex-1 overflow-auto p-2">
        {edit && bp !== 'lg' && (
          <div className="mx-auto mb-2 flex items-center gap-2 text-xs text-ink-soft" style={{ width: gridWidth }}>
            <span>
              {t(isCustomLayout(page, bp) ? 'layoutNote.custom' : 'layoutNote.auto', { device: DEVICE_LABEL[bp]() })}
              {bp === 'sm' && sheet.length > 0 && ` ${t('layoutNote.phoneFilters')}`}
            </span>
            {isCustomLayout(page, bp) && (
              <button className="ml-auto inline-flex items-center gap-1 text-accent hover:underline" onClick={() => set((s) => resetLayout(s, pageId, bp as 'md' | 'sm'))}>
                <RotateCcw size={12} /> {t('layoutNote.backToAuto')}
              </button>
            )}
          </div>
        )}
        {!edit && sheet.length > 0 && (
          <button className="mb-2 inline-flex items-center gap-1.5 rounded-full border border-line bg-surface px-3 py-1.5 text-sm font-medium" onClick={() => setSheetOpen(true)}>
            <SlidersHorizontal size={14} /> {t('sheet.filters')}
            {sheet.filter((w) => (params[w.prompt?.parameter ?? ''] ?? []).length).length > 0 && (
              <span className="rounded-full bg-accent px-1.5 text-xs text-accent-ink">{sheet.filter((w) => (params[w.prompt?.parameter ?? ''] ?? []).length).length}</span>
            )}
          </button>
        )}
        {!placed.length ? (
          <Empty icon={<LayoutDashboard size={40} />} title={t('empty.title')}>
            {edit ? (
              <>
                {withNode(t('empty.edit', { add: '\u0000' }), <b>{t('add.button')}</b>)}
                <div className="mt-3"><Button variant="primary" onClick={() => setStarterOpen(true)}><LayoutTemplate size={15} /> {t('empty.start')}</Button></div>
              </>
            ) : t('empty.view')}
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
          <div role="dialog" aria-label={t('sheet.filters')} className="max-h-[80vh] overflow-auto rounded-t-2xl bg-surface p-3 shadow-xl" onClick={(e) => e.stopPropagation()}>
            <div className="mb-2 flex items-center">
              <span className="text-sm font-semibold">{t('sheet.filters')}</span>
              <button aria-label={t('sheet.close')} className="ml-auto rounded p-1 text-ink-soft hover:bg-sunken" onClick={() => setSheetOpen(false)}><X size={16} /></button>
            </div>
            {sheet.map((w) => (
              <section key={w.id} aria-label={w.title} className="mb-3 rounded-xl border border-line">
                {w.showTitle && <div className="border-b border-line px-2 py-1.5 text-sm font-semibold">{w.title}</div>}
                <div className="min-h-24 p-1.5">
                  <WidgetBody widget={w} params={onButton && w.type === 'prompt' ? promptParams : widgetParams} setParam={onButton && w.type === 'prompt' ? holdParam : setParam} sourceOf={sourceOf} refreshKey={keyFor(w.id)} spec={widgetSpec} time={time} compareParams={compareParams} />
                </div>
              </section>
            ))}
            {onButton ? (
              <Button className="w-full" variant="primary" onClick={() => { applyPending(); setSheetOpen(false); }}>
                {pendingNames.length ? t('sheet.apply', { count: pendingNames.length }) : t('sheet.show')}
              </Button>
            ) : (
              <Button className="w-full" variant="primary" onClick={() => setSheetOpen(false)}>{t('sheet.show')}</Button>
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
            toast(t('toast.dataChanged'));
            return;
          }
          const { spec: next } = addToSpec(spec, { type: widgetTypeOf(query), title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(t('toast.added', { title }));
        }}
      />
      <FileDialog
        open={!!saveAsWidget}
        onOpenChange={(o) => !o && setSaveAsWidget(null)}
        mode="save"
        extensions={saveAsWidget?.query ? [extOf(saveAsWidget.query, quickPrpt.data === true)] : []}
        title={saveAsWidget?.query?.kind === 'report' ? t('files.saveTable') : t('files.saveChart')}
        initialPath={file.path ?? undefined}
        defaultName={saveAsWidget ? `${safeName(saveAsWidget.title)}.${saveAsWidget.query ? extOf(saveAsWidget.query, quickPrpt.data === true) : 'xview'}` : undefined}
        onChoose={async (p) => {
          const w = saveAsWidget;
          if (!w?.query) return;
          // a refusal comes back to the dialog, which keeps the name and says why (CWBA-830)
          const saved = await saveInlineAs(w.query, p, w.title);
          setSaveAsWidget(null);
          // the widget now shows the file, so other dashboards can share it; its filters and links stay
          set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === w.id ? { ...x, path: saved, query: undefined } : x)) }));
          toast(t('toast.savedAs', { file: saved.split('/').pop() }));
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
            if (moved) toast(t('toast.dataChanged'));
            return;
          }
          const { spec: next } = addToSpec(spec, { type: 'analysis', title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(t('toast.added', { title }));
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
            if (moved) toast(t('toast.dataChanged'));
            return;
          }
          const { spec: next } = addToSpec(spec, { type: widgetTypeOf(query), title, showTitle: true, query }, { w: 6, h: 8 }, pageId);
          set(() => next);
          toast(t('toast.added', { title }));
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
        open={askOpen && !rolePreview}
        onClose={() => setAskOpen(false)}
        spec={spec}
        params={widgetParams}
        folder={file.path ? file.path.slice(0, file.path.lastIndexOf('/')) || null : null}
        onCreated={(made) => {
          const { spec: next } = addToSpec(spec, { type: 'analysis', title: made.title, showTitle: true, query: made.query, bindings: made.bindings }, { w: 6, h: 8 }, pageId);
          set(() => next);
          setMode('edit');
          toast(t('toast.added', { title: made.title }));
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
          toast(t('toast.starter', { count: plan.widgets.length, source: plan.title.replace(/ overview$/, '') }));
        }}
      />
      <ImportDialog
        key={importSource ?? 'picker'}
        open={importOpen || !!importSource}
        source={importSource}
        onClose={() => {
          setImportOpen(false);
          setImportSource(null);
        }}
        onOpenDashboard={(p) => window.location.assign(studioUrl(null, p, 'edit'))}
      />
      <FileDialog open={openDlg} onOpenChange={setOpenDlg} mode="open" extensions={['xview', 'xtable', 'xboard']} title={t('files.open')} initialPath={file.path ?? undefined} onChoose={(p) => window.location.assign(studioUrl(null, p, 'edit'))} />
      <SourceLoadDialog open={sourceLoadOpen} onClose={() => setSourceLoadOpen(false)} freshness={spec.freshness} onSave={(freshness) => set((s) => ({ ...s, freshness }))} />
      {kiosk && <KioskControls pages={spec.pages} pageId={pageId} />}
      <TableExtrasDialog
        widget={tableFor ? byId.get(tableFor) ?? null : null}
        onClose={() => setTableFor(null)}
        onChange={(tableExtras) => set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === tableFor ? { ...x, tableExtras } : x)) }))}
      />
      <ChartExtrasDialog
        widget={extrasFor ? byId.get(extrasFor) ?? null : null}
        spec={spec}
        onClose={() => setExtrasFor(null)}
        onChange={(chartExtras) => set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === extrasFor ? { ...x, chartExtras } : x)) }))}
        onEvents={(events) => set((s) => ({ ...s, events }))}
      />
      {file.path && <KioskDialog open={kioskOpen} onClose={() => setKioskOpen(false)} path={file.path} pages={spec.pages.length} refreshSeconds={spec.refresh?.seconds} />}
      {brand.data?.admin && (
        <BrandThemesDialog open={brandOpen} onClose={() => setBrandOpen(false)} themes={brand.data.themes} onSaved={(themes) => qc.setQueryData(['brand-themes'], { ...brand.data, themes })} />
      )}
      {metricsOpen && <MetricsDialog open={metricsOpen} onClose={() => setMetricsOpen(false)} />}
      {alertFor && <AlertDialog open={!!alertFor} onClose={() => setAlertFor(null)} path={file.dirty ? null : file.path} dashboardTitle={spec.title} widget={alertFor} params={params} />}
      {edit && (
        <>
          <p id="widget-move-hint" className="sr-only">{t('a11y.handleHint')}</p>
          <div role="status" aria-live="polite" className="sr-only" data-testid="arrange-status">{announced}</div>
        </>
      )}
      <AnnotationsDialog
        widget={annotating ? byId.get(annotating) ?? null : null}
        onClose={() => setAnnotating(null)}
        onChange={(marks) => set((s) => ({ ...s, widgets: s.widgets.map((x) => (x.id === annotating ? { ...x, annotations: marks.length ? marks : undefined } : x)) }))}
      />
      {commentsReady && (
        <CommentsPanel
          path={file.path!}
          widget={commenting?.widget ?? null}
          title={commenting ? byId.get(commenting.widget)?.title ?? '' : ''}
          focus={commenting?.anchor ?? null}
          model={commenting ? commentModels.current.get(commenting.widget) : undefined}
          list={commentList.data}
          onClose={() => setCommenting(null)}
        />
      )}
      {file.path && !previewOf && (
        <VersionHistory
          open={historyOpen}
          onClose={() => setHistoryOpen(false)}
          path={file.path}
          onPreview={(version, old) => {
            setHistoryOpen(false);
            setPreview({ version, spec: old });
          }}
          onRestore={restore}
        />
      )}
      <ScheduleDialog open={scheduleOpen} onClose={() => setScheduleOpen(false)} path={file.dirty ? null : file.path} title={spec.title} params={scheduleParams} />
      <FileDialog open={file.saveAsOpen} onOpenChange={file.setSaveAsOpen} mode="save" extensions={['xboard']} title={t('files.saveDashboard')} initialPath={file.path ?? undefined} defaultName={file.path ? file.path.split('/').pop() : safeName(spec.title)} onChoose={file.saveAsTo} />
    </div>
    </CommentsContext.Provider>
    </FreshnessContext.Provider>
  );
}

/** Filters applied with a button (CWBA-199): how many filter changes are waiting, with Apply and Reset. */
function ApplyBar({ count, onApply, onReset }: { count: number; onApply: () => void; onReset: () => void }) {
  return (
    <div role="region" aria-label={t('applyBar.region')} className="no-print flex items-center gap-2 border-b border-line bg-accent-soft px-4 py-1.5 text-xs">
      <span className="text-accent-strong">{t('applyBar.text', { count })}</span>
      <Button size="sm" variant="ghost" className="ml-auto" onClick={onReset}>{t('applyBar.reset')}</Button>
      <Button size="sm" variant="primary" onClick={onApply}>{t('applyBar.apply')}</Button>
    </div>
  );
}

/**
 * On a kiosk screen (CWBA-166): which page shows, and, for a few seconds after the mouse moves, buttons for full
 * screen (browsers allow it only after a click) and for leaving the kiosk.
 */
function KioskControls({ pages, pageId }: { pages: DashboardSpec['pages']; pageId: string }) {
  const [awake, setAwake] = useState(true);
  useEffect(() => {
    let timer = window.setTimeout(() => setAwake(false), 4000);
    const wake = () => {
      setAwake(true);
      window.clearTimeout(timer);
      timer = window.setTimeout(() => setAwake(false), 4000);
    };
    window.addEventListener('mousemove', wake);
    window.addEventListener('keydown', wake);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('mousemove', wake);
      window.removeEventListener('keydown', wake);
    };
  }, []);
  const index = pages.findIndex((p) => p.id === pageId);
  const leave = () => {
    const hs = new URLSearchParams(window.location.hash.replace(/^#/, ''));
    for (const k of ['kiosk', 'cycle', 'refresh']) hs.delete(k);
    window.location.hash = hs.toString();
    window.location.reload();
  };
  return (
    <div className={cx('no-print pointer-events-none fixed inset-x-0 bottom-0 flex items-end justify-between gap-2 p-3', !awake && 'cursor-none')}>
      <div className={cx('pointer-events-auto flex gap-2 transition-opacity', awake ? 'opacity-100' : 'opacity-0')}>
        <Button size="sm" onClick={() => void document.documentElement.requestFullscreen?.().catch(() => {})}><Maximize size={14} /> {t('kiosk.fullScreen')}</Button>
        <Button size="sm" onClick={leave}><LogOut size={14} /> {t('kiosk.leave')}</Button>
      </div>
      {pages.length > 1 && (
        <div data-testid="kiosk-page" className="rounded-full bg-surface/90 px-3 py-1 text-sm text-ink-soft shadow">
          {t('kiosk.page', { page: pages[index]?.title ?? '', n: index + 1, count: pages.length })}
        </div>
      )}
    </div>
  );
}
