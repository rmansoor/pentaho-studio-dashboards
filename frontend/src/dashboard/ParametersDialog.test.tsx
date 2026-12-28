/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DashboardSpec } from '@studio/common/lib/types';
import { TERRITORY, dashboard, widget } from './testFixtures';

// Radix's dialog loads its own React copy under the test runner; a plain stand-in suffices here
vi.mock('@studio/common/components/ui', async (orig) => {
  const real = await orig<Record<string, unknown>>();
  return {
    ...real,
    Modal: ({ open, children, footer }: { open: boolean; children: React.ReactNode; footer: React.ReactNode }) => (open ? <div role="dialog">{children}{footer}</div> : null),
  };
});
// the picker reads the widgets' sources over the network; a stand-in that picks Territory and reuses or adds
vi.mock('./FilterPicker', () => ({
  FilterPicker: ({ onAdd }: { onAdd: (c: unknown, binds: unknown[], reuse?: string) => void }) => (
    <div>
      <button onClick={() => onAdd({ caption: 'Country', control: 'dropdown', multi: true, source: { type: 'static', values: [] }, target: { kind: 'olapLevel', level: '[Markets].[Country]', hierarchy: '[Markets]', caption: 'Markets › Country' } }, [])}>pick a new one</button>
      <button onClick={() => onAdd({}, [{ widgetId: 'a', target: { kind: 'olapLevel', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Markets › Territory' } }], 'territory')}>reuse territory</button>
    </div>
  ),
}));
const { ParametersDialog } = await import('./ParametersDialog');

afterEach(cleanup);

const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA' };
const spec: DashboardSpec = dashboard(
  [
    widget({ id: 'f', type: 'prompt', title: 'Territory', prompt: { parameter: 'territory', control: 'dropdown', multi: false, source: { type: 'static', values: [] } } }),
    widget({ id: 'a', type: 'analysis', title: 'Sales', bindings: [{ parameter: 'territory', target: TERRITORY }] }),
  ],
  [
    { name: 'territory', label: 'territory', type: 'members', defaults: [] },
    { name: 'leftover', label: 'leftover', type: 'members', defaults: [] },
  ],
);

function show() {
  const onApply = vi.fn();
  render(<ParametersDialog open onClose={vi.fn()} spec={spec} params={{ territory: [EMEA] }} onApply={onApply} />);
  return onApply;
}
const row = (name: string) => document.querySelector(`[data-param="${name}"]`) as HTMLElement;

describe('ParametersDialog (CWBA-198)', () => {
  it('lists parameters with their use, and applies a label, a default and a rename together', () => {
    const onApply = show();
    expect(within(row('territory')).getByText(/set by “Territory”; filters “Sales”/)).toBeTruthy();
    expect(within(row('leftover')).getByText('Not used')).toBeTruthy();
    expect(within(row('territory')).getByRole('button', { name: 'territory is in use' })).toHaveProperty('disabled', true);

    const label = screen.getByLabelText('Label for territory');
    fireEvent.change(label, { target: { value: '  Sales  territory ' } });
    fireEvent.blur(label);
    fireEvent.click(within(row('territory')).getByRole('button', { name: /Use current value \(EMEA\)/ }));
    expect(within(row('territory')).getByText('EMEA', { selector: '[data-default]' })).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Rename territory' }));
    const name = screen.getByLabelText('New name for territory');
    fireEvent.change(name, { target: { value: 'leftover' } });
    expect(screen.getByRole('alert').textContent).toMatch(/Another parameter/);
    fireEvent.change(name, { target: { value: 'region' } });
    fireEvent.keyDown(name, { key: 'Enter' });

    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    const [next, renamed] = onApply.mock.calls[0];
    expect(renamed).toEqual({ territory: 'region' });
    expect(next.parameters[0]).toMatchObject({ name: 'region', label: 'Sales territory', defaults: [EMEA] });
    expect(next.widgets.map((w: { prompt?: { parameter: string }; bindings?: { parameter: string }[] }) => w.prompt?.parameter ?? w.bindings?.[0].parameter)).toEqual(['region', 'region']);
  });

  it('removes unused parameters and adds new ones', () => {
    const onApply = show();
    fireEvent.click(screen.getByRole('button', { name: /Remove 1 unused/ }));
    expect(row('leftover')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Empty parameter/ }));
    fireEvent.change(screen.getByLabelText('New parameter name'), { target: { value: 'channel' } });
    fireEvent.keyDown(screen.getByLabelText('New parameter name'), { key: 'Enter' });
    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    expect(onApply.mock.calls[0][0].parameters.map((p: { name: string }) => p.name)).toEqual(['territory', 'channel']);
    expect(onApply.mock.calls[0][1]).toEqual({});
  });

  it('sets when filters apply (CWBA-199)', () => {
    const onApply = show();
    const select = screen.getByRole('combobox');
    expect((select as HTMLSelectElement).value).toBe('auto');
    fireEvent.change(select, { target: { value: 'button' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    expect(onApply.mock.calls[0][0].applyFilters).toBe('button');
    cleanup();
    const again = vi.fn();
    render(<ParametersDialog open onClose={vi.fn()} spec={{ ...spec, applyFilters: 'button' }} params={{}} onApply={again} />);
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'auto' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    expect('applyFilters' in again.mock.calls[0][0]).toBe(false);
  });

  it('shows one way out while choosing a filter, and reuses an existing one (CWBA-204)', () => {
    const onApply = show();
    fireEvent.click(screen.getByRole('button', { name: /Add a filter for/ }));
    expect(screen.queryByRole('button', { name: 'Apply' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Back to parameters' }));
    expect(screen.getByRole('button', { name: 'Apply' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /Add a filter for/ }));
    fireEvent.click(screen.getByRole('button', { name: 'reuse territory' }));
    fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
    const next = onApply.mock.calls[0][0];
    expect(next.parameters.map((p: { name: string }) => p.name)).toEqual(['territory', 'leftover']);
    expect(next.widgets.filter((w: { type: string }) => w.type === 'prompt')).toHaveLength(1);
  });
});
