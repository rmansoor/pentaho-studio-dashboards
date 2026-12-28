/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ReportTable } from '@studio/common/report/ReportView';
import type { ReportLine } from '@studio/common/report/reportModel';
import type { ReportSpec } from '@studio/common/lib/types';

const model = vi.fn();
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), metaApi: { ...((await orig<{ metaApi: object }>()).metaApi), model: (...a: unknown[]) => model(...a) } }));

/* CWBA-1040: a dashboard's report shows a dataset's numbers as the dataset's model says, as Quick does. */
describe('a report on a dashboard', () => {
  const spec = (format?: object) =>
    ({
      domain: 'review.xmi', model: 'SALES', title: 'Sales', groups: [], filters: [], sort: [], options: { pageSize: 0 },
      columns: [{ id: 'a', column: 'AMOUNT', category: 'c', caption: 'Amount', dataType: 'NUMERIC', aggregation: 'NONE', summary: 'NONE', ...(format ? { format } : {}) }],
    }) as unknown as ReportSpec;
  const lines: ReportLine[] = [{ kind: 'data', depth: 0, values: [100.5] } as ReportLine];
  const show = (s: ReportSpec) =>
    render(
      <QueryClientProvider client={new QueryClient()}>
        <ReportTable compact spec={s} lines={lines} />
      </QueryClientProvider>,
    );
  model.mockResolvedValue({
    domain: 'review.xmi', model: 'SALES', name: 'Sales',
    categories: [{ id: 'c', name: 'Sales', columns: [{ id: 'AMOUNT', name: 'Amount', category: 'c', dataType: 'NUMERIC', mask: '#,##0.00', aggregations: ['SUM'], defaultAggregation: 'SUM' }] }],
  });

  it('uses the model mask for a column without its own format', async () => {
    show(spec());
    expect(await screen.findByText((100.5).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }))).toBeTruthy();
    expect(model).toHaveBeenCalledWith('review.xmi', 'SALES');
  });

  it('keeps the author’s own format', async () => {
    model.mockClear();
    show(spec({ category: 'number', decimals: 0 }));
    expect(await screen.findByText((101).toLocaleString())).toBeTruthy();
    expect(model).not.toHaveBeenCalled();
  });
});
