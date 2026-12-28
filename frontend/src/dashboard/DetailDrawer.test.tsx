/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DetailsPlan } from '@studio/common/lib/details';
import type { CubeMeta, OlapFilter } from '@studio/common/lib/types';

const drillThrough = vi.fn();
const query = vi.fn();
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), olapApi: { drillThrough: (...a: unknown[]) => drillThrough(...a), query: (...a: unknown[]) => query(...a) } }));
const { DetailDrawer } = await import('./DetailDrawer');

afterEach(() => {
  cleanup();
  drillThrough.mockReset();
  query.mockReset();
});

const meta = {
  cube: 'C',
  measures: [{ uniqueName: '[Measures].[Sales]', caption: 'Sales', calculated: false }],
  dimensions: [{ uniqueName: '[Markets]', hierarchies: [{ uniqueName: '[Markets]', hasAll: true, levels: [{ uniqueName: '[Markets].[Country]', caption: 'Country', depth: 1 }] }] }],
} as unknown as CubeMeta;
const plain: DetailsPlan = { cube: 'C', measure: '[Measures].[Sales]', parts: [{ set: '{[Markets].[EMEA]}', lookup: null, filters: [], without: null }] };
const MDX = 'SELECT {[Measures].[Sales]} ON COLUMNS\nFROM [C]\nWHERE {[Markets].[EMEA]}';
const top = { id: 't', kind: 'topN', mode: 'top', count: 2000, measure: '[Measures].[Sales]', level: '[Customers].[Customer]', hierarchy: '[Customers]', caption: 'Customer' } as OlapFilter;
const ranked: DetailsPlan = { ...plain, parts: [...plain.parts, { set: null, lookup: 'LOOKUP', filters: [top], without: null }] };
const cell = (v: number) => ({ columns: [], rows: [], cells: [[[v, String(v)]]] });

const show = (plan = plain, value: number | null = 3757.26) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DetailDrawer source={{ kind: 'olap', catalog: 'SteelWheels', plan, value, meta }} title="Sales · EMEA · 2004" onClose={vi.fn()} />
    </QueryClientProvider>,
  );
const drawer = () => screen.getByRole('dialog', { name: 'Details' }).textContent;

describe('DetailDrawer (CWBA-146, CWBA-420)', () => {
  it('lists the rows behind the number, with every column', async () => {
    query.mockResolvedValue(cell(3757.26));
    drillThrough.mockResolvedValue({ columns: ['Country', 'Customer', 'Sales'], rows: [['France', 'Atelier', 3757.26]], truncated: true });
    show();
    expect(await screen.findByText('Atelier')).toBeTruthy();
    expect(drillThrough).toHaveBeenCalledWith('SteelWheels', MDX, 500, ['[Markets].[Country]', '[Measures].[Sales]']);
    expect(drawer()).toContain('1 row (the first 500)');
    expect(screen.getByText('Sales · EMEA · 2004')).toBeTruthy();
    expect(screen.getByRole('button', { name: /Download CSV/ })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('falls back to the default columns when the cube cannot return every one, and says so', async () => {
    query.mockResolvedValue(cell(3757.26));
    drillThrough.mockRejectedValueOnce(new Error('bad RETURN')).mockResolvedValueOnce({ columns: ['Territory', 'Sales'], rows: [['EMEA', 1]], truncated: false });
    show();
    expect(await screen.findByText('EMEA')).toBeTruthy();
    expect(drillThrough).toHaveBeenLastCalledWith('SteelWheels', MDX, 500);
    expect(drawer()).toContain('only the levels this value is split by');
  });

  it("names a filter it can't apply before it shows any rows", async () => {
    query.mockImplementation(async (_c: string, mdx: string) => (mdx === 'LOOKUP' ? { columns: [], rows: Array.from({ length: 2000 }, (_, i) => [{ u: `[Customers].[${i}]`, c: String(i) }]), cells: [] } : cell(9)));
    drillThrough.mockResolvedValue({ columns: ['Sales'], rows: [[9]], truncated: false });
    show(ranked);
    expect((await screen.findByRole('alert')).textContent).toContain('Top 2000 Customer by Sales');
    expect(drillThrough).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Show rows without this filter' }));
    expect(await screen.findByRole('button', { name: /Download CSV/ })).toBeTruthy();
    expect(screen.getByRole('alert').textContent).toContain('Top 2000 Customer by Sales');
  });

  it('says when the rows make another number, and when the filters leave none', async () => {
    query.mockResolvedValue(cell(5));
    drillThrough.mockResolvedValue({ columns: ['Sales'], rows: [[5]], truncated: false });
    show(plain, 7);
    expect((await screen.findByRole('alert')).textContent).toContain('These rows make 5, not the 7 you clicked');
    cleanup();
    query.mockResolvedValue({ columns: [], rows: [], cells: [] });
    show(ranked);
    expect(await screen.findByText(/leave no rows behind this number/)).toBeTruthy();
  });

  it("shows the server's note above the rows", async () => {
    query.mockResolvedValue(cell(3757.26));
    drillThrough.mockResolvedValue({ columns: ['Customer'], rows: [['Atelier']], truncated: false, note: 'Some of these rows are not part of the number.' });
    show();
    const row = await screen.findByText('Atelier');
    const note = screen.getByText('Some of these rows are not part of the number.');
    expect(note.compareDocumentPosition(row) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
});

// CWBA-829: the drawer covers the page, so the Helix console around the tool is blocked while it is open.
describe('DetailDrawer in the Helix console', () => {
  it('tells the console when it opens and when it closes', async () => {
    const real = Object.getOwnPropertyDescriptor(window, 'parent');
    const notify = vi.fn();
    Object.defineProperty(window, 'parent', { configurable: true, value: { mantle_notifyGlasspaneListeners: notify } });
    try {
      query.mockResolvedValue(cell(1));
      drillThrough.mockResolvedValue({ columns: ['Country'], rows: [['France']], truncated: false });
      const view = show();
      expect(notify.mock.calls).toEqual([[true]]);
      view.unmount();
      expect(notify.mock.calls).toEqual([[true], [false]]);
    } finally {
      if (real) Object.defineProperty(window, 'parent', real);
    }
  });
});
