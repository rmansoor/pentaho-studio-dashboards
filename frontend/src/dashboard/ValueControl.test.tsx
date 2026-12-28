/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DashboardWidget, ParamValue } from '@studio/common/lib/types';
import { ValueControl } from './ValueControl';

const prompt: NonNullable<DashboardWidget['prompt']> = { parameter: 'price', control: 'scenario', multi: false, source: { type: 'static', values: [] }, range: { min: -20, max: 20, step: 1 } };
const DEFAULT: ParamValue[] = [{ u: 'n:5', c: '+5' }];
afterEach(cleanup);

describe('what-if slider (CWBA-148)', () => {
  it('shows the default, sets one signed number, and goes back to the default', () => {
    const onChange = vi.fn();
    const { rerender } = render(<ValueControl prompt={prompt} value={[]} onChange={onChange} label="Price change %" fallback={DEFAULT} />);
    expect(screen.getByRole('status').textContent).toBe('+5');
    expect(screen.queryByRole('button')).toBeNull();
    fireEvent.change(screen.getByRole('slider', { name: 'Price change %' }), { target: { value: '-3' } });
    expect(onChange).toHaveBeenLastCalledWith([{ u: 'n:-3', c: '-3' }]);
    rerender(<ValueControl prompt={prompt} value={[{ u: 'n:-3', c: '-3' }]} onChange={onChange} label="Price change %" fallback={DEFAULT} />);
    fireEvent.click(screen.getByRole('button', { name: 'Back to +5' }));
    expect(onChange).toHaveBeenLastCalledWith([]);
  });

  it('keeps a value outside the bounds on the slider', () => {
    render(<ValueControl prompt={prompt} value={[{ u: 'n:90', c: '90' }]} onChange={vi.fn()} label="Price change %" />);
    expect(screen.getByRole('status').textContent).toBe('+20');
  });
});
