/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ChartTypeSelect } from '@studio/common/components/ChartTypeSelect';
import type { CellSetJson, ChartType, DashboardWidget, ModelChartSpec } from '@studio/common/lib/types';
import { modelChartApi, modelChartMeasures } from './modelChart';
import { AnalysisWidget } from './widgets';

// as in tiles.test.tsx: the click menu's library brings a second copy of React into the tests
vi.mock('@studio/common/components/ui', async (original) => ({ ...(await original<object>()), PointMenu: () => null }));
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

/* CWBA-417: a chart that needs a total is refused where it's picked, and a saved one explains itself. */
const chart = (agg: 'SUM' | 'AVERAGE', view: ChartType): ModelChartSpec => ({
  version: 1, kind: 'modelChart', title: 'Orders', source: { domain: 'd', model: 'M' },
  dimensions: [{ column: 'REGION', category: 'c', caption: 'Region', dataType: 'STRING' }],
  measures: [{ column: 'AMOUNT', category: 'c', caption: 'Amount', dataType: 'NUMERIC', agg }],
  filters: [], limit: 1000, view, encoding: { x: 'REGION' }, options: { legend: 'top', dataLabels: false, palette: 'studio' },
});
const option = (name: RegExp) => screen.getByRole('option', { name }) as HTMLOptionElement;

describe('picking a chart type', () => {
  const pick = (agg: 'SUM' | 'AVERAGE', view: ChartType) => render(<label>Chart type<ChartTypeSelect<ChartType> value={view} measures={modelChartMeasures(chart(agg, view))} onChange={() => {}} /></label>);

  it('an average: 100% stacked and waterfall say what they need and can’t be picked', () => {
    pick('AVERAGE', 'column');
    for (const name of [/^100% stacked column \(needs a sum or count\)$/, /^100% stacked bar \(needs/, /^Waterfall \(needs/]) expect(option(name).disabled).toBe(true);
    expect(option(/^Stacked column$/).disabled).toBe(false);
    expect(screen.queryByRole('note')).toBeNull();
  });

  it('a sum: nothing changes', () => {
    pick('SUM', 'column');
    expect(option(/^100% stacked column$/).disabled).toBe(false);
  });

  it('one that was picked before stays picked, with the reason', () => {
    pick('AVERAGE', 'pctColumn');
    expect((screen.getByRole('combobox') as HTMLSelectElement).value).toBe('pctColumn');
    expect(option(/^100% stacked column/).disabled).toBe(false);
    expect(screen.getByRole('note').textContent).toContain('Amount can’t be added up');
  });
});

it('a saved 100% stacked chart of an average says why it isn’t drawn, and keeps its type', async () => {
  const cs: CellSetJson = { columns: [[{ u: 'm:AMOUNT:AVERAGE', c: 'Amount', l: '', h: '', d: 0 }]], rows: [[{ u: 'REGION=EMEA', c: 'EMEA', l: 'REGION', h: '', d: 0 }]], cells: [[[4, '4']]] };
  vi.spyOn(modelChartApi, 'run').mockResolvedValue(cs);
  const widget: DashboardWidget = { id: 'w', type: 'analysis', title: '', showTitle: false, query: { kind: 'chart', spec: chart('AVERAGE', 'pctColumn') } };
  render(<QueryClientProvider client={new QueryClient()}><AnalysisWidget widget={widget} params={{}} setParam={() => {}} refreshKey={0} /></QueryClientProvider>);
  await waitFor(() => expect(screen.getByRole('status').textContent).toBe('A 100% stacked chart shows each part as a share of a total, and Amount can’t be added up. Choose another chart type, or a measure that is a plain sum or count.'));
  expect(widget.query!.spec).toMatchObject({ view: 'pctColumn' });
});
