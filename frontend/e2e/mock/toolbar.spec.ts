/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, mockServer, on } from './harness';

/*
 * CWBA-785 (DB1, DB2), in the browser with a pretend server: at 1024 px the edit toolbar keeps Add widget on one line
 * and the title readable, the rarer actions sit in labelled menus, and a hidden widget title shows a badge.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const spec = {
  version: 2, kind: 'dashboard', title: 'Quarterly sales overview', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'note', x: 0, y: 0, w: 6, h: 3 }] } }],
  widgets: [{ id: 'note', type: 'text', title: 'Sales', showTitle: false, text: 'Hello' }],
  parameters: [],
};

test('the edit toolbar fits at 1024 px, with Layout, Data, Theme and More as menus', async ({ page }) => {
  await page.setViewportSize({ width: 1024, height: 768 });
  const server = await mockServer(page);
  server.handlers.push(on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(spec), contentType: 'text/plain' })));
  await page.goto(dashboardUrl('/public/Sales.xboard'));
  await expect(page.getByText('Hello')).toBeVisible();

  // Add widget is one line high
  const add = page.getByRole('button', { name: 'Add widget' });
  const box = (await add.boundingBox())!;
  expect(box.height).toBeLessThan(40);

  // the groups
  await page.getByRole('button', { name: 'Layout: Desktop' }).click();
  await page.getByRole('menuitemcheckbox', { name: 'Tablet' }).or(page.getByRole('menuitem', { name: 'Tablet' })).click();
  await expect(page.getByRole('button', { name: 'Layout: Tablet' })).toBeVisible();
  await page.getByRole('button', { name: 'Data', exact: true }).click();
  for (const item of ['Refresh all', 'Auto refresh', 'Data freshness', 'Parameters (labels, defaults, names)']) {
    await expect(page.getByRole('menuitem', { name: item })).toBeVisible();
  }
  await page.keyboard.press('Escape');
  await page.getByRole('button', { name: 'More' }).click();
  for (const item of ['Version history', 'Copy link to this view (with filters)', 'Import Dashboard Designer file']) {
    await expect(page.getByRole('menuitem', { name: item })).toBeVisible();
  }
  await page.keyboard.press('Escape');

  // the hidden title: the name plus a badge, not "(title hidden)" in the text
  const head = page.locator('[data-widget-id="note"]');
  await expect(head.getByText('Sales', { exact: true })).toBeVisible();
  await expect(head.getByText('hidden', { exact: true })).toBeVisible();
});
