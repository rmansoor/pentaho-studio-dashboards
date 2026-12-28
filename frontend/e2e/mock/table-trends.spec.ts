/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-793, in the browser with a pretend server: a table of sales by region across months gets a trend column and
 * blue data bars from the widget's "Trend and data bars…" dialog; they are saved, and shown in view mode.
 */
const PATH = '/home/admin/Trends.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const chart = {
  version: 1, kind: 'modelChart', title: 'Sales', source: { domain: 'orders.xmi', model: 'M', modelName: 'Orders' },
  dimensions: [
    { column: 'REGION', category: 'c1', caption: 'Region', dataType: 'STRING' },
    { column: 'MONTH', category: 'c1', caption: 'Month', dataType: 'STRING' },
  ],
  measures: [{ column: 'AMOUNT', category: 'c1', caption: 'Amount', dataType: 'NUMERIC', agg: 'SUM' }],
  filters: [], limit: 1000, view: 'table', encoding: { x: 'REGION', color: 'MONTH' }, options: { legend: 'bottom', dataLabels: false, palette: 'studio' },
};
const dashboard = {
  version: 2, kind: 'dashboard', title: 'Trends', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'sales', x: 0, y: 0, w: 10, h: 8 }] } }],
  widgets: [{ id: 'sales', type: 'analysis', title: 'Sales by region', showTitle: true, query: { kind: 'chart', spec: chart } }],
  parameters: [],
};
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const regions = ['EMEA', 'NA'];
const months = ['Jan', 'Feb', 'Mar', 'Apr'];
// the server's answer: every dimension on the rows
const cells = {
  columns: [[m('m:AMOUNT:SUM', 'Amount')]],
  rows: regions.flatMap((r) => months.map((mo) => [m(`REGION=${r}`, r), m(`MONTH=${mo}`, mo)])),
  cells: regions.flatMap((_, ri) => months.map((__, mi) => [[10 + mi * (ri ? -2 : 3), String(10 + mi * (ri ? -2 : 3))]])),
};

test('a table gets a trend column and data bars, saved and shown', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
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
  const table = page.locator('[data-widget-id="sales"] table.pivot');
  await expect(table).toBeVisible();
  await expect(table.locator('[data-trend-head]')).toHaveCount(0);

  await page.getByRole('button', { name: 'Sales by region menu' }).click();
  await page.getByRole('menuitem', { name: 'Trend and data bars…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Table: Sales by region' });
  await dialog.getByLabel('Trend column').selectOption('line');
  await dialog.getByLabel('Data bars').selectOption('bar-blue');
  await dialog.getByRole('button', { name: 'Done' }).click();
  await expect(table.locator('td[data-trend] svg')).toHaveCount(regions.length);

  await page.getByRole('button', { name: /^Save \(/ }).click();
  await expect.poll(() => saved.length).toBe(2);
  expect(JSON.parse(saved[1]).widgets[0].tableExtras).toEqual({ trend: 'line', bars: 'bar-blue' });

  await page.goto(dashboardUrl(PATH, 'view'));
  await expect(table.locator('td[data-trend] svg')).toHaveCount(regions.length);
  // a data bar behind the numbers
  await expect(table.locator('td.num span.absolute').first()).toBeVisible();
  const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa', 'wcag22aa']).analyze();
  expect(violations.filter((v) => v.impact === 'serious' || v.impact === 'critical').map((v) => v.id)).toEqual([]);
  expect(errors).toEqual([]);
});
