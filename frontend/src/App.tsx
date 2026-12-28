/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { lazy, Suspense } from 'react';
import { HelixBar } from '@studio/common/components/HelixBar';
import { Spinner, Toaster } from '@studio/common/components/ui';
import { parseRoute } from '@studio/common/lib/route';
import { dashboardTexts as t } from './i18n/dashboard';

const DashboardApp = lazy(() => import('./dashboard/DashboardApp').then((m) => ({ default: m.DashboardApp })));

/** Studio Dashboards: every perspective (dashboards.new, xboard.view, xboard.edit) serves this app. */
export function App() {
  const route = parseRoute();
  return (
    <div className="flex h-full flex-col bg-canvas text-ink">
      <HelixBar />
      <Suspense fallback={<div className="flex h-full items-center justify-center"><Spinner label={t('app.loading')} /></div>}>
        <DashboardApp path={route.kind === 'dashboard' ? route.path : null} mode={route.mode} />
      </Suspense>
      <Toaster />
    </div>
  );
}
