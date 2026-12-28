/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { UsageBody } from './MetricsDialog';

/* CWBA-803: where a metric is used, as the reader may see it. */

afterEach(cleanup);

describe('metric usage (CWBA-803)', () => {
  it('lists the dashboards the reader can open as view links', () => {
    render(<UsageBody u={{ metric: 'm-1', asOf: Date.UTC(2026, 11, 23, 10), count: 2, dashboards: [{ path: '/public/Sales/a.xboard', title: 'Sales <b>A</b>' }, { path: '/home/suzy/c.xboard', title: 'Mine' }] }} />);
    expect(screen.getByText('Used in 2 dashboards')).toBeTruthy();
    const link = screen.getByRole('link', { name: /Sales <b>A<\/b>/ });
    expect(link.getAttribute('href')).toContain(':public:Sales:a.xboard/xboard.view');
    expect(link.getAttribute('target')).toBe('_blank');
    expect(screen.queryByText(/you can’t open/)).toBeNull();
    expect(screen.getByText(/^As of /)).toBeTruthy();
  });

  it('gives certifiers a count of the rest, and says when the list or index is short', () => {
    render(<UsageBody u={{ metric: 'm-1', asOf: 1, count: 250, dashboards: [{ path: '/public/a.xboard', title: 'A' }], more: 3, unchecked: 1, partial: true }} />);
    expect(screen.getByText('Used in 250 dashboards')).toBeTruthy();
    expect(screen.getByText('Showing the first 1.')).toBeTruthy();
    expect(screen.getByText('…and 3 more you can’t open')).toBeTruthy();
    expect(screen.getByText('1 more wasn’t checked')).toBeTruthy();
    expect(screen.getByText(/the last scan stopped/)).toBeTruthy();
  });

  it('lists saved analyses as a second group under the same rules (CWBA-814)', () => {
    render(<UsageBody u={{ metric: 'm-1', asOf: 1, count: 0, dashboards: [], analysisCount: 1, analyses: [{ path: '/public/Avg.xview', title: 'Average' }], more: 0, analysisMore: 2 }} />);
    expect(screen.getByText('Not used in any dashboard you can open.')).toBeTruthy();
    expect(screen.getByText('Used in 1 saved analysis')).toBeTruthy();
    expect(screen.getByRole('link', { name: /Average/ }).getAttribute('href')).toContain(':public:Avg.xview/xview.view');
    expect(screen.getByText('…and 2 more you can’t open')).toBeTruthy();
    cleanup();
    render(<UsageBody u={{ metric: 'm-1', asOf: 1, count: 1, dashboards: [{ path: '/public/a.xboard', title: 'A' }], analysisCount: 0, analyses: [] }} />);
    expect(screen.queryByText(/saved analys/)).toBeNull();
  });

  it('says so when nothing the reader can open uses it, or while counting', () => {
    render(<UsageBody u={{ metric: 'm-1', asOf: 1, count: 0, dashboards: [] }} />);
    expect(screen.getByText('Not used in any dashboard you can open.')).toBeTruthy();
    cleanup();
    render(<UsageBody u={{ metric: 'm-1', indexing: true }} />);
    expect(screen.getByText(/Counting the dashboards/)).toBeTruthy();
  });
});
