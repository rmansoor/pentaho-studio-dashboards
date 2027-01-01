/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { ORIGIN, mockServer, on, repoId } from './harness';

/*
 * CWBA-1018, in the browser with a pretend server: Files opens Studio Dashboards with #import=<path>. The link only
 * proposes the import: nothing is written until the user confirms, and a path that isn't a readable .xdash is refused.
 */
const NEW = `${ORIGIN}/pentaho/api/repos/studio-dashboards/dashboards.new?type=dashboard`;
const XDASH = '<?xml version="1.0"?><dashboard><title>Overview</title><template-ref>xul/01-2-by-2.xul</template-ref><widgets/></dashboard>';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const importUrl = (path: string) => `${NEW}#import=${encodeURIComponent(path)}`;
const writes = (requests: string[]) => requests.filter((r) => /^(PUT|POST|DELETE) \/pentaho\/(api\/repo|plugin\/studio-dashboards\/api\/file)/.test(r));

async function server(page: import('@playwright/test').Page, canWrite = true) {
  const s = await mockServer(page);
  s.handlers.push(
    on('GET', FILE_API, (route, url) => (url.searchParams.get('path') === '/public/Sales/Overview.xdash' ? route.fulfill({ body: XDASH, contentType: 'text/plain' }) : route.fulfill({ status: 404 }))),
    on('GET', `/pentaho/api/repo/files/${repoId('/public/Sales')}/canAccess`, (route) => route.fulfill({ body: String(canWrite), contentType: 'text/plain' })),
  );
  return s;
}

test('Import asks first, with where the copy goes, then writes it and opens it', async ({ page }) => {
  const s = await server(page);
  s.handlers.push(on('GET', '/pentaho/plugin/studio-dashboards/api/system/status', (route) => route.fulfill({ status: 404 })));
  let saved = '';
  s.handlers.push(async (route, url) => {
    if (route.request().method() !== 'PUT' || url.pathname !== FILE_API) return false;
    saved = url.searchParams.get('path') ?? '';
    await route.fulfill({ status: 200 });
    return true;
  });
  await page.goto(importUrl('/public/Sales/Overview.xdash'));
  const dialog = page.getByRole('dialog', { name: 'Import as a Studio dashboard' });
  await expect(dialog).toContainText('Import Overview as a Studio dashboard? A copy goes in /public/Sales/Overview (imported). The original is unchanged.');
  // the address no longer proposes it: a reload doesn't ask again
  expect(new URL(page.url()).hash).not.toContain('import=');
  expect(writes(s.requests)).toEqual([]);

  await dialog.getByRole('button', { name: 'Import' }).click();
  await page.waitForURL(/xboard\.edit$/);
  expect(saved).toBe('/public/Sales/Overview (imported)/Overview.xboard');
  expect(page.url()).toContain(encodeURIComponent(':public:Sales:Overview (imported):Overview.xboard').replace(/%3A/g, ':'));
});

test('Cancel writes nothing', async ({ page }) => {
  const s = await server(page);
  await page.goto(importUrl('/public/Sales/Overview.xdash'));
  const dialog = page.getByRole('dialog', { name: 'Import as a Studio dashboard' });
  await expect(dialog).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancel' }).click();
  await expect(dialog).toBeHidden();
  expect(writes(s.requests)).toEqual([]);
});

test('the home folder takes the copy when the file’s folder can’t be written', async ({ page }) => {
  await server(page, false);
  await page.goto(importUrl('/public/Sales/Overview.xdash'));
  const dialog = page.getByRole('dialog', { name: 'Import as a Studio dashboard' });
  await expect(dialog).toContainText('A copy goes in /home/admin/Overview (imported).');
  await expect(dialog).toContainText('You can’t save in the file’s folder');
});

test('a path that isn’t an .xdash is refused, unread and unwritten', async ({ page }) => {
  const s = await server(page);
  await page.goto(importUrl('/public/Sales/notes.txt'));
  await expect(page.getByRole('alert')).toContainText('Only a Dashboard Designer file (.xdash) can be imported. /public/Sales/notes.txt isn’t one.');
  await expect(page.getByRole('button', { name: 'Import' })).toHaveCount(0);
  expect(s.requests.filter((r) => r.includes('notes.txt'))).toEqual([]); // not even read
  expect(writes(s.requests)).toEqual([]);
});
