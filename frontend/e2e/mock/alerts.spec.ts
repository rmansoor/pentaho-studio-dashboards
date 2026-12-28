/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test, type Page } from '@playwright/test';
import { dashboardUrl, json, mockServer, on, type MockServer } from './harness';

/*
 * CWBA-158 in the browser with a pretend server: "Alert me…" on a chart, Test shows what the server found (as plain
 * text), and Create makes the reader's own schedule of the dashboard with the alert's job parameter and their own
 * address. A widget with an alert shows a bell.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const ALERTS_API = '/pentaho/plugin/studio-dashboards/api/alerts';
const CHART_API = '/pentaho/plugin/studio-dashboards/api/builder/chart';
const CUBE_API = '/pentaho/plugin/analytics-studio/api/olap/cube';
const SCHEDULER = '/pentaho/plugin/scheduler-plugin/api/scheduler/job';

const META = {
  catalog: 'SteelWheels', cube: 'SteelWheelsSales', caption: 'SteelWheelsSales',
  measures: [{ uniqueName: '[Measures].[Sales]', name: 'Sales', caption: 'Sales', aggregator: 'sum', calculated: false }],
  dimensions: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', type: 'OTHER', hierarchies: [{ uniqueName: '[Markets]', name: 'Markets', caption: 'Markets', hasAll: true, levels: [
    { uniqueName: '[Markets].[(All)]', name: '(All)', caption: '(All)', depth: 0, levelType: 'Regular', cardinality: 1 },
    { uniqueName: '[Markets].[Territory]', name: 'Territory', caption: 'Territory', depth: 1, levelType: 'Regular', cardinality: 4 },
  ] }] }],
};
const spec = {
  version: 1, kind: 'analysis', title: 'Sales', catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' }], columns: [],
  measures: [{ id: 'a', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }],
  filters: [], view: 'table', options: { showEmpty: false, grandTotalRows: false, grandTotalCols: false },
};
const board = {
  version: 2, kind: 'dashboard', title: 'Weekly sales', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'w', x: 0, y: 0, w: 8, h: 8 }] } }],
  widgets: [{ id: 'w', type: 'analysis', title: 'Sales by territory', showTitle: true, query: { kind: 'analysis', spec } }],
  parameters: [],
};
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const cells = { columns: [[m('[Measures].[Sales]', 'Sales')]], rows: [[m('[Markets].[EMEA]', 'EMEA')]], cells: [[[95.5, '95.50']]] };

interface World {
  widgets: string[];
  email: string;
  previews: unknown[];
  jobs: { jobParameters: { name: string; stringValue: string[] }[]; inputFile: string }[];
  emailWrites: unknown[];
}

async function serve(page: Page, world: World): Promise<MockServer> {
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board), contentType: 'text/plain' })),
    on('GET', CUBE_API, (route) => json(route, META)),
    on('POST', CHART_API, (route) => json(route, cells)),
    on('GET', `${ALERTS_API}/me`, (route) => json(route, { email: world.email, fromSignOn: false, address: world.email, alerts: world.jobs.length, maxAlerts: 20, widgets: world.widgets })),
    on('PUT', `${ALERTS_API}/me`, (route) => {
      const body = route.request().postDataJSON() as { email: string };
      world.emailWrites.push(body);
      world.email = body.email;
      return json(route, { email: world.email, fromSignOn: false, address: world.email, alerts: 0, maxAlerts: 20 });
    }),
    on('POST', `${ALERTS_API}/preview`, (route) => {
      world.previews.push(route.request().postDataJSON());
      return json(route, { series: 4, triggered: true, flags: [{ series: 'EMEA', period: 'W52', value: 2000, expected: 1000 }],
        summary: 'One unusual value in "Sales by territory" on the dashboard "Weekly sales":\n- <b>EMEA</b>, W52: Sales 2,000, higher than the usual 1,000 (2×)' });
    }),
    on('POST', SCHEDULER, (route) => {
      world.jobs.push(route.request().postDataJSON());
      return route.fulfill({ body: 'job-1', contentType: 'text/plain' });
    }),
  );
  return server;
}

test('a reader tests an alert on a chart and creates it as their own schedule, sent to their own address', async ({ page }) => {
  const world: World = { widgets: [], email: '', previews: [], jobs: [], emailWrites: [] };
  await serve(page, world);
  await page.goto(dashboardUrl('/public/Weekly.xboard', 'view'));
  await expect(page.locator('[data-widget-id="w"]').getByText('95.50')).toBeVisible();
  await expect(page.locator('[data-widget-id="w"]').getByRole('img', { name: /You have an alert/ })).toHaveCount(0);

  await page.getByRole('button', { name: 'Sales by territory menu' }).click();
  await page.getByRole('menuitem', { name: 'Alert me…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Alert me about Sales by territory' });
  await dialog.getByRole('combobox').first().selectOption('high');
  await dialog.getByRole('button', { name: 'Test now' }).click();
  // what the server found, as plain text
  await expect(dialog.getByRole('status')).toContainText('<b>EMEA</b>, W52: Sales 2,000');
  await expect(dialog.locator('b')).toHaveCount(0);
  expect(world.previews[0]).toMatchObject({ path: '/public/Weekly.xboard', alert: { kind: 'anomaly', widget: 'w', sensitivity: 'high', direction: 'both', skipCurrent: true } });

  await dialog.getByRole('textbox', { name: 'Send to' }).fill('two@example.com, three@example.com');
  await expect(dialog.getByRole('alert')).toHaveText('Enter one email address, like name@example.com.');
  await expect(dialog.getByRole('button', { name: 'Create alert' })).toBeDisabled();
  await dialog.getByRole('textbox', { name: 'Send to' }).fill('me@example.com');
  await dialog.getByRole('button', { name: 'Create alert' }).click();
  await expect.poll(() => world.jobs.length).toBe(1);
  expect(world.emailWrites).toEqual([{ email: 'me@example.com' }]);
  const job = world.jobs[0];
  expect(job.inputFile).toBe('/public/Weekly.xboard');
  const param = (n: string) => job.jobParameters.find((p) => p.name === n)?.stringValue[0];
  expect(JSON.parse(param('studioAnomaly')!)).toEqual({ widget: 'w', sensitivity: 'high', direction: 'both', skipCurrent: true });
  expect(param('_SCH_EMAIL_TO')).toBe('me@example.com');
  expect(param('_SCH_EMAIL_CC')).toBe('');
  expect(param('ActionAdapterQuartzJob-ActionUser')).toBe('admin');
  await expect(dialog).toHaveCount(0);
});

test('a widget the reader has an alert on shows a bell, and editing offers no alerts', async ({ page }) => {
  const world: World = { widgets: ['w'], email: 'me@example.com', previews: [], jobs: [], emailWrites: [] };
  await serve(page, world);
  await page.goto(dashboardUrl('/public/Weekly.xboard', 'view'));
  await expect(page.locator('[data-widget-id="w"]').getByRole('img', { name: 'You have an alert on Sales by territory' })).toBeVisible();
  await page.goto(dashboardUrl('/public/Weekly.xboard', 'edit'));
  await expect(page.locator('[data-widget-id="w"]').getByText('95.50')).toBeVisible();
  await page.getByRole('button', { name: 'Sales by territory menu' }).click();
  await expect(page.getByRole('menuitem', { name: 'Alert me…' })).toHaveCount(0);
});

test('a group alert goes to a role the reader is in, and a member can stop it from the link (CWBA-809)', async ({ page }) => {
  const world: World = { widgets: [], email: 'me@example.com', previews: [], jobs: [], emailWrites: [] };
  const server = await serve(page, world);
  const stops: unknown[] = [];
  let stopped = false;
  server.handlers.unshift(
    on('GET', `${ALERTS_API}/groups`, (route) => json(route, { roles: ['Sales'], maxMembers: 50 })),
    on('GET', `${ALERTS_API}/group-stop`, (route) => json(route, { job: 'L1', creator: 'pat', group: 'Sales', stopped })),
    on('PUT', `${ALERTS_API}/group-stop`, (route) => {
      const body = route.request().postDataJSON() as { job: string; stop: boolean };
      stops.push(body);
      stopped = body.stop;
      return json(route, { job: 'L1', creator: 'pat', group: 'Sales', stopped });
    }),
  );
  await page.goto(dashboardUrl('/public/Weekly.xboard', 'view'));
  await page.getByRole('button', { name: 'Sales by territory menu' }).click();
  await page.getByRole('menuitem', { name: 'Alert me…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Alert me about Sales by territory' });
  await dialog.getByRole('combobox', { name: 'Who gets it' }).selectOption('Sales');
  // no address to fill in: each member's own is used
  await expect(dialog.getByRole('textbox', { name: 'Send to' })).toHaveCount(0);
  await expect(dialog.locator('[data-group-note]')).toContainText('only the values they can see');
  await dialog.getByRole('button', { name: 'Create alert' }).click();
  await expect.poll(() => world.jobs.length).toBe(1);
  const param = (n: string) => world.jobs[0].jobParameters.find((p) => p.name === n)?.stringValue[0];
  expect(param('studioAlertGroup')).toBe('Sales');
  expect(param('_SCH_EMAIL_TO') ?? '').toBe('');
  expect(world.emailWrites).toEqual([]);

  // a member follows "Stop these alerts" from their email
  await page.goto(`${dashboardUrl('/public/Weekly.xboard', 'view')}?alertStop=L1`);
  const banner = page.locator('[data-group-stop]');
  await expect(banner).toContainText('pat sends you alerts from this dashboard, as a member of Sales.');
  await banner.getByRole('button', { name: 'Stop these alerts' }).click();
  await expect(banner).toContainText('You stopped the alerts pat sends to Sales.');
  // the request names the alert only, never who is stopping it
  expect(stops).toEqual([{ job: 'L1', stop: true }]);
});
