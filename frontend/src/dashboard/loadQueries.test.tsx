/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const api = vi.hoisted(() => ({ getJson: vi.fn(), postJson: vi.fn(), send: vi.fn(), query: vi.fn(), models: vi.fn(), model: vi.fn() }));
vi.mock('@studio/common/lib/api', () => {
  class ApiError extends Error {
    status: number;
    constructor(status: number, message: string) {
      super(message);
      this.status = status;
    }
  }
  return {
    ApiError,
    CONTEXT: '/pentaho',
    pluginApi: () => '/pentaho/plugin/studio-dashboards/api',
    getJson: api.getJson,
    postJson: api.postJson,
    send: api.send,
    metaApi: { query: api.query, models: api.models, model: api.model },
  };
});

// Radix's dialog loads its own copy of React from @studio/common's node_modules under Node, so stand in for the
// Modal frame only (title, body, footer); the fields, buttons and selects inside are the real ones.
vi.mock('@studio/common/components/ui', async (importOriginal) => {
  const ui = await importOriginal<typeof import('@studio/common/components/ui')>();
  const Modal = ({ open, title, children, footer }: { open: boolean; title: string; children: React.ReactNode; footer?: React.ReactNode }) =>
    open ? <div role="dialog" aria-label={title}>{children}{footer}</div> : null;
  return { ...ui, Modal };
});

const { queryId } = await import('./loadQueries');
const { readSourceLoad } = await import('./freshness');
const { LoadQueriesEditor } = await import('./LoadQueriesEditor');
const { SourceLoadDialog } = await import('./SourceLoadDialog');

beforeEach(() => vi.clearAllMocks());
afterEach(cleanup);

const wrap = (ui: React.ReactNode) => <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>;

describe('load-time queries (CWBA-189)', () => {
  it('makes readable, unique ids from names', () => {
    expect(queryId('Nightly ETL', [])).toBe('nightly-etl');
    expect(queryId('Nightly ETL', ['nightly-etl', 'Nightly-ETL-2'])).toBe('nightly-etl-3');
    expect(queryId('***', [])).toBe('query');
  });

  it('a dashboard reads an administrator query’s time by its id, never sending SQL', async () => {
    api.postJson.mockResolvedValue({ loadedAt: '2026-12-02T06:00:00' });
    expect(await readSourceLoad({ kind: 'sql', query: 'etl' })).toBe(new Date(2026, 11, 2, 6).getTime());
    expect(api.postJson).toHaveBeenCalledWith('/pentaho/plugin/studio-dashboards/api/load-queries/etl/run', {}, undefined);
    api.postJson.mockResolvedValue({ loadedAt: null });
    expect(await readSourceLoad({ kind: 'sql', query: 'etl' })).toBeNull();
  });

  it('the editor tests unsaved SQL and saves the list with ids made from the names', async () => {
    api.postJson.mockResolvedValue({ loadedAt: '2026-12-02T06:00:00' });
    api.send.mockResolvedValue(new Response(JSON.stringify({ admin: true, queries: [] }), { status: 200 }));
    const onSaved = vi.fn();
    render(<LoadQueriesEditor queries={[]} onClose={() => {}} onSaved={onSaved} />);
    fireEvent.click(screen.getByText('Add a query'));
    fireEvent.change(screen.getByPlaceholderText('Nightly ETL'), { target: { value: 'Orders load' } });
    fireEvent.change(screen.getByPlaceholderText('SampleData'), { target: { value: 'SampleData' } });
    fireEvent.change(screen.getByPlaceholderText('SELECT MAX(LOAD_TS) FROM ETL_AUDIT'), { target: { value: 'SELECT MAX(ORDERDATE) FROM ORDERFACT' } });
    fireEvent.click(screen.getByText('Test'));
    await waitFor(() => expect(screen.getByRole('status').textContent).toMatch(/^Loaded /));
    expect(api.postJson).toHaveBeenCalledWith('/pentaho/plugin/studio-dashboards/api/load-queries/test', { connection: 'SampleData', sql: 'SELECT MAX(ORDERDATE) FROM ORDERFACT' });
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() => expect(onSaved).toHaveBeenCalled());
    const [method, url, init] = api.send.mock.calls[0];
    expect([method, url]).toEqual(['PUT', '/pentaho/plugin/studio-dashboards/api/load-queries']);
    expect(JSON.parse(init.body)).toEqual({ queries: [{ id: 'orders-load', name: 'Orders load', connection: 'SampleData', sql: 'SELECT MAX(ORDERDATE) FROM ORDERFACT' }] });
  });

  it('the editor shows the server’s reason when saving is refused', async () => {
    api.send.mockResolvedValue(new Response(JSON.stringify({ error: 'Only a SELECT (or WITH ... SELECT) statement can be a load-time query' }), { status: 400 }));
    render(<LoadQueriesEditor queries={[{ id: 'x', name: 'X', connection: 'c', sql: 'delete from t' }]} onClose={() => {}} onSaved={() => {}} />);
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() => expect(screen.getByRole('alert').textContent).toMatch(/Only a SELECT/));
  });

  it('only administrators get “Manage load-time queries”; everyone can pick a saved one', async () => {
    const freshness = { sourceLoad: { kind: 'sql' as const, query: '' } };
    api.getJson.mockResolvedValue({ admin: false, queries: [{ id: 'etl', name: 'Nightly ETL', connection: 'SampleData' }] });
    const { unmount } = render(wrap(<SourceLoadDialog open onClose={() => {}} freshness={freshness} onSave={() => {}} />));
    await waitFor(() => expect(screen.getByText('Nightly ETL (SampleData)')).toBeTruthy());
    expect(screen.queryByText('Manage load-time queries…')).toBeNull();
    unmount();

    api.getJson.mockResolvedValue({ admin: true, queries: [] });
    render(wrap(<SourceLoadDialog open onClose={() => {}} freshness={freshness} onSave={() => {}} />));
    await waitFor(() => expect(screen.getByText('Manage load-time queries…')).toBeTruthy());
  });
});
