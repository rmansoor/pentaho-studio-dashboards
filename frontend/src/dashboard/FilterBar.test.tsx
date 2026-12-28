/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { dateValue } from './dates';
import { FilterBar } from './FilterBar';

afterEach(cleanup);

const parameters = [{ name: 'territory', label: 'Territory', type: 'members' as const, defaults: [] }];

describe('FilterBar', () => {
  it('is hidden when nothing is filtered', () => {
    const { container } = render(<FilterBar params={{ territory: [] }} parameters={parameters} onClear={vi.fn()} onClearAll={vi.fn()} />);
    expect(container.innerHTML).toBe('');
  });

  it('shows a chip per active parameter with its label (or name) and value text', () => {
    render(<FilterBar params={{ territory: [{ u: 'a', c: 'EMEA' }, { u: 'b', c: 'NA' }], when: [dateValue('2004-01-01'), dateValue('2004-03-31')], empty: [] }} parameters={parameters} onClear={vi.fn()} onClearAll={vi.fn()} />);
    const bar = screen.getByRole('region', { name: 'Active filters' });
    expect(bar.textContent).toContain('Territory: EMEA, NA');
    expect(bar.textContent).toMatch(/when: .+ – .+/);
    expect(bar.textContent).not.toContain('empty');
  });

  it('clears one parameter, or all of them', () => {
    const onClear = vi.fn();
    const onClearAll = vi.fn();
    render(<FilterBar params={{ territory: [{ u: 'a', c: 'EMEA' }] }} parameters={parameters} onClear={onClear} onClearAll={onClearAll} />);
    fireEvent.click(screen.getByRole('button', { name: 'Clear territory' }));
    expect(onClear).toHaveBeenCalledWith('territory');
    fireEvent.click(screen.getByRole('button', { name: 'Clear all' }));
    expect(onClearAll).toHaveBeenCalled();
  });

  it('names the widget a filter came from, and shows it when the chip is clicked (CWBA-145)', () => {
    const onShowSource = vi.fn();
    render(
      <FilterBar
        params={{ territory: [{ u: 'a', c: 'EMEA' }], year: [{ u: 'y', c: '2004' }] }}
        parameters={parameters}
        sourceOf={(k) => (k === 'territory' ? { id: 'w1', title: 'Sales by territory' } : undefined)}
        onShowSource={onShowSource}
        onClear={vi.fn()}
        onClearAll={vi.fn()}
      />,
    );
    const chip = screen.getByRole('button', { name: /Territory: EMEA · from Sales by territory/ });
    fireEvent.click(chip);
    expect(onShowSource).toHaveBeenCalledWith('w1');
    // a filter set from a filter control has no source
    expect(screen.queryByRole('button', { name: /year: 2004/ })).toBeNull();
    expect(screen.getByRole('region', { name: 'Active filters' }).textContent).toContain('year: 2004');
  });
});
