/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { keepPreviousData, useQueries, useQuery } from '@tanstack/react-query';
import { ChevronRight, ChevronsDown, ExternalLink, Filter, MessageSquare, Rows3 } from 'lucide-react';
import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { depthLookup, useAnalysisResult, useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { buildMdx } from '@studio/common/lib/mdx';
import { ErrorBox, Menu, PointMenu, Spinner, cx, inputCls, toast, type MenuItem } from '@studio/common/components/ui';
import { TooManyValues, isTooManyValues } from '@studio/common/components/TooManyValues';
import { olapApi } from '@studio/common/lib/api';
import { NoQuickSettings, readWidgetFile } from './prptReports';
import type { AnalysisSpec, CondFormat, DashboardSpec, DashboardWidget, KpiConfig, MetaQueryResult, ParamValue, ReportSpec } from '@studio/common/lib/types';
import type { PivotHeaderCell, PivotModel } from '@studio/common/lib/pivot';
import { ReportTable, useReportResult } from '@studio/common/report/ReportView';
import { useReportFreshness } from './freshness';
import { usePreview } from './preview';
import { recordUsage } from './usage';
import { levelMembers as fetchLevelMembers } from './lookups';
import { LiveTile, liveOf } from './LiveTile';
import { cachedAtOf } from './batch';
import { clickValue, dateBoundLevels, memberValue, interpolate, olapFiltersFor, reportFiltersFor, valueText, type ParamState } from './params';
import { MAX_SELECTED, selectionValue, toggleValue } from './select';
import { applyDrill, cellDetails, drillCrumbs, nextLevel, reportAggregates, reportDetailSpec, type DrillStep } from './drill';
import { DetailDrawer, type DetailSource } from './DetailDrawer';
import { canWindow, compareLabel, compareShort, dateColumnOf, periodKpiConfig, timeLevelOf, windowMeasures, withTimeBinding, type DashboardTime } from './time';
import { periodKpi, reportComparison, withComparison } from './compare';
import { narrowingFor, pruneSelection, sameValue } from './cascade';
import { PAGE, fetchPromptValues, visibleChoices } from './values';
import { InsightCaption } from './Insight';
import { fmtNumber, kpiProblem, kpiResult, kpiSpec, rowsFromCellSet, type KpiResult } from './kpi';
import { ValueControl } from './ValueControl';
import { scenarioKey, withScenario } from './scenario';
import { isValueControl } from './dates';
import { embedDecision, useEmbedHosts } from './embed';
import { contentQuery, contentUrl, hasParameterDefinition, loadContentParams } from './contentParams';
import { linkLabel } from './links';
import { chartExtrasFor } from './chartExtras';
import { chartSummary } from './a11y';
import { useLinkOpener } from './LinkPanel';
import { useRefetchOn } from './refresh';
import { hasData, inlineChartRunner, isNoAccess, useInlineTable, noAccessText } from './builder';
import { CHART_POINTS, drawingSpec, orderedDimensions, useModelChart } from './modelChart';
import { DatasetBadge } from './DatasetBadge';
import { MetricBadge, ModelMetricBadge } from './MetricBadge';
import { MetricUnavailable, metricIds, resolveMetrics, useMetrics } from './metrics';
import { reportToXlsx } from '@studio/common/lib/xlsx';
import { currentLocale } from '@studio/common/lib/i18n';
import { widgetsTexts as t } from '../i18n/widgets';
import { dashboardTexts as dt } from '../i18n/dashboard';
import { cellAnchor, memberAnchor, useComments, withCommentMarks } from './comments';

export function useSpecFile<T>(path?: string) {
  return useQuery({ queryKey: ['file', path], queryFn: () => readWidgetFile<T>(path!), enabled: !!path, staleTime: 5 * 60_000, retry: (n, e) => !(e instanceof NoQuickSettings) && n < 3 });
}

/**
 * A widget's spec: its saved file, or the definition kept in the dashboard (CWBA-299). Both come back in the same
 * shape, so everything downstream (filters, drill, links, insights) treats them alike.
 */
export function useWidgetSpec<T>(w: Pick<DashboardWidget, 'path' | 'query'>) {
  const file = useSpecFile<T>(w.path);
  const inline = w.path ? undefined : (w.query?.spec as T | undefined);
  return inline ? { ...file, data: inline, error: null, isLoading: false } : file;
}

interface WidgetProps {
  widget: DashboardWidget;
  params: ParamState;
  /** Sets a parameter; `from` is the widget whose click or selection set it (shown on the filter chip). */
  setParam: (name: string, v: ParamValue[], from?: string) => void;
  /** The widget that set a parameter's current value, if one did. */
  sourceOf?: (param: string) => string | undefined;
  /** Changes when this widget should re-query (its own timer, the dashboard timer, or a manual refresh). */
  refreshKey: number;
  /** Parameters and widgets of the dashboard, for filters that depend on other filters. */
  spec?: Pick<DashboardSpec, 'parameters' | 'widgets'> & Partial<Pick<DashboardSpec, 'events'>> & { title?: string; palette?: string; chartColors?: string[] };
  /**
   * The dashboard period (CWBA-147): time-aware widgets follow `time.parameter` (already resolved to a date range in
   * `params`); with a comparison, `compareParams` hold the comparison window instead.
   */
  time?: DashboardTime;
  compareParams?: ParamState;
}

const noop = () => undefined;

const Centered = ({ children }: { children: React.ReactNode }) => <div className="flex h-full items-center justify-center p-3 text-sm text-ink-soft">{children}</div>;

function linkToggle(w: DashboardWidget, params: ParamState, setParam: WidgetProps['setParam'], v: ParamValue) {
  if (!w.linkParameter) return;
  const cur = params[w.linkParameter] ?? [];
  setParam(w.linkParameter, cur.length === 1 && sameValue(cur[0], v) ? [] : [v], w.id);
}

/**
 * The analysis with its metric measures' current formulas (CWBA-160). While the catalog loads there is no spec yet; a
 * metric that's gone or that the reader can't see is an error ("metric not available"), never an old copy.
 */
function useResolvedMetrics<R extends { data?: AnalysisSpec; error: unknown; isLoading: boolean }>(read: R): R {
  const needs = metricIds(read.data).length > 0;
  const metrics = useMetrics(read.data?.catalog, read.data?.cube, needs);
  return useMemo(() => {
    if (!needs || !read.data) return read;
    if (metrics.error) return { ...read, data: undefined, error: metrics.error };
    if (!metrics.data) return { ...read, data: undefined, isLoading: true };
    try {
      return { ...read, data: resolveMetrics(read.data, metrics.data.metrics) };
    } catch (e) {
      return { ...read, data: undefined, error: e instanceof MetricUnavailable ? new Error(t('metrics.unavailable')) : e };
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [needs, read.data, read.error, read.isLoading, metrics.data, metrics.error]);
}

/** The analysis file, its cube, and the dashboard filters that apply to the widget (ready once time-level members are in). */
function useOlapWidget(own: DashboardWidget, params: ParamState, time?: DashboardTime, compareParams?: ParamState) {
  const read = useWidgetSpec<AnalysisSpec>(own);
  // certified metrics (CWBA-160): each metric measure gets the catalog's current formula, as the reader sees it
  const loaded = useResolvedMetrics(read);
  // what-if sliders (CWBA-148): their values go into the formulas that use them
  const scenario = scenarioKey(loaded.data, params);
  const data = useMemo(() => (loaded.data && scenario ? withScenario(loaded.data, params) : loaded.data), [loaded.data, scenario]);
  const file = data === loaded.data ? loaded : { ...loaded, data };
  const meta = useCubeMeta(file.data?.catalog, file.data?.cube);
  // the dashboard period goes on the cube's finest dated time level, unless the widget is bound to it already
  const timeTarget = useMemo(() => (time && file.data ? timeLevelOf(meta.data, [...file.data.rows, ...file.data.columns].map((l) => l.hierarchy)) : null), [time, file.data, meta.data]);
  const widget = useMemo(() => withTimeBinding(own, time, timeTarget), [own, time, timeTarget]);
  const timed = !!time && (widget.bindings ?? []).some((b) => b.parameter === time.parameter);
  // date filters on time levels list only periods the cube has, so fetch those levels' members (small, cached)
  const timeLevels = useMemo(() => dateBoundLevels(widget, params), [widget, params]);
  const levelMembers = useQueries({
    queries: timeLevels.map((level) => ({
      queryKey: ['level-members', file.data?.catalog, file.data?.cube, level],
      queryFn: () => fetchLevelMembers(file.data!.catalog, file.data!.cube, level, undefined, 20_000),
      enabled: !!file.data,
      staleTime: 30 * 60_000,
    })),
  });
  const membersReady = levelMembers.every((q) => q.data);
  const memberSets = useMemo(
    () => new Map(timeLevels.map((l, i) => [l, new Set(levelMembers[i]?.data?.members.map((m) => m.u))] as const)),
    [timeLevels, membersReady],
  );
  const timeLevel = useCallback(
    (level: string) => {
      const known = memberSets.get(level);
      const fmt = meta.data?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels)).find((l) => l.uniqueName === level)?.dateFormat;
      return { dateFormat: fmt, exists: known && known.size ? (u: string) => known.has(u) : undefined };
    },
    [meta.data, memberSets],
  );
  const extra = useMemo(() => olapFiltersFor(widget, params, timeLevel), [widget, params, timeLevel]);
  // the same filters over the comparison window, when there is one and the widget follows the period
  const compareExtra = useMemo(() => (timed && compareParams ? olapFiltersFor(widget, compareParams, timeLevel) : null), [timed, widget, compareParams, timeLevel]);
  const dateFormatOf = useCallback(
    (level: string) => meta.data?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels)).find((l) => l.uniqueName === level)?.dateFormat,
    [meta.data],
  );
  return { file, meta, extra, compareExtra, membersReady, dateFormatOf, timeHierarchy: timed ? timeTarget?.hierarchy ?? null : null };
}

/** An analysis widget: a chart on a cube (a file or built in the dashboard), or a chart on a model (CWBA-305). */
export function AnalysisWidget(props: WidgetProps & { kpi?: boolean }) {
  return !props.widget.path && props.widget.query?.kind === 'chart' ? <ModelChartWidget {...props} /> : <CubeAnalysisWidget {...props} />;
}

/** A chart on a dataset or model: the server runs the grouped query as the viewer (row-level security in it), capped. */
function ModelChartWidget({ widget, params, setParam, refreshKey, spec }: WidgetProps) {
  const chart = widget.query?.kind === 'chart' ? widget.query.spec : null;
  const extra = useMemo(() => reportFiltersFor(widget, params), [widget, params]);
  const res = useModelChart(chart, extra);
  const linked$ = useLinkOpener(spec?.title, params);
  // forecast, targets and event markers (CWBA-168); kept stable so the chart isn't redrawn on every render
  const events = spec?.events;
  const extras = useMemo(() => chartExtrasFor(widget, { events }, params), [widget, events, params]);
  // comments on points (CWBA-162), pinned to the point's column values
  const comments = useComments();
  const mine = useMemo(() => comments?.comments.filter((c) => c.anchor.widget === widget.id) ?? [], [comments?.comments, widget.id]);
  const setCommentModel = comments?.setModel;
  useEffect(() => setCommentModel?.(widget.id, res.model ?? undefined), [setCommentModel, widget.id, res.model]);
  const marked = useMemo(() => withCommentMarks(extras, res.model ?? undefined, mine, (n) => dt('comments.pin', { count: n })), [extras, res.model, mine]);
  const [menu, setMenu] = useState<{ at: { x: number; y: number }; items: MenuItem[] } | null>(null);
  const pointer = useRef({ x: 0, y: 0 });
  const summaryId = useId();
  const palette = spec?.palette;
  // the brand theme's chart colours (CWBA-796), unless the dashboard picks a palette
  const colors = palette ? undefined : spec?.chartColors;
  useRefetchOn(refreshKey, res.refetch);
  useReportFreshness(widget.id, res.updatedAt);
  if (!chart) return null;
  if (res.error) return isNoAccess(res.error) ? <Centered>{noAccessText(res.error)}</Centered> : <ErrorBox error={res.error} />;
  if (!res.model) return <Centered><Spinner label={t('loading')} /></Centered>;
  const x = orderedDimensions(chart)[0];
  const drawnView = widget.viewOverride ?? chart.view;
  const drawn = drawingSpec(chart).options;
  // what a screen reader is told about the drawing (CWBA-167)
  const summary = chartSummary(drawnView, widget.title, res.model);
  const model = res.model;
  /** A click on a point: filter by it (at once when that's all there is to do), or comment on it (CWBA-162). */
  const clicked = (cell: PivotHeaderCell | null, at: { x: number; y: number }, ref?: { rowIndex: number | null; columnIndex: number | null }) => {
    const items: MenuItem[] = [];
    if (cell?.caption && widget.linkParameter) items.push({ label: t('widget.filterBy', { member: cell.caption }), icon: <Filter size={14} />, onSelect: () => linkToggle(widget, params, setParam, { u: cell.caption, c: cell.caption }) });
    const point = comments ? (ref ? cellAnchor(widget.id, model, ref.rowIndex, ref.columnIndex) : memberAnchor(widget.id, cell)) : null;
    if (point) items.push({ label: dt('comments.commentHere'), icon: <MessageSquare size={14} />, onSelect: () => comments!.open(widget.id, point) });
    if (items.length === 1 && !point) items[0].onSelect?.();
    else if (items.length) setMenu({ items, at });
  };
  return (
    <div className={cx('relative flex h-full flex-col', res.loading && 'opacity-60')} onMouseDownCapture={(e) => (pointer.current = { x: e.clientX, y: e.clientY })}>
      <DatasetBadge widget={widget} />
      <ModelMetricBadge chart={chart} />
      <div className="min-h-0 flex-1" {...(summary ? { role: 'figure', 'aria-label': widget.title, 'aria-describedby': summaryId } : {})}>
        {summary && <p id={summaryId} className="sr-only" data-chart-summary>{summary}</p>}
        <AnalysisView
          compact
          model={withBars(res.model, drawnView === 'table' ? widget.tableExtras?.bars : undefined)}
          view={drawnView}
          options={palette ? { ...drawn, palette } : colors?.length ? { ...drawn, colors } : drawn}
          extras={marked}
          trend={widget.tableExtras?.trend}
          handlers={{
            // clicking a category sets the widget's filter parameter to that value (CWBA-145)
            onMemberClick: (cell) => x && clicked(cell, pointer.current),
          }}
          onPoint={(cell, at, ref) => clicked(cell, at, ref)}
        />
      </div>
      <PointMenu at={menu?.at ?? null} items={menu?.items ?? []} onClose={() => setMenu(null)} />
      {res.truncated && <p className="px-2 pb-1 text-xs text-ink-soft">{t('widget.chartPoints', { count: CHART_POINTS })}</p>}
      {linked$.panel}
    </div>
  );
}

/** Data bars on every measure of a table, chosen on the widget (CWBA-793), over what the analysis itself says. */
function withBars(model: PivotModel, bars: CondFormat | undefined): PivotModel {
  return bars ? { ...model, columns: model.columns.map((c) => ({ ...c, measure: { ...c.measure, conditional: bars } })) } : model;
}

function CubeAnalysisWidget({ widget, params, setParam, sourceOf, refreshKey, kpi, time, compareParams, spec }: WidgetProps & { kpi?: boolean }) {
  const { file, meta, extra, compareExtra, membersReady, dateFormatOf, timeHierarchy } = useOlapWidget(widget, params, time, compareParams);
  const linked$ = useLinkOpener(spec?.title, params);
  // forecast, targets and event markers (CWBA-168); kept stable so the chart isn't redrawn on every render
  const events = spec?.events;
  const extras = useMemo(() => chartExtrasFor(widget, { events }, params), [widget, events, params]);
  const summaryId = useId();
  // drill path (CWBA-146): for this session only, never saved
  const [steps, setSteps] = useState<DrillStep[]>([]);
  useEffect(() => {
    if (steps.length) recordUsage({ type: 'action', widget: widget.id, action: 'drill' }); // CWBA-164
  }, [steps.length, widget.id]);
  const drilled = useMemo(() => (file.data && steps.length ? applyDrill(file.data, steps) : file.data), [file.data, steps]);
  // a widget showing its time hierarchy counts only the window's periods inside each shown one (CWBA-147)
  const periodId = time ? `p-${time.parameter}` : null;
  const rollsUp = useMemo(() => canWindow(meta.data), [meta.data]);
  const windowed = useMemo(() => (drilled && periodId ? windowMeasures(drilled, extra.find((f) => f.id === periodId), rollsUp) : drilled), [drilled, extra, periodId, rollsUp]);
  const windowedCmp = useMemo(() => (drilled && periodId && compareExtra ? windowMeasures(drilled, compareExtra.find((f) => f.id === periodId), rollsUp) : drilled), [drilled, compareExtra, periodId, rollsUp]);
  // what's drawn decides which totals are asked for: KPI tiles show each measure's total (CWBA-411)
  const view = kpi ? 'kpi' : widget.viewOverride ?? file.data?.view;
  const shown = useMemo(() => (windowed && view ? { ...windowed, view } : windowed), [windowed, view]);
  const shownCmp = useMemo(() => (windowedCmp && view ? { ...windowedCmp, view } : windowedCmp), [windowedCmp, view]);
  // a chart built in the dashboard runs through the server, which checks it against the cube and caps it (CWBA-303)
  const inline = !widget.path && !!widget.query;
  const run = useMemo(() => (inline && windowed ? inlineChartRunner({ ...windowed, filters: [...windowed.filters, ...extra] }) : undefined), [inline, windowed, extra]);
  const runCmp = useMemo(() => (inline && windowedCmp ? inlineChartRunner({ ...windowedCmp, filters: [...windowedCmp.filters, ...(compareExtra ?? [])] }) : undefined), [inline, windowedCmp, compareExtra]);
  const runKey = inline ? (windowed?.view === 'table' ? 'inline-pivot' : 'inline-chart') : undefined;
  const res = useAnalysisResult(shown, meta.data, extra, membersReady, run, runKey);
  // comments on points (CWBA-162): markers on the commented categories, and the model for the viewer's own values
  const comments = useComments();
  const mine = useMemo(() => comments?.comments.filter((c) => c.anchor.widget === widget.id) ?? [], [comments?.comments, widget.id]);
  const setCommentModel = comments?.setModel;
  useEffect(() => setCommentModel?.(widget.id, res.model ?? undefined), [setCommentModel, widget.id, res.model]);
  const marked = useMemo(() => withCommentMarks(extras, res.model ?? undefined, mine, (n) => dt('comments.pin', { count: n })), [extras, res.model, mine]);
  const cmp = useAnalysisResult(shownCmp, meta.data, compareExtra ?? undefined, membersReady && !!compareExtra, runCmp, runKey);
  const [menu, setMenu] = useState<{ at: { x: number; y: number }; items: MenuItem[] } | null>(null);
  const [details, setDetails] = useState<{ source: DetailSource; title: string; note?: string } | null>(null);
  useEffect(() => {
    if (details) recordUsage({ type: 'action', widget: widget.id, action: 'details' }); // CWBA-164
  }, [details, widget.id]);
  const pointer = useRef({ x: 0, y: 0 });
  useRefetchOn(refreshKey, res.refetch);
  useRefetchOn(refreshKey, compareExtra ? cmp.refetch : noop);
  useReportFreshness(widget.id, res.updatedAt, (res as { cachedAt?: number }).cachedAt);
  // kept stable, so a re-render doesn't redraw the chart (and drop a brushed area)
  const fileOptions = file.data?.options;
  // the dashboard's palette (CWBA-167: e.g. colour-blind safe) over the analysis's own
  const palette = spec?.palette;
  // else the brand theme's chart colours (CWBA-796)
  const colors = palette ? undefined : spec?.chartColors;
  const options = useMemo(
    () =>
      fileOptions
        ? { ...fileOptions, legend: fileOptions.legend === 'right' ? ('bottom' as const) : fileOptions.legend, ...(palette ? { palette } : colors?.length ? { colors } : {}) }
        : undefined,
    [fileOptions, palette, colors],
  );
  if (!hasData(widget)) return <Centered>{t('widget.chooseAnalysis')}</Centered>;
  if (widget.query && meta.error && isNoAccess(meta.error)) return <Centered>{noAccessText(meta.error)}</Centered>;
  if (file.error || meta.error) return <ErrorBox error={file.error ?? meta.error} />;
  // the view asks for more than the server computes (CWBA-1227): say so and name the analysis's fields
  if (!res.buildError && isTooManyValues(res.queryError)) return <TooManyValues size={res.queryError.size} rows={shown?.rows} columns={shown?.columns} />;
  if (res.buildError || res.queryError) return <ErrorBox error={res.buildError ?? res.queryError} />;
  if (!res.model || !file.data) return <Centered><Spinner label={t('loading')} /></Centered>;
  // the comparison window beside the period's numbers (CWBA-147): periods on the rows are matched by position
  const onAxis = (axis: { hierarchy: string }[] | undefined) => !!timeHierarchy && (axis ?? []).some((l) => l.hierarchy === timeHierarchy);
  const compared =
    compareExtra && time?.compare
      ? withComparison(res.model, cmp.model, compareShort(time.compare), { byPosition: onAxis(drilled?.rows), columnsByPosition: onAxis(drilled?.columns), delta: view === 'table' })
      : res.model;
  const model = withBars(compared, view === 'table' ? widget.tableExtras?.bars : undefined);
  const link = widget.linkParameter;
  const linked = link ? params[link] ?? [] : [];
  const selected = linked.length ? valueText(linked) : undefined;
  // several values (CWBA-145): a brushed range, area or lasso, or shift-clicked points
  const onSelect = link
    ? (cells: PivotHeaderCell[], how: 'brush' | 'add') => {
        if (how === 'add') {
          const m = cells[0]?.member;
          if (m) setParam(link, toggleValue(linked, memberValue(m)), widget.id);
        } else {
          const members = cells.flatMap((c) => (c.member ? [c.member] : []));
          const v = selectionValue(members, dateFormatOf);
          if (v) setParam(link, v, widget.id);
          else toast(t('widget.tooMany', { count: members.length, max: MAX_SELECTED }), 'error');
        }
      }
    : undefined;
  /** What a click on a member, a point or a number offers: filter the dashboard, drill down, see the rows behind it. */
  const clicked = (cell: PivotHeaderCell | null, at: { x: number; y: number }, ref?: { rowIndex: number | null; columnIndex: number | null }) => {
    const items: MenuItem[] = [];
    const m = cell?.member;
    // a linked dashboard first (CWBA-155): the click's main purpose when the widget has one
    if (m && widget.clickOpen?.path) items.push({ label: linkLabel(widget.clickOpen, m.c), icon: <ExternalLink size={14} />, onSelect: () => linked$.open(widget.clickOpen!, memberValue(m)) });
    if (m && link) {
      const on = linked.length === 1 && sameValue(linked[0], memberValue(m));
      items.push({ label: on ? t('widget.clearFilterOn', { member: m.c }) : t('widget.filterBy', { member: m.c }), icon: <Filter size={14} />, onSelect: () => linkToggle(widget, params, setParam, memberValue(m)) });
    }
    const next = cell && m ? nextLevel(meta.data, cell.level.level) : null;
    if (cell && m && next) items.push({ label: t('widget.drillTo', { level: next.caption }), hint: m.c, icon: <ChevronsDown size={14} />, onSelect: () => setSteps((s) => [...s, { from: cell.level, member: { u: m.u, c: m.c }, to: next }]) });
    const d = ref && res.effective && meta.data ? cellDetails(model, ref.rowIndex, ref.columnIndex, res.effective, meta.data) : null;
    if (d)
      items.push({
        label: t('widget.showDetails'),
        icon: <Rows3 size={14} />,
        onSelect: () => setDetails({ source: { kind: 'olap', catalog: file.data!.catalog, plan: d.plan, value: d.value, meta: meta.data! }, title: d.title, note: d.note }),
      });
    // a comment on the point (CWBA-162); a click with one other action still runs it at once, as before
    const point = comments && items.length !== 1 ? (ref ? cellAnchor(widget.id, model, ref.rowIndex, ref.columnIndex) : memberAnchor(widget.id, cell)) : null;
    if (point) items.push({ label: dt('comments.commentHere'), icon: <MessageSquare size={14} />, onSelect: () => comments!.open(widget.id, point) });
    if (items.length === 1 && !point) items[0].onSelect?.();
    else if (items.length) setMenu({ items, at });
  };
  const crumbs = drillCrumbs(steps);
  // only tables and tiles show totals; a tile for a single row shows that row
  const showsTotals = view === 'table' || (view === 'kpi' && res.model.rows.filter((r) => r.kind === 'data').length > 1);
  const totalsNote = showsTotals ? res.totalsProblem ?? (compareExtra ? cmp.totalsProblem : null) : null;
  // what a screen reader is told about the drawing (CWBA-167)
  const summary = chartSummary(view, widget.title, model);
  return (
    <div className="relative flex h-full flex-col" onMouseDownCapture={(e) => (pointer.current = { x: e.clientX, y: e.clientY })}>
      <MetricBadge spec={file.data} />
      {crumbs.length > 0 && (
        <nav aria-label={t('widget.drillPath')} className="flex shrink-0 flex-wrap items-center gap-0.5 px-1 pb-1 text-xs">
          {crumbs.map((c, i) => (
            <span key={i} className="inline-flex items-center gap-0.5">
              {i > 0 && <ChevronRight size={12} className="text-ink-faint" />}
              {i < crumbs.length - 1 ? (
                <button className="rounded px-1 text-accent hover:bg-accent-soft" onClick={() => setSteps((s) => s.slice(0, i))}>{c}</button>
              ) : (
                <span className="px-1 font-semibold text-ink" aria-current="location">{c}</span>
              )}
            </span>
          ))}
        </nav>
      )}
      <div className={cx('relative min-h-0 flex-1', res.loading && 'opacity-60')} {...(summary ? { role: 'figure', 'aria-label': widget.title, 'aria-describedby': summaryId } : {})}>
        {summary && <p id={summaryId} className="sr-only" data-chart-summary>{summary}</p>}
        <AnalysisView
          compact
          model={model}
          view={view!}
          options={options!}
          extras={marked}
          trend={widget.tableExtras?.trend}
          handlers={{
            onMemberClick: (cell) => clicked(cell, pointer.current),
            onCellClick: (r, c) => clicked([...(model.rows[r]?.headers ?? [])].reverse().find((h) => h.member) ?? null, pointer.current, { rowIndex: r, columnIndex: c }),
          }}
          onPoint={(cell, at, ref) => clicked(cell, at, ref)}
          onSelect={onSelect}
          selecting={!!link && linked.length > 0 && sourceOf?.(link) === widget.id}
        />
        {selected && <span className="absolute left-1 top-1 max-w-[70%] truncate rounded-full bg-accent px-2 py-0.5 text-xs font-semibold text-accent-ink" title={selected}>{selected}</span>}
      </div>
      {totalsNote && <p role="status" className="shrink-0 px-1 pt-1 text-xs text-ink-soft">{totalsNote}</p>}
      {widget.insight?.show && res.effective && <InsightCaption widget={widget} spec={res.effective} meta={meta.data} cellSet={res.cellSet} />}
      <PointMenu at={menu?.at ?? null} items={menu?.items ?? []} onClose={() => setMenu(null)} />
      <DetailDrawer source={details?.source ?? null} title={details?.title ?? ''} note={details?.note} onClose={() => setDetails(null)} />
      {linked$.panel}
    </div>
  );
}

/** A KPI tile: value, comparison with change and status, sparkline (CWBA-139). */
export function KpiWidget({ widget, params, refreshKey, time, compareParams }: WidgetProps) {
  const own = widget.kpi!;
  const { file, meta, extra, compareExtra, membersReady, timeHierarchy } = useOlapWidget(widget, params, time, compareParams);
  // under the dashboard period (CWBA-147) a tile shows the period's total, compared with the comparison window's
  const timed = !!timeHierarchy;
  const kpi = useMemo<KpiConfig>(() => (timed ? periodKpiConfig(own) : own), [own, timed]);
  const mdxFor = useCallback(
    (filters: typeof extra) => {
      if (!file.data || !meta.data) return null;
      const problem = kpiProblem(kpi, meta.data);
      if (problem) return { problem };
      // dashboard filters replace the file's own member filters on the same level, as in useAnalysisResult
      const replaced = new Set(filters.map((f) => f.level));
      const base = { ...file.data, filters: [...file.data.filters.filter((f) => !(replaced.has(f.level) && (f.kind === 'members' || f.kind === 'captions'))), ...filters] };
      try {
        const spec = kpiSpec(base, meta.data, kpi);
        return { mdx: buildMdx(spec, meta.data.cube, depthLookup(meta.data), meta.data).mdx, spec };
      } catch (e) {
        return { problem: (e as Error).message };
      }
    },
    [file.data, meta.data, kpi],
  );
  const built = useMemo(() => mdxFor(extra), [mdxFor, extra]);
  const inlineKpi = !widget.path && !!widget.query;
  const builtCmp = useMemo(() => (timed && compareExtra && kpi.compare !== 'target' ? mdxFor(compareExtra) : null), [timed, compareExtra, kpi.compare, mdxFor]);
  const q = useQuery({
    queryKey: ['mdx', file.data?.catalog, built?.mdx, inlineKpi ? 'inline' : null],
    queryFn: ({ signal }) => (inlineKpi && built?.spec ? inlineChartRunner(built.spec)(file.data!.catalog, built.mdx!, signal) : olapApi.query(file.data!.catalog, built!.mdx!, signal)),
    enabled: membersReady && !!built?.mdx,
    staleTime: 60_000,
    retry: false,
    placeholderData: keepPreviousData,
  });
  const cq = useQuery({
    queryKey: ['mdx', file.data?.catalog, builtCmp?.mdx, inlineKpi ? 'inline' : null],
    queryFn: ({ signal }) => (inlineKpi && builtCmp?.spec ? inlineChartRunner(builtCmp.spec)(file.data!.catalog, builtCmp.mdx!, signal) : olapApi.query(file.data!.catalog, builtCmp!.mdx!, signal)),
    enabled: membersReady && !!builtCmp?.mdx,
    staleTime: 60_000,
    retry: false,
    placeholderData: keepPreviousData,
  });
  useRefetchOn(refreshKey, q.refetch);
  useRefetchOn(refreshKey, builtCmp?.mdx ? cq.refetch : noop);
  useReportFreshness(widget.id, q.dataUpdatedAt, cachedAtOf(q.data));
  const result = useMemo(() => {
    if (!q.data) return null;
    if (!timed || !time?.compare || kpi.compare === 'target') return kpiResult(rowsFromCellSet(q.data), kpi);
    if (!cq.data) return null;
    return periodKpi(rowsFromCellSet(q.data), rowsFromCellSet(cq.data), kpi, compareLabel(time.compare));
  }, [q.data, cq.data, kpi, timed, time?.compare]);
  if (!hasData(widget)) return <Centered>{t('widget.chooseAnalysis')}</Centered>;
  if (widget.query && meta.error && isNoAccess(meta.error)) return <Centered>{noAccessText(meta.error)}</Centered>;
  if (file.error || meta.error) return <ErrorBox error={file.error ?? meta.error} />;
  if (built && 'problem' in built) return <Centered>{built.problem}</Centered>;
  if (q.error || cq.error) return <ErrorBox error={q.error ?? cq.error} />;
  if (!result) return <Centered><Spinner label={t('loading')} /></Centered>;
  return <KpiTile kpi={kpi} result={result} caption={kpi.label || meta.data?.measures.find((m) => m.uniqueName === kpi.measure)?.caption || ''} dim={q.isFetching || cq.isFetching} badge={<MetricBadge spec={file.data} />} />;
}

const STATUS_CLS = { good: 'text-ok', warn: 'text-[var(--hx-warning-fg,#b45309)]', bad: 'text-danger' } as const;
const STATUS_BAR = { good: 'bg-ok', warn: 'bg-[var(--hx-warning-fg,#b45309)]', bad: 'bg-danger' } as const;

export function KpiTile({ kpi, result: r, caption, dim, badge }: { kpi: KpiConfig; result: KpiResult; caption: string; dim?: boolean; badge?: React.ReactNode }) {
  const up = (r.delta ?? 0) > 0;
  const arrow = r.delta === null || r.delta === 0 ? '■' : up ? '▲' : '▼';
  const pct = r.deltaPct === null ? '' : new Intl.NumberFormat(currentLocale(), { style: 'percent', maximumFractionDigits: 1, signDisplay: 'exceptZero' }).format(r.deltaPct / 100);
  const abs = r.delta === null ? '' : `${r.delta > 0 ? '+' : ''}${fmtNumber(r.delta)}`;
  const tone = r.status ? STATUS_CLS[r.status] : 'text-ink-soft';
  return (
    <div className={cx('relative flex h-full flex-col justify-center gap-1 overflow-hidden px-3 py-2', dim && 'opacity-60')} data-kpi-status={r.status ?? ''}>
      {r.status && <span className={cx('absolute inset-y-2 left-0 w-1 rounded-r', STATUS_BAR[r.status])} aria-hidden />}
      {badge}
      <div className="text-xs font-semibold uppercase tracking-wide text-ink-soft">{caption}{r.period ? <span className="font-normal normal-case"> · {r.period}</span> : null}</div>
      <div className="text-3xl font-semibold tabular-nums text-ink" data-kpi-value>{r.formatted}</div>
      {r.compare && (
        <div className={cx('text-xs tabular-nums', tone)} data-kpi-delta>
          {arrow} {pct || abs} {pct && abs ? <span className="text-ink-soft">({abs})</span> : null} <span className="text-ink-soft">{t('kpi.vs', { label: r.compare.label, value: r.compare.formatted })}</span>
        </div>
      )}
      {kpi.sparkline && r.spark.length > 1 && <Sparkline values={r.spark} className={r.status ? tone : 'text-accent'} />}
    </div>
  );
}

function Sparkline({ values, className }: { values: number[]; className?: string }) {
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const pts = values.map((v, i) => `${((i / (values.length - 1)) * 100).toFixed(2)},${(28 - ((v - min) / span) * 26).toFixed(2)}`).join(' ');
  return (
    <svg viewBox="0 0 100 30" preserveAspectRatio="none" className={cx('h-8 w-full', className)} role="img" aria-label={t('kpi.trend', { count: values.length })}>
      <polyline points={pts} fill="none" stroke="currentColor" strokeWidth="1.5" vectorEffect="non-scaling-stroke" />
    </svg>
  );
}

export function ReportWidget({ widget: own, params, setParam, refreshKey, time, compareParams, spec }: WidgetProps) {
  const file = useWidgetSpec<ReportSpec>(own);
  // a table built in the dashboard runs through the server, which checks it and caps its rows (CWBA-300)
  const inline = !own.path && own.query?.kind === 'report' ? own.query.spec : null;
  const [page, setPage] = useState(0);
  const linked$ = useLinkOpener(spec?.title, params);
  // the dashboard period goes on the report's first date column, unless the widget is bound to it already
  const widget = useMemo(() => withTimeBinding(own, time, time ? dateColumnOf(file.data) : null), [own, time, file.data]);
  const timed = !!time && (widget.bindings ?? []).some((b) => b.parameter === time.parameter);
  const extra = useMemo(() => reportFiltersFor(widget, params), [widget, params]);
  const saved = useReportResult(inline ? null : file.data, undefined, extra, widget.path);
  const built = useInlineTable(inline, extra);
  const res = inline ? built : saved;
  const compareExtra = useMemo(() => (timed && compareParams ? reportFiltersFor(widget, compareParams) : null), [timed, widget, compareParams]);
  const savedCmp = useReportResult(compareExtra && !inline ? file.data : null, undefined, compareExtra ?? undefined, widget.path);
  const builtCmp = useInlineTable(compareExtra && inline ? inline : null, compareExtra ?? undefined);
  const cmp = inline ? builtCmp : savedCmp;
  useEffect(() => setPage(0), [res.data]);
  const [menu, setMenu] = useState<{ at: { x: number; y: number }; items: MenuItem[] } | null>(null);
  const [details, setDetails] = useState<{ spec: ReportSpec; title: string; note?: string } | null>(null);
  useEffect(() => {
    if (details) recordUsage({ type: 'action', widget: widget.id, action: 'details' }); // CWBA-164
  }, [details, widget.id]);
  useRefetchOn(refreshKey, res.refetch);
  useReportFreshness(widget.id, res.updatedAt, cachedAtOf(res.data));
  if (!hasData(widget)) return <Centered>{t('widget.chooseReport')}</Centered>;
  if (inline && res.error && isNoAccess(res.error)) return <Centered>{noAccessText(res.error)}</Centered>;
  // a .prpt changed in Designer has no table to show here (CWBA-706)
  if (file.error instanceof NoQuickSettings) return <Centered>{file.error.message}</Centered>;
  if (file.error || res.error) return <ErrorBox error={file.error ?? res.error} />;
  if (!file.data || !res.data) return <Centered><Spinner label={t('loading')} /></Centered>;
  const aggregated = reportAggregates(file.data);
  return (
    <div className={cx('relative h-full overflow-auto', res.loading && 'opacity-60')}>
      <ReportTable
        compact
        spec={{ ...file.data, options: { ...file.data.options, pageSize: inline ? INLINE_PAGE : 0 } }}
        lines={res.lines}
        page={inline ? page : 0}
        onCell={
          widget.linkParameter || aggregated || widget.clickOpen?.path
            ? (c, v, e, line) => {
                const items: MenuItem[] = [];
                // a linked dashboard first (CWBA-155), with the clicked cell's value
                const lv = widget.clickOpen?.path ? clickValue(c, v) : null;
                if (lv) items.push({ label: linkLabel(widget.clickOpen!, lv.c), icon: <ExternalLink size={14} />, onSelect: () => linked$.open(widget.clickOpen!, lv) });
                const pv = widget.linkParameter ? clickValue(c, v) : null;
                if (pv) items.push({ label: t('widget.filterBy', { member: pv.c }), icon: <Filter size={14} />, onSelect: () => linkToggle(widget, params, setParam, pv) });
                const raw = line.rawIndex !== undefined ? res.data?.rows[line.rawIndex] : undefined;
                if (aggregated && raw) {
                  const d = reportDetailSpec(file.data!, raw, extra);
                  items.push({ label: t('widget.rowsBehind'), icon: <Rows3 size={14} />, onSelect: () => setDetails({ spec: d.spec, title: d.title, note: d.loose ? t('widget.emptyNotMatched') : undefined }) });
                }
                if (items.length === 1) items[0].onSelect?.();
                else if (items.length) setMenu({ items, at: { x: e.clientX, y: e.clientY } });
              }
            : undefined
        }
      />
      {inline && <TablePager rows={res.data.rows.length} page={page} setPage={setPage} truncated={!!res.data.truncated} badge={<DatasetBadge widget={widget} inline />} onDownload={() => void reportToXlsx(widget.title || 'table', { ...file.data!, title: widget.title || file.data!.title }, res.lines)} />}
      {compareExtra && time?.compare && cmp.data && <ComparisonFooter spec={file.data} current={res.data} previous={cmp.data} label={compareLabel(time.compare)} />}
      <PointMenu at={menu?.at ?? null} items={menu?.items ?? []} onClose={() => setMenu(null)} />
      <DetailDrawer source={details ? { kind: 'report', spec: details.spec } : null} title={details?.title ?? ''} note={details?.note} onClose={() => setDetails(null)} />
      {linked$.panel}
    </div>
  );
}

/** Rows a page of a table built in the dashboard shows; it pages through up to the server's 5,000. */
const INLINE_PAGE = 100;

function TablePager({ rows, page, setPage, truncated, badge, onDownload }: { rows: number; page: number; setPage: (p: number) => void; truncated: boolean; badge?: React.ReactNode; onDownload?: () => void }) {
  const pages = Math.max(1, Math.ceil(rows / INLINE_PAGE));
  const from = page * INLINE_PAGE + 1;
  const to = Math.min(rows, (page + 1) * INLINE_PAGE);
  return (
    <div className="sticky bottom-0 flex items-center gap-2 border-t border-line bg-surface px-2 py-1 text-xs text-ink-soft" data-pager>
      <span className="tabular-nums">{t(truncated ? 'pager.rowsMore' : 'pager.rows', { from, to, total: rows })}</span>
      <span className="flex-1" />
      {/* the rows shown, with their number formats (CWBA-307); colours from rules stay on screen */}
      {onDownload && <button className="rounded px-1.5 py-0.5 hover:bg-sunken" onClick={onDownload} title={t('pager.download')}>Excel</button>}
      {badge}
      {pages > 1 && <>
      <button className="rounded px-1.5 py-0.5 hover:bg-sunken disabled:opacity-40" disabled={page <= 0} onClick={() => setPage(page - 1)} aria-label={t('pager.previousRows')}>{t('pager.previous')}</button>
      <button className="rounded px-1.5 py-0.5 hover:bg-sunken disabled:opacity-40" disabled={page >= pages - 1} onClick={() => setPage(page + 1)} aria-label={t('pager.nextRows')}>{t('pager.next')}</button>
      </>}
    </div>
  );
}

/** A report's comparison (CWBA-147): its numeric columns' totals over the comparison window, with the change. */
function ComparisonFooter({ spec, current, previous, label }: { spec: ReportSpec; current: MetaQueryResult; previous: MetaQueryResult; label: string }) {
  const items = reportComparison(spec, current, previous);
  if (!items.length) return null;
  return (
    <div className="sticky bottom-0 flex flex-wrap gap-x-4 gap-y-1 border-t border-line bg-surface px-2 py-1 text-xs text-ink-soft" data-comparison>
      <span className="font-medium">{t('pager.vs', { label })}</span>
      {items.map((x) => (
        <span key={x.caption}>
          {x.caption} {x.previousText}
          {x.change !== null && <span className={cx('ml-1 tabular-nums', x.change >= 0 ? 'text-ok' : 'text-danger')}>({new Intl.NumberFormat(currentLocale(), { style: 'percent', minimumFractionDigits: 1, maximumFractionDigits: 1, signDisplay: x.change >= 0 ? 'always' : 'auto' }).format(x.change)})</span>}
        </span>
      ))}
      {(current.truncated || previous.truncated) && <span>{t('pager.totalsShown')}</span>}
    </div>
  );
}

/** Minimal, safe markdown: # headings, **bold**, *italic*, bullet lists, paragraphs. No HTML is ever injected. */
export function TextWidget({ widget, params }: WidgetProps) {
  const text = interpolate(widget.text ?? '', params);
  const inline = (s: string, k: number) =>
    s.split(/(\*\*[^*]+\*\*|\*[^*]+\*)/g).map((part, i) =>
      part.startsWith('**') ? <b key={`${k}-${i}`}>{part.slice(2, -2)}</b> : part.startsWith('*') && part.length > 2 ? <i key={`${k}-${i}`}>{part.slice(1, -1)}</i> : part,
    );
  const blocks = text.split(/\n{2,}/);
  return (
    <div className="h-full overflow-auto p-3 text-sm leading-relaxed text-ink">
      {blocks.map((b, i) => {
        if (b.startsWith('# ')) return <h2 key={i} className="mb-2 text-xl font-semibold">{inline(b.slice(2), i)}</h2>;
        if (b.startsWith('## ')) return <h3 key={i} className="mb-2 text-base font-semibold">{inline(b.slice(3), i)}</h3>;
        if (/^[-*] /m.test(b) && b.split('\n').every((l) => /^[-*] /.test(l)))
          return <ul key={i} className="mb-2 list-disc pl-5">{b.split('\n').map((l, j) => <li key={j}>{inline(l.slice(2), j)}</li>)}</ul>;
        return <p key={i} className="mb-2 whitespace-pre-wrap">{inline(b, i)}</p>;
      })}
    </div>
  );
}

/** Content that can't be shown as a role (CWBA-164): hidden while an administrator previews as one. */
function PreviewAware({ children }: { children: React.ReactNode }) {
  if (usePreview()) return <Centered><span className="max-w-sm text-center">{t('widget.previewHidden')}</span></Centered>;
  return <>{children}</>;
}

export function EmbedWidget(props: WidgetProps) {
  // a preview as role (CWBA-164) can't load a page as the role: it would load as the administrator
  return <PreviewAware><EmbedContent {...props} /></PreviewAware>;
}

function EmbedContent({ widget, params, refreshKey }: WidgetProps) {
  const hosts = useEmbedHosts();
  // dashboard filters passed to repository content (CWBA-200); matching by label needs the report's own choices
  const needsDefinition = hasParameterDefinition(widget.path) && (widget.contentParams ?? []).some((m) => (m.send ?? 'match') === 'match');
  const definition = useQuery({ queryKey: ['content-params', widget.path], queryFn: () => loadContentParams(widget.path!), enabled: needsDefinition, staleTime: 5 * 60_000, retry: false });
  if (widget.path) {
    if (needsDefinition && definition.isLoading) return <Centered><Spinner /></Centered>;
    const src = contentUrl(widget.path, contentQuery(widget.contentParams, params, definition.data), widget.hideContentPrompts);
    return <iframe key={refreshKey} title={widget.title} src={src} className="h-full w-full border-0" />;
  }
  if (!widget.url?.trim()) return <Centered>{t('widget.chooseContent')}</Centered>;
  if (!hosts) return <Centered><Spinner /></Centered>;
  const d = embedDecision(widget.url, hosts, window.location.origin);
  if (d.kind === 'blocked') return <Centered><span className="max-w-sm text-center">{d.reason}</span></Centered>;
  return (
    <iframe
      key={refreshKey}
      title={widget.title}
      src={d.src}
      className="h-full w-full border-0"
      {...(d.kind === 'sandboxed' ? { sandbox: d.sandbox, referrerPolicy: 'no-referrer' as const, allow: '' } : {})}
    />
  );
}

export function PromptWidget({ widget, params, setParam, refreshKey, spec }: WidgetProps) {
  const p = widget.prompt;
  const src = p?.source;
  const narrowing = useMemo(() => (p && src && spec ? narrowingFor(spec, p.parameter, src, params) : { kind: 'none' as const, ignored: [] }), [p, src, spec, params]);
  // type-ahead: searched on the server (debounced), so long lists aren't capped at the first page
  const [search, setSearch] = useState('');
  const [needle, setNeedle] = useState('');
  useEffect(() => {
    const t = window.setTimeout(() => setNeedle(search.trim()), 250);
    return () => window.clearTimeout(t);
  }, [search]);
  const values = useQuery({
    queryKey: ['prompt-values', src, narrowing.kind === 'none' ? null : narrowing, needle],
    queryFn: ({ signal }) => fetchPromptValues(src!, narrowing, needle, PAGE, signal),
    enabled: !!src && !!p && !isValueControl(p.control),
    staleTime: 10 * 60_000,
    placeholderData: keepPreviousData,
  });
  useRefetchOn(refreshKey, values.refetch);
  // A narrowed list drops choices the parents no longer allow (e.g. a country outside the chosen territory).
  const narrowed = narrowing.kind !== 'none';
  // only a complete, unsearched list says a choice is gone; a search or a truncated page hides values that still exist
  const offered = values.data && !values.data.truncated && !needle ? values.data.values : undefined;
  const fresh = !values.isPlaceholderData;
  useEffect(() => {
    if (!p || !narrowed || !offered || !fresh) return;
    const cur = params[p.parameter] ?? [];
    const next = pruneSelection(cur, offered);
    if (next !== cur) setParam(p.parameter, next);
  }, [p, narrowed, offered, fresh, params, setParam]);
  const [text, setText] = useState('');
  if (!p) return <Centered>{t('widget.configureFilter')}</Centered>;
  if (isValueControl(p.control) && p.inline) return <div className="flex h-full min-w-0 items-center overflow-hidden [&_.p-2]:p-0"><ValueControl prompt={p} value={params[p.parameter] ?? []} onChange={(v) => setParam(p.parameter, v)} label={widget.title} fallback={spec?.parameters.find((x) => x.name === p.parameter)?.defaults} /></div>;
  if (isValueControl(p.control)) return <ValueControl prompt={p} value={params[p.parameter] ?? []} onChange={(v) => setParam(p.parameter, v)} label={widget.title} fallback={spec?.parameters.find((x) => x.name === p.parameter)?.defaults} />;
  const cur = params[p.parameter] ?? [];
  const has = (v: ParamValue) => cur.some((c) => sameValue(c, v));
  const pick = (v: ParamValue) => setParam(p.parameter, p.multi ? (has(v) ? cur.filter((c) => !sameValue(c, v)) : [...cur, v]) : has(v) ? [] : [v]);
  const results = values.data?.values ?? [];
  const { items: list, hidden } = visibleChoices(results, cur);
  if (values.error) return <ErrorBox error={values.error} />;
  if (values.isLoading) return <Centered><Spinner /></Centered>;
  const searchable = p.control !== 'text' && (!!values.data?.truncated || results.length > 12 || !!search);
  const searchBox = searchable && (
    <div className="px-2 pt-2">
      <input className={inputCls} type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder={t('widget.search')} aria-label={t('widget.searchIn', { title: widget.title })} />
      {(hidden > 0 || values.data?.truncated) && <p className="mt-1 text-xs text-ink-faint">{values.data?.truncated ? t('widget.showingMore', { shown: list.length }) : t('widget.showingOf', { shown: list.length, total: list.length + hidden })}</p>}
      {!!needle && !results.length && <p className="mt-1 text-xs text-ink-faint">{t('widget.noValues', { needle })}</p>}
    </div>
  );
  const body = ((): React.ReactNode => { switch (p.control) {
    case 'text':
      return (
        <form className="flex h-full items-start gap-2 p-2" onSubmit={(e) => { e.preventDefault(); setParam(p.parameter, text ? [{ u: text, c: text }] : []); }}>
          <input className={inputCls} value={text} onChange={(e) => setText(e.target.value)} placeholder={t('widget.typeEnter')} aria-label={widget.title} />
        </form>
      );
    case 'dropdown':
      return (
        <div className="p-2">
          {p.multi ? (
            <Menu items={[{ label: t('all'), checked: !cur.length, onSelect: () => setParam(p.parameter, []) }, { separator: true }, ...list.map((v) => ({ label: v.c, checked: has(v), onSelect: () => pick(v) }))]} trigger={<button className={cx(inputCls, 'truncate text-left')}>{cur.length ? cur.map((c) => c.c).join(', ') : t('all')}</button>} />
          ) : (
            <select className={inputCls} value={cur[0]?.u ?? ''} onChange={(e) => { const v = list.find((x) => x.u === e.target.value); setParam(p.parameter, v ? [v] : []); }} aria-label={widget.title}>
              <option value="">{t('all')}</option>
              {list.map((v) => <option key={v.u} value={v.u}>{v.c}</option>)}
            </select>
          )}
        </div>
      );
    case 'buttons':
      return (
        <div className="flex h-full flex-wrap content-start gap-1.5 overflow-auto p-2">
          <button className={cx('rounded-full border px-3 py-1 text-xs font-medium', !cur.length ? 'border-accent bg-accent text-accent-ink' : 'border-line hover:bg-sunken')} onClick={() => setParam(p.parameter, [])}>{t('all')}</button>
          {list.map((v) => <button key={v.u} className={cx('rounded-full border px-3 py-1 text-xs font-medium', has(v) ? 'border-accent bg-accent text-accent-ink' : 'border-line hover:bg-sunken')} onClick={() => pick(v)}>{v.c}</button>)}
        </div>
      );
    default: // list / radio / checkbox
      return (
        <div className="h-full overflow-auto p-2">
          {(p.control === 'radio' || !p.multi) && (
            <label className="flex cursor-pointer items-center gap-2 py-0.5 text-sm"><input type={p.multi ? 'checkbox' : 'radio'} name={widget.id} checked={!cur.length} onChange={() => setParam(p.parameter, [])} /> {t('all')}</label>
          )}
          {list.map((v) => (
            <label key={v.u} className="flex cursor-pointer items-center gap-2 py-0.5 text-sm">
              <input type={p.multi ? 'checkbox' : 'radio'} name={widget.id} checked={has(v)} onChange={() => pick(v)} /> {v.c}
            </label>
          ))}
        </div>
      );
  } })();
  // beside its label (CWBA-849): one row, the search box (long lists) next to the control
  if (p.inline) return <div className="flex h-full min-w-0 items-center gap-1 [&_.p-2]:p-0 [&_.pt-2]:pt-0 [&_.px-2]:px-0">{searchBox}<div className="min-w-0 flex-1">{body}</div></div>;
  return <div className="flex h-full flex-col">{searchBox}<div className="min-h-0 flex-1">{body}</div></div>;
}

export function WidgetBody(props: WidgetProps) {
  switch (props.widget.type) {
    case 'analysis':
      return <AnalysisWidget {...props} />;
    case 'kpi':
      if (liveOf(props.widget)) return <PreviewAware><LiveTile widget={props.widget} /></PreviewAware>;
      return props.widget.kpi?.measure ? <KpiWidget {...props} /> : <AnalysisWidget {...props} kpi />;
    case 'report':
      return <ReportWidget {...props} />;
    case 'text':
      return <TextWidget {...props} />;
    case 'embed':
      return <EmbedWidget {...props} />;
    case 'prompt':
      return <PromptWidget {...props} />;
  }
}
