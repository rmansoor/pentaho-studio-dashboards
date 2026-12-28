/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-168, in the browser with a pretend server: a monthly chart gets a forecast, a target from a number parameter
 * and an event, set in the widget's "Forecast, targets and events…" dialog; they are saved with the dashboard and the
 * chart draws them in view mode without errors.
 */
const PATH = '/home/admin/Extras.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const chart = {
  version: 1, kind: 'modelChart', title: 'Sales by month', source: { domain: 'orders.xmi', model: 'M', modelName: 'Orders' },
  dimensions: [{ column: 'MONTH', category: 'c1', caption: 'Month', dataType: 'STRING' }],
  measures: [{ column: 'AMOUNT', category: 'c1', caption: 'Amount', dataType: 'NUMERIC', agg: 'SUM' }],
  filters: [], limit: 1000, view: 'line', encoding: { x: 'MONTH' }, options: { legend: 'bottom', dataLabels: false, palette: 'studio' },
};
const dashboard = {
  version: 2, kind: 'dashboard', title: 'Extras', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'sales', x: 0, y: 0, w: 8, h: 8 }] } }],
  widgets: [{ id: 'sales', type: 'analysis', title: 'Sales by month', showTitle: true, query: { kind: 'chart', spec: chart } }],
  parameters: [{ name: 'Goal', label: 'Sales goal', type: 'number', defaults: [{ u: '30', c: '30' }] }],
};
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const months = ['2026-01', '2026-02', '2026-03', '2026-04', '2026-05', '2026-06'];
const cells = { columns: [[m('m:AMOUNT:SUM', 'Amount')]], rows: months.map((x) => [m(`MONTH=${x}`, x)]), cells: months.map((_, i) => [[10 + 3 * i, String(10 + 3 * i)]]) };

test('a forecast, a target from a parameter and an event are set, saved and drawn', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('console', (msg) => msg.type() === 'error' && !/404|Failed to load resource/.test(msg.text()) && errors.push(msg.text()));
  const server = await mockServer(page);
  const saved: string[] = [JSON.stringify(dashboard)];
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: saved.at(-1)!, contentType: 'text/plain' })),
    on('PUT', FILE_API, (route) => {
      saved.push(route.request().postData()!);
      return route.fulfill({ body: '' });
    }),
    on('POST', '/pentaho/plugin/studio-dashboards/api/builder/model-chart', (route) => json(route, cells)),
  );
  await page.goto(dashboardUrl(PATH, 'edit'));
  await expect(page.locator('[data-widget-id="sales"] canvas').first()).toBeVisible();

  await page.getByRole('button', { name: /Sales by month/ }).filter({ has: page.locator('svg') }).last().click();
  await page.getByRole('menuitem', { name: 'Forecast, targets and events…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Chart extras: Sales by month' });
  await dialog.getByLabel('Periods to forecast (0 = none)').fill('3');
  await dialog.getByRole('button', { name: 'Add a line' }).click();
  await dialog.getByLabel('Value from').selectOption('Goal');
  await dialog.getByRole('button', { name: 'Add an event' }).click();
  await dialog.getByLabel('Period', { exact: true }).fill('2026-03');
  await dialog.getByLabel('What happened').fill('Price change');
  await dialog.getByRole('button', { name: 'Done' }).click();

  await page.getByRole('button', { name: /^Save \(/ }).click();
  await expect.poll(() => saved.length).toBe(2);
  const spec = JSON.parse(saved[1]);
  expect(spec.widgets[0].chartExtras).toMatchObject({ forecast: { periods: 3 }, references: [{ label: 'Target', parameter: 'Goal' }] });
  expect(spec.events).toMatchObject([{ at: '2026-03', label: 'Price change' }]);

  await page.goto(dashboardUrl(PATH, 'view'));
  await expect(page.locator('[data-widget-id="sales"] canvas').first()).toBeVisible();
  expect(errors).toEqual([]);
});
