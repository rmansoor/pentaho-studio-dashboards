import { X } from 'lucide-react';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { Spinner, Toggle, cx, inputCls } from '@studio/common/components/ui';
import { CHART_TYPES, PALETTES } from '@studio/common/lib/chart';
import type { ChartType, ModelChartSpec } from '@studio/common/lib/types';
import { NO_ACCESS, isNoAccess } from './builder';
import { AGGS, CHART_POINTS, drawingSpec, measureKey, setEncoding, useModelChart } from './modelChart';
import type { ModelField } from './tableSpec';
import { modelShape } from './fieldStart';
import { SuggestedViews } from './SuggestedViews';

const sel = cx(inputCls, 'h-8 text-sm');
const AGG_LABEL: Record<string, string> = { SUM: 'Sum', AVERAGE: 'Average', COUNT: 'Count', COUNT_DISTINCT: 'Count distinct', MINIMUM: 'Minimum', MAXIMUM: 'Maximum' };

/** The chart's preview: the server's grouped query as the user (row-level security in it), drawn as the widget will be. */
export function ChartPreview({ chart }: { chart: ModelChartSpec }) {
  const res = useModelChart(chart);
  return (
    <>
      <div className="flex items-center gap-2 px-2 py-1 text-xs text-ink-soft">
        {res.loading && <Spinner label="Running…" />}
        {!res.loading && res.data && <span className="tabular-nums">{res.data.rows.length.toLocaleString()} groups · run as you{res.truncated ? ` · cut at ${CHART_POINTS.toLocaleString()} points` : ''}</span>}
      </div>
      <div className={cx('relative min-h-0 flex-1 p-2', res.loading && 'opacity-60')}>
        {res.error ? (
          <p role="alert" className="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">{isNoAccess(res.error) ? NO_ACCESS : res.error.message}</p>
        ) : res.model ? (
          <AnalysisView compact model={res.model} view={chart.view} options={drawingSpec(chart).options} />
        ) : (
          !res.loading && <p className="text-sm text-ink-soft">Choose an x axis and a measure.</p>
        )}
      </div>
    </>
  );
}

/** The chart's wells (x axis, colour, measures) and look (type, colours, legend, values). */
export function ChartSettings({ chart, setChart, fields }: { chart: ModelChartSpec; setChart: (c: ModelChartSpec) => void; fields: ModelField[] }) {
  const byId = (id: string) => fields.find((f) => f.id === id) ?? null;
  const fieldOptions = fields.map((f) => <option key={f.id} value={f.id}>{f.categoryName} › {f.name}</option>);
  const set = (o: Partial<ModelChartSpec['options']>) => setChart({ ...chart, options: { ...chart.options, ...o } });
  return (
    <>
      <section className="space-y-2" aria-label="Encoding">
        <h3 className="text-[11px] font-semibold uppercase tracking-wide text-ink-soft">Chart</h3>
        <label className="block text-xs">X axis
          <select className={sel} aria-label="X axis" value={chart.encoding.x ?? ''} onChange={(e) => setChart(setEncoding(chart, 'x', byId(e.target.value)))}>
            <option value="" disabled>Choose a field…</option>
            {fieldOptions}
          </select>
        </label>
        <label className="block text-xs">Colour by
          <select className={sel} aria-label="Colour by" value={chart.encoding.color ?? ''} onChange={(e) => setChart(setEncoding(chart, 'color', byId(e.target.value)))}>
            <option value="">Nothing (one colour per measure)</option>
            {fieldOptions}
          </select>
        </label>
        <div className="text-xs">Y axis (measures)</div>
        <ul className="space-y-1">
          {chart.measures.map((m, i) => (
            <li key={measureKey(m) + i} className="flex items-center gap-1">
              <span className="min-w-0 flex-1 truncate text-sm">{m.caption}</span>
              <span className="w-32 shrink-0">
                <select className={cx(inputCls, 'h-7 text-xs')} aria-label={`Aggregation of ${m.caption}`} value={m.agg} onChange={(e) => setChart({ ...chart, measures: chart.measures.map((x, j) => (j === i ? { ...x, agg: e.target.value as typeof m.agg } : x)) })}>
                  {AGGS.filter((a) => /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(m.dataType) || a.startsWith('COUNT') || a === 'MINIMUM' || a === 'MAXIMUM').map((a) => <option key={a} value={a}>{AGG_LABEL[a]}</option>)}
                </select>
              </span>
              <button type="button" className="rounded p-1 text-ink-soft hover:bg-sunken" aria-label={`Remove ${m.caption}`} onClick={() => setChart({ ...chart, measures: chart.measures.filter((_, j) => j !== i) })}><X size={12} /></button>
            </li>
          ))}
        </ul>
        <select className={cx(inputCls, 'h-7 text-xs')} aria-label="Add a measure" value="" onChange={(e) => { const f = byId(e.target.value); if (f && chart.measures.length < 10) setChart({ ...chart, measures: [...chart.measures, { column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType, agg: /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(f.dataType) ? 'SUM' : 'COUNT' }] }); }}>
          <option value="">+ Add a measure…</option>
          {fieldOptions}
        </select>
      </section>
      <section className="space-y-2" aria-label="Look">
        <h3 className="text-[11px] font-semibold uppercase tracking-wide text-ink-soft">Look</h3>
        <SuggestedViews shape={modelShape(chart)} current={chart.view} onPick={(view) => setChart({ ...chart, view })} />
        <label className="block text-xs">Chart type
          <select className={sel} aria-label="Chart type" value={chart.view} onChange={(e) => setChart({ ...chart, view: e.target.value as ChartType })}>
            {CHART_TYPES.filter((c) => c.id !== 'table').map((c) => <option key={c.id} value={c.id}>{c.label}</option>)}
          </select>
        </label>
        <label className="block text-xs">Colours
          <select className={sel} aria-label="Colours" value={chart.options.palette} onChange={(e) => set({ palette: e.target.value })}>
            {Object.keys(PALETTES).map((p) => <option key={p} value={p}>{p[0].toUpperCase() + p.slice(1)}</option>)}
          </select>
        </label>
        <label className="block text-xs">Legend
          <select className={sel} aria-label="Legend" value={chart.options.legend} onChange={(e) => set({ legend: e.target.value as ModelChartSpec['options']['legend'] })}>
            <option value="top">Top</option><option value="right">Right</option><option value="bottom">Bottom</option><option value="none">None</option>
          </select>
        </label>
        <Toggle checked={chart.options.dataLabels} onChange={(dataLabels) => set({ dataLabels })} label="Show values on the chart" />
      </section>
      {chart.filters.length > 0 && (
        <section className="space-y-1" aria-label="Filters">
          <h3 className="text-[11px] font-semibold uppercase tracking-wide text-ink-soft">Filters</h3>
          {chart.filters.map((f) => (
            <div key={f.id} className="flex items-center gap-1 text-xs">
              <span className="min-w-0 flex-1 truncate">{f.caption}: {f.values.join(', ') || f.op.toLowerCase()}</span>
              <button type="button" className="rounded p-1 text-ink-soft hover:bg-sunken" aria-label={`Remove the filter on ${f.caption}`} onClick={() => setChart({ ...chart, filters: chart.filters.filter((x) => x.id !== f.id) })}><X size={12} /></button>
            </div>
          ))}
        </section>
      )}
      <p className="text-xs text-ink-soft">Add filters in Table; they carry over. The dashboard’s own filters are connected in the widget’s Settings.</p>
    </>
  );
}
