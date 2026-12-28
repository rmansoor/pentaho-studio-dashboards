/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { X } from 'lucide-react';
import { AnalysisView } from '@studio/common/analyzer/AnalysisView';
import { Spinner, Toggle, cx, inputCls } from '@studio/common/components/ui';
import { ChartTypeSelect } from '@studio/common/components/ChartTypeSelect';
import { PALETTES } from '@studio/common/lib/chart';
import type { ChartType, ModelChartSpec } from '@studio/common/lib/types';
import { isNoAccess, noAccessText } from './builder';
import { AGGS, CHART_POINTS, drawingSpec, measureKey, modelChartMeasures, setEncoding, useModelChart } from './modelChart';
import type { ModelField } from './tableSpec';
import { modelShape } from './fieldStart';
import { SuggestedViews } from './SuggestedViews';
import { buildersTexts as t, textOr } from '../i18n/builders';
import { MapCountrySelect } from './MapCountrySelect';
import { MetricPicker } from './MetricPicker';
import { chartMetricId, chartMetricIds, chartMetricMeasure, useModelMetrics } from './metrics';
import { widgetsTexts as wt } from '../i18n/widgets';

const sel = cx(inputCls, 'h-8 text-sm');

/** The chart's preview: the server's grouped query as the user (row-level security in it), drawn as the widget will be. */
export function ChartPreview({ chart }: { chart: ModelChartSpec }) {
  const res = useModelChart(chart);
  return (
    <>
      <div className="flex items-center gap-2 px-2 py-1 text-xs text-ink-soft">
        {res.loading && <Spinner label={t('common.running')} />}
        {!res.loading && res.data && <span className="tabular-nums">{res.truncated ? t('chart.groupsCut', { count: res.data.rows.length, points: CHART_POINTS }) : t('chart.groups', { count: res.data.rows.length })}</span>}
      </div>
      <div className={cx('relative min-h-0 flex-1 p-2', res.loading && 'opacity-60')}>
        {res.error ? (
          <p role="alert" className="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">{isNoAccess(res.error) ? noAccessText(res.error) : res.error.message}</p>
        ) : res.model ? (
          <AnalysisView compact model={res.model} view={chart.view} options={drawingSpec(chart).options} />
        ) : (
          !res.loading && <p className="text-sm text-ink-soft">{t('chart.chooseAxis')}</p>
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
  // certified metrics on this model (CWBA-804), and drafts, which the chart marks as such
  const metrics = useModelMetrics(chart.source.domain, chart.source.model);
  return (
    <>
      <section className="space-y-2" aria-label={t('chart.encoding')}>
        <h3 className="text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('common.chart')}</h3>
        <label className="block text-xs">{t('chart.xAxis')}
          <select className={sel} aria-label={t('chart.xAxis')} value={chart.encoding.x ?? ''} onChange={(e) => setChart(setEncoding(chart, 'x', byId(e.target.value)))}>
            <option value="" disabled>{t('chart.chooseField')}</option>
            {fieldOptions}
          </select>
        </label>
        <label className="block text-xs">{t('chart.colourBy')}
          <select className={sel} aria-label={t('chart.colourBy')} value={chart.encoding.color ?? ''} onChange={(e) => setChart(setEncoding(chart, 'color', byId(e.target.value)))}>
            <option value="">{t('chart.colourNothing')}</option>
            {fieldOptions}
          </select>
        </label>
        <div className="text-xs">{t('chart.yAxis')}</div>
        <ul className="space-y-1">
          {chart.measures.map((m, i) => (
            <li key={measureKey(m) + i} className="flex items-center gap-1">
              <span className="min-w-0 flex-1 truncate text-sm">{m.caption}</span>
              {chartMetricId(m) ? (
                <span className="w-32 shrink-0 text-xs text-ink-soft" data-chart-metric={chartMetricId(m)}>{wt('metrics.heading')}</span>
              ) : (
              <span className="w-32 shrink-0">
                <select className={cx(inputCls, 'h-7 text-xs')} aria-label={t('chart.aggregationOf', { name: m.caption })} value={m.agg} onChange={(e) => setChart({ ...chart, measures: chart.measures.map((x, j) => (j === i ? { ...x, agg: e.target.value as typeof m.agg } : x)) })}>
                  {AGGS.filter((a) => /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(m.dataType) || a.startsWith('COUNT') || a === 'MINIMUM' || a === 'MAXIMUM').map((a) => <option key={a} value={a}>{textOr(`common.agg.${a}`, a)}</option>)}
                </select>
              </span>
              )}
              <button type="button" className="rounded p-1 text-ink-soft hover:bg-sunken" aria-label={t('table.removeName', { name: m.caption })} onClick={() => setChart({ ...chart, measures: chart.measures.filter((_, j) => j !== i) })}><X size={12} /></button>
            </li>
          ))}
        </ul>
        <select className={cx(inputCls, 'h-7 text-xs')} aria-label={t('chart.addMeasure')} value="" onChange={(e) => { const f = byId(e.target.value); if (f && chart.measures.length < 10) setChart({ ...chart, measures: [...chart.measures, { column: f.id, category: f.categoryId, caption: f.name, dataType: f.dataType, agg: /NUMERIC|NUMBER|INTEGER|DECIMAL|DOUBLE|FLOAT/i.test(f.dataType) ? 'SUM' : 'COUNT' }] }); }}>
          <option value="">{t('chart.addMeasureOption')}</option>
          {fieldOptions}
        </select>
        {!!metrics.data?.metrics.length && (
          <MetricPicker metrics={metrics.data.metrics} inUse={chartMetricIds(chart)} onAdd={(m) => chart.measures.length < 10 && setChart({ ...chart, measures: [...chart.measures, chartMetricMeasure(m)] })} />
        )}
      </section>
      <section className="space-y-2" aria-label={t('chart.look')}>
        <h3 className="text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('chart.look')}</h3>
        <SuggestedViews shape={modelShape(chart)} current={chart.view} onPick={(view) => setChart({ ...chart, view })} />
        <label className="block text-xs">{t('chart.chartType')}
          <ChartTypeSelect<ChartType> className={sel} value={chart.view} measures={modelChartMeasures(chart)} onChange={(view) => setChart({ ...chart, view })} />
        </label>
        {chart.view === 'regionmap' && <MapCountrySelect className={sel} value={chart.options.mapCountry} onChange={(mapCountry) => set({ mapCountry })} />}
        <label className="block text-xs">{t('chart.colours')}
          <select className={sel} aria-label={t('chart.colours')} value={chart.options.palette} onChange={(e) => set({ palette: e.target.value })}>
            {Object.keys(PALETTES).map((p) => <option key={p} value={p}>{textOr(`chart.palette.${p}`, p[0].toUpperCase() + p.slice(1))}</option>)}
          </select>
        </label>
        <label className="block text-xs">{t('chart.legend')}
          <select className={sel} aria-label={t('chart.legend')} value={chart.options.legend} onChange={(e) => set({ legend: e.target.value as ModelChartSpec['options']['legend'] })}>
            <option value="top">{t('chart.top')}</option><option value="right">{t('chart.right')}</option><option value="bottom">{t('chart.bottom')}</option><option value="none">{t('chart.none')}</option>
          </select>
        </label>
        <Toggle checked={chart.options.dataLabels} onChange={(dataLabels) => set({ dataLabels })} label={t('chart.showValues')} />
      </section>
      {chart.filters.length > 0 && (
        <section className="space-y-1" aria-label={t('table.filters')}>
          <h3 className="text-xs font-semibold uppercase tracking-wide text-ink-soft">{t('table.filters')}</h3>
          {chart.filters.map((f) => (
            <div key={f.id} className="flex items-center gap-1 text-xs">
              <span className="min-w-0 flex-1 truncate">{f.caption}: {f.values.join(', ') || textOr(`common.op.${f.op}`, f.op.toLowerCase())}</span>
              <button type="button" className="rounded p-1 text-ink-soft hover:bg-sunken" aria-label={t('table.removeFilter', { name: f.caption })} onClick={() => setChart({ ...chart, filters: chart.filters.filter((x) => x.id !== f.id) })}><X size={12} /></button>
            </div>
          ))}
        </section>
      )}
      <p className="text-xs text-ink-soft">{t('chart.modelHint')}</p>
    </>
  );
}
