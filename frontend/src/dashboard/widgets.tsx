import { keepPreviousData, useQueries, useQuery } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { depthLookup, useAnalysisResult, useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { buildMdx } from '@studio/common/lib/mdx';
import { ErrorBox, Menu, Spinner, cx, inputCls, toast } from '@studio/common/components/ui';
import { olapApi } from '@studio/common/lib/api';
import { readJsonFile, viewerUrl } from '@studio/common/lib/repo';
import type { AnalysisSpec, DashboardSpec, DashboardWidget, KpiConfig, ParamValue, ReportSpec } from '@studio/common/lib/types';
import type { PivotHeaderCell } from '@studio/common/lib/pivot';
import { ReportTable, useReportResult } from '@studio/common/report/ReportView';
import { useReportFreshness } from './freshness';
import { clickValue, dateBoundLevels, memberValue, interpolate, olapFiltersFor, reportFiltersFor, valueText, type ParamState } from './params';
import { MAX_SELECTED, selectionValue, toggleValue } from './select';
import { narrowingFor, pruneSelection, sameValue } from './cascade';
import { PAGE, fetchPromptValues, visibleChoices } from './values';
import { fmtNumber, kpiProblem, kpiResult, kpiSpec, rowsFromCellSet, type KpiResult } from './kpi';
import { ValueControl } from './ValueControl';
import { isValueControl } from './dates';
import { embedDecision, useEmbedHosts } from './embed';
import { useRefetchOn } from './refresh';

export function useSpecFile<T>(path?: string) {
  return useQuery({ queryKey: ['file', path], queryFn: () => readJsonFile<T>(path!), enabled: !!path, staleTime: 5 * 60_000 });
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
  spec?: Pick<DashboardSpec, 'parameters' | 'widgets'>;
}

const Centered = ({ children }: { children: React.ReactNode }) => <div className="flex h-full items-center justify-center p-3 text-sm text-ink-soft">{children}</div>;

function linkToggle(w: DashboardWidget, params: ParamState, setParam: WidgetProps['setParam'], v: ParamValue) {
  if (!w.linkParameter) return;
  const cur = params[w.linkParameter] ?? [];
  setParam(w.linkParameter, cur.length === 1 && sameValue(cur[0], v) ? [] : [v], w.id);
}

/** The analysis file, its cube, and the dashboard filters that apply to the widget (ready once time-level members are in). */
function useOlapWidget(widget: DashboardWidget, params: ParamState) {
  const file = useSpecFile<AnalysisSpec>(widget.path);
  const meta = useCubeMeta(file.data?.catalog, file.data?.cube);
  // date filters on time levels list only periods the cube has, so fetch those levels' members (small, cached)
  const timeLevels = useMemo(() => dateBoundLevels(widget, params), [widget, params]);
  const levelMembers = useQueries({
    queries: timeLevels.map((level) => ({
      queryKey: ['level-members', file.data?.catalog, file.data?.cube, level],
      queryFn: () => olapApi.members(file.data!.catalog, file.data!.cube, level, undefined, 20_000),
      enabled: !!file.data,
      staleTime: 30 * 60_000,
    })),
  });
  const membersReady = levelMembers.every((q) => q.data);
  const memberSets = useMemo(
    () => new Map(timeLevels.map((l, i) => [l, new Set(levelMembers[i]?.data?.members.map((m) => m.u))] as const)),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [timeLevels, membersReady],
  );
  const extra = useMemo(() => {
    const formats = new Map(meta.data?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels.map((l) => [l.uniqueName, l.dateFormat] as const))) ?? []);
    return olapFiltersFor(widget, params, (level) => {
      const known = memberSets.get(level);
      return { dateFormat: formats.get(level), exists: known && known.size ? (u) => known.has(u) : undefined };
    });
  }, [widget, params, meta.data, memberSets]);
  const dateFormatOf = useCallback(
    (level: string) => meta.data?.dimensions.flatMap((d) => d.hierarchies.flatMap((h) => h.levels)).find((l) => l.uniqueName === level)?.dateFormat,
    [meta.data],
  );
  return { file, meta, extra, membersReady, dateFormatOf };
}

export function AnalysisWidget({ widget, params, setParam, sourceOf, refreshKey, kpi }: WidgetProps & { kpi?: boolean }) {
  const { file, meta, extra, membersReady, dateFormatOf } = useOlapWidget(widget, params);
  const res = useAnalysisResult(file.data, meta.data, extra, membersReady);
  useRefetchOn(refreshKey, res.refetch);
  useReportFreshness(widget.id, res.updatedAt);
  // kept stable, so a re-render doesn't redraw the chart (and drop a brushed area)
  const fileOptions = file.data?.options;
  const options = useMemo(() => (fileOptions ? { ...fileOptions, legend: fileOptions.legend === 'right' ? ('bottom' as const) : fileOptions.legend } : undefined), [fileOptions]);
  if (!widget.path) return <Centered>Choose a saved analysis in this widget’s settings.</Centered>;
  if (file.error || meta.error) return <ErrorBox error={file.error ?? meta.error} />;
  if (res.buildError || res.queryError) return <ErrorBox error={res.buildError ?? res.queryError} />;
  if (!res.model || !file.data) return <Centered><Spinner label="Loading…" /></Centered>;
  const view = kpi ? 'kpi' : widget.viewOverride ?? file.data.view;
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
          else toast(`That selects ${members.length.toLocaleString()} points. Select at most ${MAX_SELECTED} at a time, or a range of periods.`, 'error');
        }
      }
    : undefined;
  return (
    <div className={cx('relative h-full', res.loading && 'opacity-60')}>
      <AnalysisView
        compact
        model={res.model}
        view={view}
        options={options!}
        handlers={{ onMemberClick: (cell) => cell.member && linkToggle(widget, params, setParam, memberValue(cell.member)) }}
        onPoint={(cell) => cell?.member && linkToggle(widget, params, setParam, memberValue(cell.member))}
        onSelect={onSelect}
        selecting={!!link && linked.length > 0 && sourceOf?.(link) === widget.id}
      />
      {selected && <span className="absolute left-1 top-1 max-w-[70%] truncate rounded-full bg-accent px-2 py-0.5 text-[10px] font-semibold text-white" title={selected}>{selected}</span>}
    </div>
  );
}

/** A KPI tile: value, comparison with change and status, sparkline (CWBA-139). */
export function KpiWidget({ widget, params, refreshKey }: WidgetProps) {
  const kpi = widget.kpi!;
  const { file, meta, extra, membersReady } = useOlapWidget(widget, params);
  const built = useMemo(() => {
    if (!file.data || !meta.data) return null;
    const problem = kpiProblem(kpi, meta.data);
    if (problem) return { problem };
    // dashboard filters replace the file's own member filters on the same level, as in useAnalysisResult
    const replaced = new Set(extra.map((f) => f.level));
    const base = { ...file.data, filters: [...file.data.filters.filter((f) => !(replaced.has(f.level) && (f.kind === 'members' || f.kind === 'captions'))), ...extra] };
    try {
      return { mdx: buildMdx(kpiSpec(base, meta.data, kpi), meta.data.cube, depthLookup(meta.data)).mdx };
    } catch (e) {
      return { problem: (e as Error).message };
    }
  }, [file.data, meta.data, kpi, extra]);
  const q = useQuery({
    queryKey: ['mdx', file.data?.catalog, built?.mdx],
    queryFn: ({ signal }) => olapApi.query(file.data!.catalog, built!.mdx!, signal),
    enabled: membersReady && !!built?.mdx,
    staleTime: 60_000,
    retry: false,
    placeholderData: keepPreviousData,
  });
  useRefetchOn(refreshKey, q.refetch);
  useReportFreshness(widget.id, q.dataUpdatedAt);
  const result = useMemo(() => (q.data ? kpiResult(rowsFromCellSet(q.data), kpi) : null), [q.data, kpi]);
  if (!widget.path) return <Centered>Choose a saved analysis in this widget’s settings.</Centered>;
  if (file.error || meta.error) return <ErrorBox error={file.error ?? meta.error} />;
  if (built && 'problem' in built) return <Centered>{built.problem}</Centered>;
  if (q.error) return <ErrorBox error={q.error} />;
  if (!result) return <Centered><Spinner label="Loading…" /></Centered>;
  return <KpiTile kpi={kpi} result={result} caption={kpi.label || meta.data?.measures.find((m) => m.uniqueName === kpi.measure)?.caption || ''} dim={q.isFetching} />;
}

const STATUS_CLS = { good: 'text-ok', warn: 'text-[var(--hx-warning-fg,#b45309)]', bad: 'text-danger' } as const;
const STATUS_BAR = { good: 'bg-ok', warn: 'bg-[var(--hx-warning-fg,#b45309)]', bad: 'bg-danger' } as const;

export function KpiTile({ kpi, result: r, caption, dim }: { kpi: KpiConfig; result: KpiResult; caption: string; dim?: boolean }) {
  const up = (r.delta ?? 0) > 0;
  const arrow = r.delta === null || r.delta === 0 ? '■' : up ? '▲' : '▼';
  const pct = r.deltaPct === null ? '' : `${r.deltaPct > 0 ? '+' : ''}${r.deltaPct.toLocaleString(undefined, { maximumFractionDigits: 1 })}%`;
  const abs = r.delta === null ? '' : `${r.delta > 0 ? '+' : ''}${fmtNumber(r.delta)}`;
  const tone = r.status ? STATUS_CLS[r.status] : 'text-ink-soft';
  return (
    <div className={cx('relative flex h-full flex-col justify-center gap-1 overflow-hidden px-3 py-2', dim && 'opacity-60')} data-kpi-status={r.status ?? ''}>
      {r.status && <span className={cx('absolute inset-y-2 left-0 w-1 rounded-r', STATUS_BAR[r.status])} aria-hidden />}
      <div className="text-[11px] font-semibold uppercase tracking-wide text-ink-soft">{caption}{r.period ? <span className="font-normal normal-case"> · {r.period}</span> : null}</div>
      <div className="text-3xl font-semibold tabular-nums text-ink" data-kpi-value>{r.formatted}</div>
      {r.compare && (
        <div className={cx('text-xs tabular-nums', tone)} data-kpi-delta>
          {arrow} {pct || abs} {pct && abs ? <span className="text-ink-soft">({abs})</span> : null} <span className="text-ink-soft">vs {r.compare.label} ({r.compare.formatted})</span>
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
    <svg viewBox="0 0 100 30" preserveAspectRatio="none" className={cx('h-8 w-full', className)} role="img" aria-label={`Trend over the last ${values.length} periods`}>
      <polyline points={pts} fill="none" stroke="currentColor" strokeWidth="1.5" vectorEffect="non-scaling-stroke" />
    </svg>
  );
}

export function ReportWidget({ widget, params, setParam, refreshKey }: WidgetProps) {
  const file = useSpecFile<ReportSpec>(widget.path);
  const extra = useMemo(() => reportFiltersFor(widget, params), [widget, params]);
  const res = useReportResult(file.data, undefined, extra);
  useRefetchOn(refreshKey, res.refetch);
  useReportFreshness(widget.id, res.updatedAt);
  if (!widget.path) return <Centered>Choose a saved report in this widget’s settings.</Centered>;
  if (file.error || res.error) return <ErrorBox error={file.error ?? res.error} />;
  if (!file.data || !res.data) return <Centered><Spinner label="Loading…" /></Centered>;
  return (
    <div className={cx('h-full overflow-auto', res.loading && 'opacity-60')}>
      <ReportTable
        compact
        spec={{ ...file.data, options: { ...file.data.options, pageSize: 0 } }}
        lines={res.lines}
        onCell={widget.linkParameter ? (c, v) => { const pv = clickValue(c, v); if (pv) linkToggle(widget, params, setParam, pv); } : undefined}
      />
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

export function EmbedWidget({ widget, refreshKey }: WidgetProps) {
  const hosts = useEmbedHosts();
  if (widget.path) return <iframe key={refreshKey} title={widget.title} src={viewerUrl(widget.path)} className="h-full w-full border-0" />;
  if (!widget.url?.trim()) return <Centered>Choose repository content or a web address in this widget’s settings.</Centered>;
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
  if (!p) return <Centered>Configure this filter in its settings.</Centered>;
  if (isValueControl(p.control)) return <ValueControl prompt={p} value={params[p.parameter] ?? []} onChange={(v) => setParam(p.parameter, v)} label={widget.title} />;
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
      <input className={inputCls} type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Search…" aria-label={`Search ${widget.title}`} />
      {(hidden > 0 || values.data?.truncated) && <p className="mt-1 text-[11px] text-ink-faint">Showing {list.length}{values.data?.truncated ? '+' : ` of ${list.length + hidden}`}. Type to narrow.</p>}
      {!!needle && !results.length && <p className="mt-1 text-[11px] text-ink-faint">No values contain “{needle}”.</p>}
    </div>
  );
  const body = ((): React.ReactNode => { switch (p.control) {
    case 'text':
      return (
        <form className="flex h-full items-start gap-2 p-2" onSubmit={(e) => { e.preventDefault(); setParam(p.parameter, text ? [{ u: text, c: text }] : []); }}>
          <input className={inputCls} value={text} onChange={(e) => setText(e.target.value)} placeholder="Type and press Enter" aria-label={widget.title} />
        </form>
      );
    case 'dropdown':
      return (
        <div className="p-2">
          {p.multi ? (
            <Menu items={[{ label: 'All', checked: !cur.length, onSelect: () => setParam(p.parameter, []) }, { separator: true }, ...list.map((v) => ({ label: v.c, checked: has(v), onSelect: () => pick(v) }))]} trigger={<button className={cx(inputCls, 'truncate text-left')}>{cur.length ? cur.map((c) => c.c).join(', ') : 'All'}</button>} />
          ) : (
            <select className={inputCls} value={cur[0]?.u ?? ''} onChange={(e) => { const v = list.find((x) => x.u === e.target.value); setParam(p.parameter, v ? [v] : []); }} aria-label={widget.title}>
              <option value="">All</option>
              {list.map((v) => <option key={v.u} value={v.u}>{v.c}</option>)}
            </select>
          )}
        </div>
      );
    case 'buttons':
      return (
        <div className="flex h-full flex-wrap content-start gap-1.5 overflow-auto p-2">
          <button className={cx('rounded-full border px-3 py-1 text-xs font-medium', !cur.length ? 'border-accent bg-accent text-white' : 'border-line hover:bg-sunken')} onClick={() => setParam(p.parameter, [])}>All</button>
          {list.map((v) => <button key={v.u} className={cx('rounded-full border px-3 py-1 text-xs font-medium', has(v) ? 'border-accent bg-accent text-white' : 'border-line hover:bg-sunken')} onClick={() => pick(v)}>{v.c}</button>)}
        </div>
      );
    default: // list / radio / checkbox
      return (
        <div className="h-full overflow-auto p-2">
          {(p.control === 'radio' || !p.multi) && (
            <label className="flex cursor-pointer items-center gap-2 py-0.5 text-sm"><input type={p.multi ? 'checkbox' : 'radio'} name={widget.id} checked={!cur.length} onChange={() => setParam(p.parameter, [])} /> All</label>
          )}
          {list.map((v) => (
            <label key={v.u} className="flex cursor-pointer items-center gap-2 py-0.5 text-sm">
              <input type={p.multi ? 'checkbox' : 'radio'} name={widget.id} checked={has(v)} onChange={() => pick(v)} /> {v.c}
            </label>
          ))}
        </div>
      );
  } })();
  return <div className="flex h-full flex-col">{searchBox}<div className="min-h-0 flex-1">{body}</div></div>;
}

export function WidgetBody(props: WidgetProps) {
  switch (props.widget.type) {
    case 'analysis':
      return <AnalysisWidget {...props} />;
    case 'kpi':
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
