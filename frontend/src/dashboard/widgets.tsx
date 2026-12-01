import { keepPreviousData, useQueries, useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { useAnalysisResult, useCubeMeta } from '@studio/common/analyzer/useAnalysis';
import { ErrorBox, Menu, Spinner, cx, inputCls } from '@studio/common/components/ui';
import { olapApi } from '@studio/common/lib/api';
import { readJsonFile, viewerUrl } from '@studio/common/lib/repo';
import type { AnalysisSpec, DashboardSpec, DashboardWidget, ParamValue, ReportSpec } from '@studio/common/lib/types';
import { ReportTable, useReportResult } from '@studio/common/report/ReportView';
import { dateBoundLevels, interpolate, olapFiltersFor, reportFiltersFor, type ParamState } from './params';
import { narrowingFor, pruneSelection, sameValue } from './cascade';
import { PAGE, fetchPromptValues, visibleChoices } from './values';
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
  setParam: (name: string, v: ParamValue[]) => void;
  /** Changes when this widget should re-query (its own timer, the dashboard timer, or a manual refresh). */
  refreshKey: number;
  /** Parameters and widgets of the dashboard, for filters that depend on other filters. */
  spec?: Pick<DashboardSpec, 'parameters' | 'widgets'>;
}

const Centered = ({ children }: { children: React.ReactNode }) => <div className="flex h-full items-center justify-center p-3 text-sm text-ink-soft">{children}</div>;

function linkToggle(w: DashboardWidget, params: ParamState, setParam: WidgetProps['setParam'], v: ParamValue) {
  if (!w.linkParameter) return;
  const cur = params[w.linkParameter] ?? [];
  setParam(w.linkParameter, cur.length === 1 && sameValue(cur[0], v) ? [] : [v]);
}

export function AnalysisWidget({ widget, params, setParam, refreshKey, kpi }: WidgetProps & { kpi?: boolean }) {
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
  const res = useAnalysisResult(file.data, meta.data, extra, membersReady);
  useRefetchOn(refreshKey, res.refetch);
  if (!widget.path) return <Centered>Choose a saved analysis in this widget’s settings.</Centered>;
  if (file.error || meta.error) return <ErrorBox error={file.error ?? meta.error} />;
  if (res.buildError || res.queryError) return <ErrorBox error={res.buildError ?? res.queryError} />;
  if (!res.model || !file.data) return <Centered><Spinner label="Loading…" /></Centered>;
  const view = kpi ? 'kpi' : widget.viewOverride ?? file.data.view;
  const selected = widget.linkParameter ? params[widget.linkParameter]?.[0]?.c : undefined;
  return (
    <div className={cx('relative h-full', res.loading && 'opacity-60')}>
      <AnalysisView
        compact
        model={res.model}
        view={view}
        options={{ ...file.data.options, legend: file.data.options.legend === 'right' ? 'bottom' : file.data.options.legend }}
        handlers={{ onMemberClick: (cell) => cell.member && linkToggle(widget, params, setParam, { u: cell.member.u, c: cell.member.c }) }}
        onPoint={(cell) => cell?.member && linkToggle(widget, params, setParam, { u: cell.member.u, c: cell.member.c })}
      />
      {selected && <span className="absolute right-1 top-1 rounded-full bg-accent px-2 py-0.5 text-[10px] font-semibold text-white">{selected}</span>}
    </div>
  );
}

export function ReportWidget({ widget, params, setParam, refreshKey }: WidgetProps) {
  const file = useSpecFile<ReportSpec>(widget.path);
  const extra = useMemo(() => reportFiltersFor(widget, params), [widget, params]);
  const res = useReportResult(file.data, undefined, extra);
  useRefetchOn(refreshKey, res.refetch);
  if (!widget.path) return <Centered>Choose a saved report in this widget’s settings.</Centered>;
  if (file.error || res.error) return <ErrorBox error={file.error ?? res.error} />;
  if (!file.data || !res.data) return <Centered><Spinner label="Loading…" /></Centered>;
  return (
    <div className={cx('h-full overflow-auto', res.loading && 'opacity-60')}>
      <ReportTable
        compact
        spec={{ ...file.data, options: { ...file.data.options, pageSize: 0 } }}
        lines={res.lines}
        onCell={widget.linkParameter ? (_c, v) => v !== null && v !== undefined && linkToggle(widget, params, setParam, { u: String(v), c: String(v) }) : undefined}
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
      return <AnalysisWidget {...props} kpi />;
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
