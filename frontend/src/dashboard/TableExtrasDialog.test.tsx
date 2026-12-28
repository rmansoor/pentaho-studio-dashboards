/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { DashboardWidget } from '@studio/common/lib/types';
import { TableExtrasDialog } from './TableExtrasDialog';

/* CWBA-793: a table widget's trend column and data bars. */

vi.mock('@studio/common/components/ui', async (orig) => ({
  ...(await orig<typeof import('@studio/common/components/ui')>()),
  Modal: ({ open, title, children, footer }: { open: boolean; title: string; children: React.ReactNode; footer?: React.ReactNode }) =>
    open ? <div role="dialog" aria-label={title}>{children}{footer}</div> : null,
}));

describe('table extras dialog (CWBA-793)', () => {
  afterEach(cleanup);
  it('sets and clears the trend column and the data bars', () => {
    const onChange = vi.fn();
    const widget = { id: 'w', type: 'analysis', title: 'Sales', showTitle: true, tableExtras: { trend: 'line' } } as DashboardWidget;
    render(<TableExtrasDialog widget={widget} onClose={() => {}} onChange={onChange} />);
    expect(screen.getByRole('dialog', { name: 'Table: Sales' })).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Data bars'), { target: { value: 'bar-blue' } });
    expect(onChange).toHaveBeenLastCalledWith({ trend: 'line', bars: 'bar-blue' });
    fireEvent.change(screen.getByLabelText('Trend column'), { target: { value: '' } });
    expect(onChange).toHaveBeenLastCalledWith(undefined);
  });
});
