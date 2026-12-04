import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';

const drillThrough = vi.fn();
vi.mock('@studio/common/lib/api', async (orig) => ({ ...(await orig<object>()), olapApi: { drillThrough: (...a: unknown[]) => drillThrough(...a) } }));
const { DetailDrawer } = await import('./DetailDrawer');

afterEach(() => {
  cleanup();
  drillThrough.mockReset();
});

const show = (fields?: string[]) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DetailDrawer source={{ kind: 'olap', catalog: 'SteelWheels', mdx: 'SELECT', fields }} title="Sales · EMEA · 2004" onClose={vi.fn()} />
    </QueryClientProvider>,
  );

describe('DetailDrawer (CWBA-146)', () => {
  it('lists the rows with the columns asked for', async () => {
    drillThrough.mockResolvedValue({ columns: ['Country', 'Customer', 'Sales'], rows: [['France', 'Atelier', 3757.26]], truncated: true });
    show(['[Markets].[Country]']);
    expect(await screen.findByText('Atelier')).toBeTruthy();
    expect(drillThrough).toHaveBeenCalledWith('SteelWheels', 'SELECT', 500, ['[Markets].[Country]']);
    expect(screen.getByRole('dialog', { name: 'Details' }).textContent).toContain('1 row (the first 500)');
    expect(screen.getByText('Sales · EMEA · 2004')).toBeTruthy();
    expect(screen.getByRole('button', { name: /Download CSV/ })).toBeTruthy();
  });

  it('falls back to the default columns when the cube cannot return the ones asked for, and says so', async () => {
    drillThrough.mockRejectedValueOnce(new Error('bad RETURN')).mockResolvedValueOnce({ columns: ['Territory', 'Sales'], rows: [['EMEA', 1]], truncated: false });
    show(['[Markets].[Nowhere]']);
    expect(await screen.findByText('EMEA')).toBeTruthy();
    expect(drillThrough).toHaveBeenLastCalledWith('SteelWheels', 'SELECT', 500);
    expect(screen.getByRole('dialog', { name: 'Details' }).textContent).toContain('only the levels this value is split by');
  });
});
