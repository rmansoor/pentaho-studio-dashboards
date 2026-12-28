/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test, type Page } from '@playwright/test';
import { dashboardUrl, json, mockServer, on, type MockServer } from './harness';

/*
 * CWBA-160 in the browser with a pretend server: two dashboards use one certified "Average price" metric and both run
 * its new definition after it changes; a metric that's gone shows "not available" and runs nothing; certifying names
 * the version the certifier saw.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const METRICS_API = '/pentaho/plugin/studio-dashboards/api/metrics';
const CHART_API = '/pentaho/plugin/studio-dashboards/api/builder/chart';
const CUBE_API = '/pentaho/plugin/analytics-studio/api/olap/cube';

const META = {
  catalog: 'SteelWheels', cube: 'SteelWheelsSales', caption: 'SteelWheelsSales',
  measures: [
    { uniqueName: '[Measures].[Sales]', name: 'Sales', caption: 'Sales', aggregator: 'sum', calculated: false },
    { uniqueName: '[Measures].[Quantity]', name: 'Quantity', caption: 'Quantity', aggregator: 'sum', calculated: false },
  ],
  dimensions: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', type: 'OTHER', hierarchies: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', hasAll: true, levels: [
    { uniqueName: '[Markets].[(All)]', name: '(All)', caption: '(All)', depth: 0, levelType: 'Regular', cardinality: 1 },
    { uniqueName: '[Markets].[Territory]', name: 'Territory', caption: 'Territory', depth: 1, levelType: 'Regular', cardinality: 4 },
  ] }] }],
};
const spec = {
  version: 1, kind: 'analysis', title: 'Average price', catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' }], columns: [],
  // only the metric's id is saved
  measures: [{ id: 'a', kind: 'calc', metric: 'm-avg', caption: 'Average price' }],
  filters: [], view: 'table', options: { showEmpty: false, grandTotalRows: false, grandTotalCols: false },
};
const board = (title: string) => ({
  version: 2, kind: 'dashboard', title, rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'w', x: 0, y: 0, w: 8, h: 8 }] } }],
  widgets: [{ id: 'w', type: 'analysis', title: 'Average price by territory', showTitle: true, query: { kind: 'analysis', spec } }],
  parameters: [],
});
const metric = (formula: string, version: number, state: 'certified' | 'draft' = 'certified') => ({
  id: 'm-avg', name: 'Average price', catalog: 'SteelWheels', cube: 'SteelWheelsSales', formula, description: 'Sales per unit',
  owner: 'suzy', state, certification: state === 'certified' ? { by: 'admin', at: '2026-12-23T10:00:00Z' } : null,
  version, updatedAt: '2026-12-23T10:00:00Z', updatedBy: 'admin', canEdit: true, canDelete: true,
});
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const cells = { columns: [[m('[Measures].[Average price]', 'Average price')]], rows: [[m('[Markets].[EMEA]', 'EMEA')], [m('[Markets].[NA]', 'NA')]], cells: [[[95.5, '95.50']], [[101.2, '101.20']]] };

interface World {
  catalog: ReturnType<typeof metric>[];
  mdx: string[];
  writes: { method: string; path: string; body: unknown }[];
}

async function serve(page: Page, world: World): Promise<MockServer> {
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route, url) => route.fulfill({ body: JSON.stringify(board(url.searchParams.get('path') ?? '')), contentType: 'text/plain' })),
    on('GET', CUBE_API, (route) => json(route, META)),
    on('GET', METRICS_API, (route) => json(route, { metrics: world.catalog, canCreate: true, canCertify: true })),
    on('GET', `${METRICS_API}/settings`, (route) => json(route, { admin: false, canCertify: true })),
    on('POST', CHART_API, (route) => {
      world.mdx.push((route.request().postDataJSON() as { mdx: string }).mdx);
      return json(route, cells);
    }),
    async (route, url) => {
      const method = route.request().method();
      if (!url.pathname.startsWith(`${METRICS_API}/`) || method === 'GET') return false;
      world.writes.push({ method, path: `${url.pathname}${url.search}`, body: route.request().postData() ? route.request().postDataJSON() : null });
      world.catalog = world.catalog.map((x) => ({ ...x, version: x.version + 1, state: url.pathname.endsWith('/certification') ? (method === 'PUT' ? 'certified' : 'draft') : x.state }));
      await json(route, world.catalog[0]);
      return true;
    },
  );
  return server;
}

const OLD = '[Measures].[Sales] / [Measures].[Quantity]';
const NEW = '[Measures].[Sales] / ([Measures].[Quantity] + 0)';

test('two dashboards use one certified metric and both follow a change to its definition', async ({ page }) => {
  const world: World = { catalog: [metric(OLD, 2)], mdx: [], writes: [] };
  await serve(page, world);
  for (const path of ['/public/One.xboard', '/public/Two.xboard']) {
    await page.goto(dashboardUrl(path, 'view'));
    await expect(page.locator('[data-widget-id="w"]').getByText('95.50')).toBeVisible();
    await expect(page.locator('[data-widget-id="w"] [data-metric-badge="certified"]')).toBeVisible();
  }
  expect(world.mdx.length).toBeGreaterThanOrEqual(2);
  expect(world.mdx.every((x) => x.includes(OLD))).toBe(true);

  // a certifier changes the definition; nothing in either dashboard is saved again
  world.catalog = [metric(NEW, 3)];
  world.mdx = [];
  for (const path of ['/public/One.xboard', '/public/Two.xboard']) {
    await page.goto(dashboardUrl(path, 'view'));
    await expect(page.locator('[data-widget-id="w"]').getByText('95.50')).toBeVisible();
  }
  expect(world.mdx.length).toBeGreaterThanOrEqual(2);
  expect(world.mdx.every((x) => x.includes(NEW) && !x.includes(OLD))).toBe(true);
});

test('a metric that is gone shows “not available” and runs nothing', async ({ page }) => {
  const world: World = { catalog: [], mdx: [], writes: [] };
  await serve(page, world);
  await page.goto(dashboardUrl('/public/One.xboard', 'view'));
  await expect(page.locator('[data-widget-id="w"]').getByText('A metric this widget uses isn’t available.')).toBeVisible();
  expect(world.mdx).toEqual([]);
});

test('a draft metric is marked, and certifying it names the version the certifier saw', async ({ page }) => {
  const world: World = { catalog: [metric(OLD, 5, 'draft')], mdx: [], writes: [] };
  await serve(page, world);
  await page.goto(dashboardUrl('/public/One.xboard', 'edit'));
  await expect(page.locator('[data-widget-id="w"] [data-metric-badge="draft"]')).toBeVisible();
  await page.getByRole('button', { name: 'More' }).click();
  await page.getByRole('menuitem', { name: 'Metrics catalog' }).click();
  const row = page.locator('[data-metric="m-avg"]');
  await expect(row.getByText('Average price')).toBeVisible();
  // the formula is shown as text
  await expect(row.locator('code')).toHaveText(OLD);
  await row.getByRole('button', { name: 'Certify' }).click();
  await expect.poll(() => world.writes.length).toBe(1);
  expect(world.writes[0]).toMatchObject({ method: 'PUT', path: `${METRICS_API}/m-avg/certification`, body: { version: 5 } });
  await expect(row.getByRole('button', { name: 'Remove certification' })).toBeVisible();
});

test('a metric shows where it is used: the dashboards the reader can open, asked for only when opened (CWBA-803)', async ({ page }) => {
  const world: World = { catalog: [metric(OLD, 2)], mdx: [], writes: [] };
  const server = await serve(page, world);
  let asks = 0;
  server.handlers.unshift(on('GET', `${METRICS_API}/m-avg/usage`, (route) => {
    asks++;
    // the first answer comes while the server is still building its index
    return json(route, asks === 1 ? { metric: 'm-avg', indexing: true }
      : { metric: 'm-avg', asOf: Date.now(), partial: false, count: 2, dashboards: [{ path: '/public/One.xboard', title: 'One' }, { path: '/home/suzy/Two.xboard', title: 'Two' }], more: 4,
        analysisCount: 1, analyses: [{ path: '/public/Avg.xview', title: 'Average price by year' }], analysisMore: 0 });
  }));
  await page.goto(dashboardUrl('/public/One.xboard', 'edit'));
  await page.getByRole('button', { name: 'More' }).click();
  await page.getByRole('menuitem', { name: 'Metrics catalog' }).click();
  const row = page.locator('[data-metric="m-avg"]');
  await expect(row.getByRole('button', { name: 'Where it’s used' })).toBeVisible();
  expect(asks).toBe(0);
  await row.getByRole('button', { name: 'Where it’s used' }).click();
  await expect(row.getByText(/Counting the dashboards/)).toBeVisible();
  await expect(row.getByText('Used in 2 dashboards')).toBeVisible({ timeout: 10_000 });
  await expect(row.getByRole('link', { name: 'Two' })).toHaveAttribute('href', /:home:suzy:Two\.xboard\/xboard\.view$/);
  await expect(row.getByText('…and 4 more you can’t open')).toBeVisible();
  // saved analyses come as their own group (CWBA-814)
  await expect(row.getByText('Used in 1 saved analysis')).toBeVisible();
  await expect(row.getByRole('link', { name: 'Average price by year' })).toHaveAttribute('href', /:public:Avg\.xview\/xview\.view$/);
  await row.getByRole('button', { name: 'Hide where it’s used' }).click();
  await expect(row.getByText('Used in 2 dashboards')).toHaveCount(0);
});
