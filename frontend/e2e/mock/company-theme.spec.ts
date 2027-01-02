/* SPDX-FileCopyrightText: 2027 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-1492 (BR-14) in the browser with a pretend server: the Company theme comes from the server's published brand
 * (GET /api/helix/brand): named after the brand, its colours, chart colours, font and word mark. Without a brand there
 * is no Company theme, and a dashboard saved with it shows as Light.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const THEMES_API = '/pentaho/plugin/studio-dashboards/api/themes';
const BRAND_API = '/pentaho/api/helix/brand';
const WORDMARK = '/pentaho/api/helix/brand/assets/0123456789abcdef0123456789abcdef.png';
// a 1×1 PNG
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=', 'base64');
const ACME = {
  schema: 1, tenant: 'default', revision: 3, hash: 'a1b2c3d4e5f60718', isDefault: false, name: 'Acme Analytics', shortName: 'Acme',
  font: 'Georgia', css: '/pentaho/api/helix/brand.css?v=a1b2c3d4e5f60718',
  colors: { light: { accent: '#0b6e4f', bg: '#f6f8f7', surface: '#ffffff', fg: '#10201a', border: '#d5ded9' }, dark: {}, chart: ['#0b6e4f', '#e07a5f'] },
  logos: { mark: null, wordmarkLight: WORDMARK, wordmarkDark: null, favicon: null, appleTouch: null },
};
const board = (theme: string) => ({
  version: 2, kind: 'dashboard', title: 'Ops', theme, rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 't', x: 0, y: 0, w: 6, h: 3 }] } }],
  widgets: [{ id: 't', type: 'text', title: 'Note', showTitle: true, text: 'Text of area 1' }],
  parameters: [],
});

async function open(page: import('@playwright/test').Page, theme: string, brand: unknown) {
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board(theme)), contentType: 'text/plain' })),
    on('GET', THEMES_API, (route) => json(route, { themes: [], admin: false })),
    on('GET', BRAND_API, (route) => (brand ? json(route, brand) : route.fulfill({ status: 404 }))),
    on('GET', WORDMARK, (route) => route.fulfill({ body: PNG, contentType: 'image/png' })),
  );
  await page.goto(dashboardUrl('/public/Ops.xboard'));
  await expect(page.getByText('Text of area 1')).toBeVisible();
  return server;
}

test('the Company theme is the brand’s: on the menu by its name, with its colours, font and word mark', async ({ page }) => {
  await open(page, 'company', ACME);
  const logo = page.getByRole('img', { name: 'Acme Analytics logo' });
  await expect(logo).toBeVisible();
  expect(await logo.getAttribute('src')).toBe(WORDMARK);
  const root = page.locator('[data-dashboard-theme]');
  const addWidget = page.getByRole('button', { name: 'Add widget' });
  await expect.poll(() => addWidget.evaluate((b) => getComputedStyle(b).backgroundColor)).toBe('rgb(11, 110, 79)');
  expect(await root.evaluate((e) => getComputedStyle(e).fontFamily)).toContain('Georgia');

  await page.getByRole('button', { name: 'Theme', exact: true }).click();
  const item = page.getByRole('menuitem', { name: /Acme Analytics/ });
  await expect(item).toBeVisible();
  await expect(item).toContainText('Company brand');
});

test('without a brand there is no Company theme, and a Company dashboard shows as Light', async ({ page }) => {
  await open(page, 'company', null);
  await expect(page.getByRole('img', { name: /logo/ })).toHaveCount(0);
  const root = page.locator('[data-dashboard-theme]');
  await expect(root).not.toHaveClass(/theme-/);
  await page.getByRole('button', { name: 'Theme', exact: true }).click();
  await expect(page.getByRole('menuitem', { name: 'Light' })).toBeVisible();
  await expect(page.getByRole('menuitem', { name: /Company brand/ })).toHaveCount(0);
});
