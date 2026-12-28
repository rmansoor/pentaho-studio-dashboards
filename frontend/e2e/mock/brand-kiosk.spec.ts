/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dashboardUrl, json, mockServer, on, ORIGIN, repoId } from './harness';

/* CWBA-166 in the browser with a pretend server: a brand theme on a dashboard, editing themes, and a kiosk day. */

const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const THEMES_API = '/pentaho/plugin/studio-dashboards/api/themes';
// a real PNG: the app's own favicon if it has one, else a 1×1 pixel
const LOGO = (() => {
  try {
    return `data:image/png;base64,${readFileSync(fileURLToPath(new URL('../../dist/favicon.png', import.meta.url))).toString('base64')}`;
  } catch {
    return 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';
  }
})();
const ACME = { id: 'acme', name: 'Acme', font: 'Georgia', logo: LOGO, colors: { accent: '#0e7490' } };

const board = (theme: string, pages = 1) => ({
  version: 2, kind: 'dashboard', title: 'Ops wall', theme, rowHeight: 40,
  pages: Array.from({ length: pages }, (_, i) => ({ id: `p${i + 1}`, title: `Area ${i + 1}`, layouts: { lg: [{ i: `t${i + 1}`, x: 0, y: 0, w: 6, h: 3 }] } })),
  widgets: Array.from({ length: pages }, (_, i) => ({ id: `t${i + 1}`, type: 'text', title: `Note ${i + 1}`, showTitle: true, text: `Text of area ${i + 1}` })),
  parameters: [],
});

test('a brand theme colours the dashboard and shows its logo; an administrator adds another', async ({ page }) => {
  const server = await mockServer(page);
  let themes: unknown[] = [ACME];
  const saved: unknown[] = [];
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board('acme')), contentType: 'text/plain' })),
    on('GET', THEMES_API, (route) => json(route, { themes, admin: true })),
    on('PUT', THEMES_API, (route) => {
      const body = JSON.parse(route.request().postData()!);
      saved.push(body);
      themes = body.themes;
      return json(route, { themes, admin: true });
    }),
  );
  await page.goto(dashboardUrl('/public/Ops.xboard'));
  await expect(page.getByText('Text of area 1')).toBeVisible();
  await expect(page.getByRole('img', { name: 'Acme logo' })).toBeVisible();
  const root = page.locator('[data-dashboard-theme]');
  const addWidget = page.getByRole('button', { name: 'Add widget' });
  await expect.poll(() => addWidget.evaluate((b) => getComputedStyle(b).backgroundColor)).toBe('rgb(14, 116, 144)');
  expect(await root.evaluate((e) => getComputedStyle(e).fontFamily)).toContain('Georgia');

  await page.getByRole('button', { name: 'Theme', exact: true }).click();
  await expect(page.getByRole('menuitem', { name: 'Acme' })).toBeVisible();
  await page.getByRole('menuitem', { name: 'Brand themes…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Brand themes' });
  await dialog.getByRole('button', { name: 'Add theme' }).click();
  await dialog.getByRole('textbox').first().fill('Night shift');
  await dialog.getByRole('checkbox', { name: 'Dark background' }).check();
  await dialog.getByRole('button', { name: 'Save themes' }).click();
  await expect.poll(() => saved.length).toBe(1);
  const [a, b] = (saved[0] as { themes: { id: string; name: string; dark?: boolean; logo?: string }[] }).themes;
  expect(a.logo).toBe(LOGO);
  expect(b).toMatchObject({ id: 'brand-theme-2', name: 'Night shift', dark: true });

  // the new theme is on the menu at once; picking it applies it (once the dialog has closed)
  await expect(dialog).toBeHidden();
  await page.getByRole('button', { name: 'Theme', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Night shift' }).click();
  await expect(page.getByRole('img', { name: 'Acme logo' })).toHaveCount(0);
  await expect(root).toHaveClass(/theme-dark/);
});

test('a three-page kiosk cycles unattended on a TV-sized screen for a day', async ({ page }) => {
  await page.setViewportSize({ width: 1920, height: 1080 });
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.clock.install({ time: new Date('2026-12-23T08:00:00Z') });
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board('ocean', 3)), contentType: 'text/plain' })),
    on('GET', THEMES_API, (route) => json(route, { themes: [], admin: false })),
  );
  await page.goto(`${ORIGIN}/pentaho/api/repos/${repoId('/public/Ops.xboard')}/xboard.view#kiosk=1&cycle=30&refresh=300`);
  await expect(page.getByText('Text of area 1')).toBeVisible();
  // no chrome: no header, no page tabs
  await expect(page.locator('header')).toHaveCount(0);
  await expect(page.getByRole('tablist')).toHaveCount(0);
  const where = page.getByTestId('kiosk-page');
  await expect(where).toHaveText('Area 1 · 1 of 3');

  await page.clock.runFor(30_000);
  await expect(where).toHaveText('Area 2 · 2 of 3');
  await expect(page.getByText('Text of area 2')).toBeVisible();
  await page.clock.runFor(30_000);
  await expect(where).toHaveText('Area 3 · 3 of 3');
  await page.clock.runFor(30_000);
  await expect(where).toHaveText('Area 1 · 1 of 3');

  // a day, an hour at a time, checking it is still turning and the session is still being kept
  const keepAlives = () => server.requests.filter((r) => r.startsWith('GET /pentaho/api/session/userName')).length;
  const seen = new Set<string>();
  for (let hour = 0; hour < 24; hour++) {
    // the last three turns of each hour: every page shows
    await page.clock.runFor(3_600_000 - 60_000);
    for (let turn = 0; turn < 3; turn++) {
      if (turn) await page.clock.runFor(30_000);
      seen.add((await where.textContent()) ?? '');
    }
  }
  expect([...seen].sort()).toEqual(['Area 1 · 1 of 3', 'Area 2 · 2 of 3', 'Area 3 · 3 of 3']);
  expect(keepAlives()).toBeGreaterThanOrEqual(355);
  await expect(page.getByText(/Text of area \d/)).toBeVisible();
  expect(errors).toEqual([]);
});
