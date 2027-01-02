/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DashboardWidget, ParamValue } from '@studio/common/lib/types';
import { formatDay } from '@studio/common/components/DateInput';

type PromptConfig = NonNullable<DashboardWidget['prompt']>;

const io = vi.hoisted(() => ({ fetch: vi.fn() }));
vi.mock('./values', async (orig) => ({ ...(await orig<object>()), fetchPromptValues: io.fetch }));

const { PromptWidget } = await import('./widgets');

const TERRITORIES: ParamValue[] = ['APAC', 'EMEA', 'Japan', 'NA'].map((t) => ({ u: `[Markets].[${t}]`, c: t }));
const OLAP = { type: 'olap' as const, catalog: 'SteelWheels', cube: 'SteelWheelsSales', level: '[Markets].[Territory]', hierarchy: '[Markets]' };

/** Renders a filter widget with its parameter held in state, like the dashboard does; returns the setParam spy. */
function setup(prompt: Partial<PromptConfig>, initial: ParamValue[] = []) {
  const spy = vi.fn();
  const w = { id: 'f', type: 'prompt', title: 'Territory', showTitle: true, prompt: { parameter: 'territory', control: 'buttons', multi: false, source: OLAP, ...prompt } } as DashboardWidget;
  function Harness() {
    const [params, setParams] = useState<Record<string, ParamValue[]>>({ territory: initial });
    const setParam = (n: string, v: ParamValue[]) => {
      spy(n, v);
      setParams((p) => ({ ...p, [n]: v }));
    };
    return <PromptWidget widget={w} params={params} setParam={setParam} refreshKey={0} spec={{ parameters: [{ name: 'territory', label: 'Territory', type: 'members', defaults: [] }], widgets: [w] }} />;
  }
  render(<QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}><Harness /></QueryClientProvider>);
  return spy;
}
const last = (spy: ReturnType<typeof vi.fn>) => spy.mock.calls.at(-1)?.[1];

beforeEach(() => {
  vi.clearAllMocks();
  io.fetch.mockResolvedValue({ values: TERRITORIES, truncated: false });
});
afterEach(cleanup);

describe('PromptWidget controls', () => {
  it('beside its label (CWBA-849): one row, the search box next to the control, still filtering', async () => {
    const many: ParamValue[] = Array.from({ length: 20 }, (_, i) => ({ u: `[Markets].[T${i}]`, c: `T${i}` }));
    io.fetch.mockResolvedValue({ values: many, truncated: false });
    const spy = setup({ control: 'dropdown', inline: true });
    const select = await screen.findByRole('combobox', { name: 'Territory' });
    const row = select.closest('.items-center') as HTMLElement;
    expect(row.className).not.toContain('flex-col');
    expect(row.querySelector('input[type="search"]')).toBeTruthy();
    fireEvent.change(select, { target: { value: '[Markets].[T3]' } });
    expect(last(spy)).toEqual([many[3]]);
  });

  it('buttons: picks one value, picks it again to clear, and "All" clears', async () => {
    const spy = setup({ control: 'buttons' });
    fireEvent.click(await screen.findByRole('button', { name: 'EMEA' }));
    expect(last(spy)).toEqual([TERRITORIES[1]]);
    fireEvent.click(screen.getByRole('button', { name: 'EMEA' }));
    expect(last(spy)).toEqual([]);
    fireEvent.click(screen.getByRole('button', { name: 'NA' }));
    fireEvent.click(screen.getByRole('button', { name: 'All' }));
    expect(last(spy)).toEqual([]);
  });

  it('checkbox list (multi): adds and removes values', async () => {
    const spy = setup({ control: 'checkbox', multi: true });
    fireEvent.click(await screen.findByRole('checkbox', { name: 'APAC' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Japan' }));
    expect(last(spy)).toEqual([TERRITORIES[0], TERRITORIES[2]]);
    fireEvent.click(screen.getByRole('checkbox', { name: 'APAC' }));
    expect(last(spy)).toEqual([TERRITORIES[2]]);
  });

  it('radio list (single): "All" is checked until a value is picked', async () => {
    const spy = setup({ control: 'radio' });
    expect((await screen.findByRole('radio', { name: 'All' }) as HTMLInputElement).checked).toBe(true);
    fireEvent.click(screen.getByRole('radio', { name: 'NA' }));
    expect(last(spy)).toEqual([TERRITORIES[3]]);
    expect((screen.getByRole('radio', { name: 'All' }) as HTMLInputElement).checked).toBe(false);
  });

  it('drop-down (single): selects by unique name, and "All" clears', async () => {
    const spy = setup({ control: 'dropdown' }, [TERRITORIES[0]]);
    const select = await screen.findByRole('combobox', { name: 'Territory' }) as HTMLSelectElement;
    expect(select.value).toBe('[Markets].[APAC]');
    fireEvent.change(select, { target: { value: '[Markets].[Japan]' } });
    expect(last(spy)).toEqual([TERRITORIES[2]]);
    fireEvent.change(select, { target: { value: '' } });
    expect(last(spy)).toEqual([]);
  });

  it('text: sets the typed text on Enter, and clears when empty', async () => {
    const spy = setup({ control: 'text', source: { type: 'static', values: [] } });
    const box = await screen.findByRole('textbox', { name: 'Territory' });
    fireEvent.change(box, { target: { value: 'Euro+' } });
    fireEvent.submit(box);
    expect(last(spy)).toEqual([{ u: 'Euro+', c: 'Euro+' }]);
    fireEvent.change(box, { target: { value: '' } });
    fireEvent.submit(box);
    expect(last(spy)).toEqual([]);
  });

  it('a long list gets a search box that searches on the server, and says when nothing matches', async () => {
    const many = Array.from({ length: 20 }, (_, i) => ({ u: `[Customers].[C${i}]`, c: `Customer ${i}` }));
    io.fetch.mockImplementation(async (_src: unknown, _n: unknown, needle: string) => ({ values: needle ? [] : many, truncated: false }));
    setup({ control: 'list', multi: true, source: { ...OLAP, level: '[Customers].[Customer]', hierarchy: '[Customers]' } });
    const search = await screen.findByRole('searchbox', { name: 'Search Territory' });
    fireEvent.change(search, { target: { value: 'zzz' } });
    await waitFor(() => expect(io.fetch.mock.calls.some((c) => c[2] === 'zzz')).toBe(true), { timeout: 2000 });
    expect(await screen.findByText(/No values contain “zzz”/)).toBeTruthy();
  });

  it('a date range control sets typed date values', async () => {
    const spy = setup({ control: 'dateRange', source: undefined });
    // CWBA-1463: the locale calendar
    fireEvent.click(await screen.findByRole('button', { name: /^Territory from:/ }));
    fireEvent.change(screen.getByRole('spinbutton', { name: 'Year' }), { target: { value: '2004' } });
    fireEvent.change(screen.getByRole('combobox', { name: 'Month' }), { target: { value: '0' } });
    fireEvent.click(screen.getByRole('button', { name: formatDay('2004-01-01') }));
    expect(last(spy)?.[0]?.u).toBe('d:2004-01-01');
    expect(io.fetch).not.toHaveBeenCalled();
  });

  it('shows a server error, and a hint when the filter isn’t configured', async () => {
    io.fetch.mockRejectedValue(new Error('Cube not found'));
    setup({ control: 'buttons' });
    expect(await screen.findByText(/Cube not found/)).toBeTruthy();
    cleanup();
    render(<QueryClientProvider client={new QueryClient()}><PromptWidget widget={{ id: 'x', type: 'prompt', title: 'X', showTitle: true } as DashboardWidget} params={{}} setParam={vi.fn()} refreshKey={0} /></QueryClientProvider>);
    expect(screen.getByText(/Configure this filter/)).toBeTruthy();
  });
});
