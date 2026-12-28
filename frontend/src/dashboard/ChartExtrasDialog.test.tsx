/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { ChartExtrasDialog } from './ChartExtrasDialog';

/* CWBA-168: forecast, targets and events edited with fields. */

vi.mock('@studio/common/components/ui', async (orig) => ({
  ...(await orig<typeof import('@studio/common/components/ui')>()),
  Modal: ({ open, title, children, footer }: { open: boolean; title: string; children: React.ReactNode; footer?: React.ReactNode }) =>
    open ? <div role="dialog" aria-label={title}>{children}{footer}</div> : null,
}));

const spec = {
  parameters: [
    { name: 'Goal', label: 'Sales goal', type: 'number' },
    { name: 'Region', label: 'Region', type: 'members' },
  ],
} as unknown as DashboardSpec;

describe('chart extras dialog (CWBA-168)', () => {
  afterEach(cleanup);
  it('sets a forecast and a target from a number parameter', () => {
    const widget = { id: 'w', type: 'analysis', title: 'Sales', showTitle: true } as DashboardWidget;
    const onChange = vi.fn();
    const { rerender } = render(<ChartExtrasDialog widget={widget} spec={spec} onClose={() => {}} onChange={onChange} onEvents={() => {}} />);
    fireEvent.change(screen.getByLabelText('Periods to forecast (0 = none)'), { target: { value: '6' } });
    expect(onChange).toHaveBeenLastCalledWith({ forecast: { periods: 6 } });
    // back to 0: nothing left
    rerender(<ChartExtrasDialog widget={{ ...widget, chartExtras: { forecast: { periods: 6 } } }} spec={spec} onClose={() => {}} onChange={onChange} onEvents={() => {}} />);
    fireEvent.change(screen.getByLabelText('Periods to forecast (0 = none)'), { target: { value: '0' } });
    expect(onChange).toHaveBeenLastCalledWith(undefined);

    fireEvent.click(screen.getByRole('button', { name: 'Add a line' }));
    const ref = onChange.mock.lastCall![0].references[0];
    expect(ref).toMatchObject({ label: 'Target', value: 0 });
    rerender(<ChartExtrasDialog widget={{ ...widget, chartExtras: { references: [ref] } }} spec={spec} onClose={() => {}} onChange={onChange} onEvents={() => {}} />);
    // only number parameters are offered
    const from = screen.getByLabelText('Value from') as HTMLSelectElement;
    expect([...from.options].map((o) => o.text)).toEqual(['A fixed number', 'Sales goal']);
    fireEvent.change(from, { target: { value: 'Goal' } });
    expect(onChange.mock.lastCall![0].references[0]).toMatchObject({ parameter: 'Goal', value: undefined });
  });

  it('adds dashboard events and hides them on one chart', () => {
    const widget = { id: 'w', type: 'analysis', title: 'Sales', showTitle: true } as DashboardWidget;
    const onEvents = vi.fn();
    const onChange = vi.fn();
    render(<ChartExtrasDialog widget={widget} spec={{ ...spec, events: [{ id: 'e1', at: '2026-03', label: 'Price change' }] }} onClose={() => {}} onChange={onChange} onEvents={onEvents} />);
    fireEvent.change(screen.getByLabelText('What happened'), { target: { value: 'Campaign launch' } });
    expect(onEvents).toHaveBeenLastCalledWith([{ id: 'e1', at: '2026-03', label: 'Campaign launch' }]);
    fireEvent.click(screen.getByRole('button', { name: 'Remove event 1' }));
    expect(onEvents).toHaveBeenLastCalledWith(undefined);
    fireEvent.click(screen.getByLabelText('Show the events on this chart'));
    expect(onChange).toHaveBeenLastCalledWith({ events: false });
  });
});
