/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test, type Page } from '@playwright/test';

const BASE = process.env.PENTAHO_URL ?? 'http://localhost:8090/pentaho';
const USER = process.env.PENTAHO_USER ?? 'admin';
const PASSWORD = process.env.PENTAHO_PASSWORD ?? 'password';
const DIR = `/home/${USER}`;
const ANALYSIS = `${DIR}/studio-e2e-sales.xview`;
const DASHBOARD = `${DIR}/studio-e2e-smoke.xboard`;
const repoPath = (p: string) => encodeURIComponent(p.replace(/\//g, ':'));
/**
 * Where the dashboard opens: the deployed plugin by default; STUDIO_APP_URL points it at a dev server instead
 * (e.g. http://localhost:5179, started with STUDIO_BASE=/ npx vite --port 5179) to test unreleased code.
 */
const APP = process.env.STUDIO_APP_URL;
const dashboardUrl = (path: string) =>
  APP ? `${APP}/#type=dashboard&mode=view&path=${encodeURIComponent(path)}` : `${BASE}/api/repos/${repoPath(path)}/xboard.view`;

/** Sales by territory on SteelWheels (the sample cube every Pentaho server ships). */
const analysis = {
  version: 1, kind: 'analysis', title: 'Sales by territory', catalog: 'SteelWheels', cube: 'SteelWheelsSales',
  rows: [{ level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' }], columns: [],
  measures: [{ id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }],
  filters: [], view: 'table', options: { showEmpty: false, grandTotalRows: true, grandTotalCols: false },
};

/** A Territory filter (buttons) and the analysis listening to it. */
const dashboard = {
  kind: 'dashboard', version: 2, title: 'Studio e2e smoke', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'f', x: 0, y: 0, w: 12, h: 2 }, { i: 'a', x: 0, y: 2, w: 12, h: 7 }] } }],
  widgets: [
    { id: 'f', type: 'prompt', title: 'Territory', showTitle: true, prompt: { parameter: 'territory', control: 'buttons', multi: false,
      source: { type: 'olap', catalog: 'SteelWheels', cube: 'SteelWheelsSales', level: '[Markets].[Territory]', hierarchy: '[Markets]' } } },
    { id: 'a', type: 'analysis', title: 'Sales by territory', showTitle: true, path: ANALYSIS, viewOverride: 'table',
      bindings: [{ parameter: 'territory', target: { kind: 'olapLevel', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' } }] },
  ],
  parameters: [{ name: 'territory', label: 'Territory', type: 'members', defaults: [] }],
};

async function login(page: Page) {
  await page.goto(`${BASE}/Login`);
  await page.fill('#j_username', USER);
  await page.fill('#j_password', PASSWORD);
  await Promise.all([page.waitForNavigation(), page.click('#loginbtn, button[type=submit]')]);
  expect(page.url(), 'login').not.toContain('Login');
}

async function put(page: Page, path: string, body: unknown) {
  const r = await page.request.put(`${BASE}/api/repo/files/${repoPath(path)}`, {
    data: JSON.stringify(body),
    headers: { 'Content-Type': 'text/plain', Origin: new URL(BASE).origin },
  });
  expect(r.status(), `save ${path}`).toBe(200);
}

test('changing a filter updates the widgets bound to it', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await login(page);
  await put(page, ANALYSIS, analysis);
  await put(page, DASHBOARD, dashboard);

  await page.goto(dashboardUrl(DASHBOARD));
  const card = page.locator('.react-grid-item', { hasText: 'Sales by territory' });
  const table = card.locator('table');
  await expect(table).toContainText('APAC');
  await expect(table).toContainText('EMEA');
  const allText = await table.innerText();

  // pick EMEA: the analysis shows only EMEA, and the filter shows in the "Filtered by" bar
  await page.locator('.react-grid-item', { hasText: 'Territory' }).first().getByRole('button', { name: 'EMEA', exact: true }).click();
  await expect(page.getByRole('region', { name: 'Active filters' })).toContainText('Territory: EMEA');
  await expect(table).not.toContainText('APAC');
  await expect(table).toContainText('EMEA');
  expect(await table.innerText()).not.toBe(allText);

  // clear it from the bar: every territory is back
  await page.getByRole('button', { name: 'Clear territory' }).click();
  await expect(table).toContainText('APAC');
  await expect(page.getByRole('region', { name: 'Active filters' })).toHaveCount(0);
  expect(errors).toEqual([]);
});
