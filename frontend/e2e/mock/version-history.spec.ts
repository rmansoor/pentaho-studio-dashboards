/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-163, in the browser with a pretend server that keeps a version on every save: three edits saved one by one,
 * the history shows each change, the read-only preview, and restoring version 1 saves it as the newest version.
 */
const PATH = '/home/admin/History.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';

const first = {
  version: 2, kind: 'dashboard', title: 'History test', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'note', x: 0, y: 0, w: 6, h: 3 }] } }],
  widgets: [{ id: 'note', type: 'text', title: 'Note', showTitle: true, text: 'First version' }],
  parameters: [],
};

test('three saved edits show in the history, and version 1 comes back', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  const server = await mockServer(page);
  // the repository: every save is a new version
  const versions: { id: string; date: string; author: string; body: string }[] = [];
  const keep = (body: string) => versions.push({ id: `1.${versions.length}`, date: new Date(Date.UTC(2026, 11, 23, 9, versions.length)).toISOString(), author: 'admin', body });
  keep(JSON.stringify(first));
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: versions.at(-1)!.body, contentType: 'text/plain' })),
    on('PUT', FILE_API, (route) => {
      keep(route.request().postData()!);
      return route.fulfill({ body: '' });
    }),
    on('GET', `${FILE_API}/versions`, (route) =>
      json(route, { enabled: true, versions: [...versions].reverse().map(({ id, date, author }) => ({ id, date, author })) })),
    on('GET', `${FILE_API}/version`, (route, url) => {
      const v = versions.find((x) => x.id === url.searchParams.get('id'));
      return v ? route.fulfill({ body: v.body, contentType: 'text/plain' }) : json(route, { error: 'gone' }, 404);
    }),
  );

  await page.goto(dashboardUrl(PATH));
  await expect(page.getByText('First version')).toBeVisible();
  const save = async () => {
    const before = versions.length;
    await page.getByRole('button', { name: /^Save \(/ }).click();
    await expect.poll(() => versions.length).toBe(before + 1);
  };

  // edit 1: a text widget is added
  await page.getByRole('button', { name: 'Add widget' }).click();
  await page.getByRole('menuitem', { name: 'Text', exact: true }).click();
  await save();
  // edit 2: the dashboard is renamed
  await page.getByRole('button', { name: /^History test/ }).click();
  const title = page.locator('header input').first();
  await title.fill('History test, renamed');
  await title.press('Enter');
  await save();
  // edit 3: another theme
  await page.getByRole('button', { name: 'Theme' }).click();
  await page.getByRole('menuitem', { name: 'Ocean' }).click();
  await save();

  await page.getByRole('button', { name: 'More' }).click();
  await page.getByRole('menuitem', { name: 'Version history' }).click();
  const dialog = page.getByRole('dialog', { name: 'Version history' });
  const list = dialog.getByRole('list', { name: 'Version history' }).getByRole('button');
  await expect(list).toHaveCount(4);
  const changes = dialog.getByTestId('version-changes');
  await expect(changes).toHaveText('Theme Light → Ocean');
  await list.nth(1).click();
  await expect(changes).toHaveText('Title “History test” → “History test, renamed”');
  await list.nth(2).click();
  await expect(changes).toHaveText('“New text” added on Page 1');
  await list.nth(3).click();
  await expect(dialog.getByText('The first saved version.')).toBeVisible();

  // version 1, read only
  await dialog.getByRole('button', { name: 'Preview' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Read only' })).toBeVisible();
  await expect(page.getByText('First version')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add widget' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Edit' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Back to the current version' }).click();
  await expect(page.getByRole('button', { name: 'History test, renamed' })).toBeVisible();

  // restore version 1 from the history: saved as version 5, the dashboard is version 1 again
  await page.getByRole('button', { name: 'More' }).click();
  await page.getByRole('menuitem', { name: 'Version history' }).click();
  await list.nth(3).click();
  page.once('dialog', (d) => d.accept());
  await dialog.getByRole('button', { name: 'Restore this version' }).click();
  await expect.poll(() => versions.length).toBe(5);
  const restored = JSON.parse(versions[4].body);
  expect(restored.title).toBe('History test');
  expect(restored.theme).toBe('light');
  expect(restored.widgets.map((w: { id: string }) => w.id)).toEqual(['note']);
  await expect(page.getByRole('button', { name: 'History test', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'More' }).click();
  await page.getByRole('menuitem', { name: 'Version history' }).click();
  await expect(list).toHaveCount(5);
  await expect(changes).toContainText('Title “History test, renamed” → “History test”');
  await expect(changes).toContainText('“New text” removed');
  expect(errors).toEqual([]);
});
