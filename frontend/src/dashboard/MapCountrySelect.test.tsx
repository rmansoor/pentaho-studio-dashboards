/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MapCountrySelect } from './MapCountrySelect';

/* CWBA-794: the country of a region map, from the countries there are regions for. */

describe('map country select (CWBA-794)', () => {
  afterEach(cleanup);
  it('lists the countries by name and picks one by ISO code', () => {
    const onChange = vi.fn();
    render(<MapCountrySelect value="DE" onChange={onChange} />);
    const select = screen.getByLabelText('Country') as HTMLSelectElement;
    expect(select.value).toBe('DE');
    expect(select.options.length).toBeGreaterThan(200);
    expect([...select.options].find((o) => o.value === 'DE')!.text).toBe('Germany');
    fireEvent.change(select, { target: { value: 'FR' } });
    expect(onChange).toHaveBeenLastCalledWith('FR');
    fireEvent.change(select, { target: { value: '' } });
    expect(onChange).toHaveBeenLastCalledWith(undefined);
  });
});
