/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { DashboardWidget, WidgetAnnotation } from '@studio/common/lib/types';
import { AnnotationLayer, AnnotationsDialog, newAnnotation } from './Annotations';

/* CWBA-167: annotations drawn over a widget, and edited with fields only. */

vi.mock('@studio/common/components/ui', async (orig) => ({
  ...(await orig<typeof import('@studio/common/components/ui')>()),
  Modal: ({ open, title, children, footer }: { open: boolean; title: string; children: React.ReactNode; footer?: React.ReactNode }) =>
    open ? <div role="dialog" aria-label={title}>{children}{footer}</div> : null,
}));

const marks: WidgetAnnotation[] = [
  { id: '1', kind: 'arrow', x: 0.1, y: 0.2, x2: 0.5, y2: 0.6 },
  { id: '2', kind: 'highlight', x: 0.3, y: 0.3, w: 0.9, h: 0.2, color: '#0072b2' },
  { id: '3', kind: 'callout', x: 0.6, y: 0.1, text: 'Record quarter' },
];

describe('annotations (CWBA-167)', () => {
  it('draws arrows, highlights inside the widget, and notes as text', () => {
    const { container } = render(<AnnotationLayer marks={marks} />);
    const line = container.querySelector('line')!;
    expect([line.getAttribute('x1'), line.getAttribute('y2')]).toEqual(['10%', '60%']);
    // a highlight never runs past the widget's edge
    expect(container.querySelector('rect')!.getAttribute('width')).toBe('70%');
    expect(screen.getByText('Record quarter')).toBeTruthy();
    expect(render(<AnnotationLayer marks={[]} />).container.innerHTML).toBe('');
  });

  it('adds, edits and removes marks with fields', () => {
    const widget = { id: 'w', type: 'text', title: 'Sales', showTitle: true, annotations: [marks[2]] } as DashboardWidget;
    const onChange = vi.fn();
    render(<AnnotationsDialog widget={widget} onClose={() => {}} onChange={onChange} />);
    expect(screen.getByRole('dialog', { name: 'Annotations: Sales' })).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Text'), { target: { value: 'Best month' } });
    expect(onChange).toHaveBeenLastCalledWith([{ ...marks[2], text: 'Best month' }]);
    fireEvent.change(screen.getByLabelText('From left (%)'), { target: { value: '150' } });
    expect(onChange).toHaveBeenLastCalledWith([{ ...marks[2], x: 1 }]);
    fireEvent.click(screen.getByLabelText('Points at something'));
    expect(onChange.mock.lastCall![0][0]).toMatchObject({ x2: expect.any(Number), y2: expect.any(Number) });
    fireEvent.click(screen.getByRole('button', { name: 'Arrow' }));
    expect(onChange.mock.lastCall![0].map((m: WidgetAnnotation) => m.kind)).toEqual(['callout', 'arrow']);
    fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
    expect(onChange).toHaveBeenLastCalledWith([]);
    expect(newAnnotation('highlight', [])).toMatchObject({ kind: 'highlight', w: 0.3, h: 0.4 });
  });
});
