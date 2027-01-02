/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { TimeBar } from './TimeBar';
import { toDateValue } from './time';
import { formatDay } from '@studio/common/components/DateInput';

/** CWBA-1463: picks a day in the locale calendar of the date field labelled `label`. */
function pickDate(label: string, iso: string) {
  fireEvent.click(screen.getByRole('button', { name: new RegExp(`^${label}:`) }));
  const [y, m] = iso.split('-').map(Number);
  fireEvent.change(screen.getByRole('spinbutton', { name: 'Year' }), { target: { value: String(y) } });
  fireEvent.change(screen.getByRole('combobox', { name: 'Month' }), { target: { value: String(m! - 1) } });
  fireEvent.click(screen.getByRole('button', { name: formatDay(iso) }));
}

afterEach(cleanup);
const time = { parameter: 'period', compare: 'yearAgo' as const, asOf: '2005-05-31' };

describe('TimeBar (CWBA-147)', () => {
  it('shows the period, the comparison and the dates both cover', () => {
    render(<TimeBar time={time} value={[toDateValue('quarter')]} onValue={vi.fn()} onCompare={vi.fn()} />);
    expect((screen.getByRole('combobox', { name: 'Period' }) as HTMLSelectElement).value).toBe('qtd');
    expect((screen.getByRole('combobox', { name: 'Compare with' }) as HTMLSelectElement).value).toBe('yearAgo');
    const text = screen.getByRole('region', { name: 'Dashboard period' }).textContent!;
    expect(text).toMatch(/Apr.*2005.*same period last year.*Apr.*2004/);
    expect(text).toMatch(/as of .*2005/);
    expect(screen.queryByRole('button', { name: /Remove period/ })).toBeNull();
  });

  it('switches period and comparison, and offers a custom range', () => {
    const onValue = vi.fn();
    const onCompare = vi.fn();
    const { rerender } = render(<TimeBar time={time} value={[]} onValue={onValue} onCompare={onCompare} />);
    fireEvent.change(screen.getByRole('combobox', { name: 'Period' }), { target: { value: 'ytd' } });
    expect(onValue).toHaveBeenLastCalledWith([toDateValue('year')]);
    fireEvent.change(screen.getByRole('combobox', { name: 'Compare with' }), { target: { value: 'none' } });
    expect(onCompare).toHaveBeenLastCalledWith(undefined);
    fireEvent.change(screen.getByRole('combobox', { name: 'Period' }), { target: { value: 'custom' } });
    expect(onValue.mock.lastCall![0].map((v: { u: string }) => v.u)).toEqual(['d:2005-04-01', 'd:2005-05-31']);
    rerender(<TimeBar time={time} value={onValue.mock.lastCall![0]} onValue={onValue} onCompare={onCompare} />);
    expect(screen.getByRole('button', { name: /^Period from:/ }).getAttribute('aria-label')).toBe(`Period from: ${formatDay('2005-04-01')}`);
    pickDate('Period to', '2005-05-15');
    expect(onValue.mock.lastCall![0].map((v: { u: string }) => v.u)).toEqual(['d:2005-04-01', 'd:2005-05-15']);
  });

  it('lets editors set the as-of date and remove the period', () => {
    const onAsOf = vi.fn();
    const onRemove = vi.fn();
    render(<TimeBar time={{ parameter: 'period' }} value={[]} onValue={vi.fn()} onCompare={vi.fn()} edit onAsOf={onAsOf} onRemove={onRemove} />);
    expect(screen.getByRole('region', { name: 'Dashboard period' }).textContent).toContain('(today)');
    pickDate('Periods count back from', '2004-12-31');
    expect(onAsOf).toHaveBeenCalledWith('2004-12-31');
    fireEvent.click(screen.getByRole('button', { name: /Remove period/ }));
    expect(onRemove).toHaveBeenCalled();
  });
});
