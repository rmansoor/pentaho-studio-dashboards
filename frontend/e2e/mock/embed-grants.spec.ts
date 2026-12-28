/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-819 in the browser with a pretend server: an administrator gives a service identity a dashboard on a site,
 * sees "no IP limit" in red, makes an API key that is shown once, and revokes it.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const EMBED = '/pentaho/plugin/studio-dashboards/api/embed';
const PATH = '/public/Sales.xboard';
const SITE = 'https://portal.example.com';
const KEY = 'hxe_0123456789ab_' + 'Q'.repeat(43);

const board = { version: 2, kind: 'dashboard', title: 'Sales', rowHeight: 40, pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [] } }], widgets: [], parameters: [] };

test('an administrator gives a service identity a dashboard and gets a key once', async ({ page }) => {
  const server = await mockServer(page);
  let grants: object[] = [];
  const writes: { method: string; path: string; body: unknown }[] = [];
  const list = () => ({ broken: false, pepperMissing: false, server: [SITE], maxHours: 8, grants });
  const grant = (ips: string[], keys: object[]) => ({
    id: 'aaaaaaaaaaaa', identity: 'kiosk', identityProblem: null, dashboards: [{ fileId: 'id-1', path: PATH, exists: true }],
    origins: [SITE], maxHours: 4, expires: Date.UTC(2027, 2, 1), expired: false, ips, createdBy: 'admin', keys,
  });
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board), contentType: 'text/plain' })),
    on('GET', `${EMBED}/status`, (route) => json(route, { enabled: true, origins: [SITE], hours: 8, admin: true })),
    on('GET', `${EMBED}/dashboards`, (route) => json(route, { broken: false, server: [SITE], restricted: [], dashboards: [] })),
    on('GET', `${EMBED}/grants`, (route) => json(route, list())),
    on('POST', `${EMBED}/grants`, (route) => {
      writes.push({ method: 'POST', path: 'grants', body: route.request().postDataJSON() });
      grants = [grant([], [])];
      return json(route, list());
    }),
    on('POST', `${EMBED}/grants/aaaaaaaaaaaa/keys`, (route) => {
      writes.push({ method: 'POST', path: 'keys', body: route.request().postDataJSON() });
      grants = [grant([], [{ id: '0123456789ab', created: 0, expires: Date.UTC(2027, 2, 1), retireAt: null, live: true, lastUsed: null, lastIp: null }])];
      return json(route, { key: KEY, keyId: '0123456789ab' });
    }),
    on('DELETE', `${EMBED}/grants/aaaaaaaaaaaa/keys/0123456789ab`, (route) => {
      writes.push({ method: 'DELETE', path: 'key', body: null });
      grants = [grant([], [])];
      return json(route, list());
    }),
  );
  page.on('dialog', (d) => void d.accept());
  await page.goto(dashboardUrl(PATH, 'view'));
  await page.getByRole('button', { name: 'More', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Sites that show your dashboards' }).click();
  const admin = page.getByTestId('embed-grants-admin');
  await expect(admin).toBeVisible();

  await admin.getByRole('button', { name: 'Add a service identity' }).click();
  await admin.getByLabel('Service identity (user name)').fill('kiosk');
  await expect(admin.getByLabel('Dashboards (one path a line)')).toHaveValue(PATH);
  await admin.getByLabel(SITE).check();
  await expect(admin.getByText('Everyone on these sites sees what this identity sees')).toBeVisible();
  await admin.getByRole('button', { name: 'Save' }).click();
  await expect(admin.getByTestId('no-ip-limit')).toBeVisible();
  expect(writes[0]).toEqual({ method: 'POST', path: 'grants', body: { identity: 'kiosk', dashboards: [PATH], origins: [SITE], maxHours: 4, days: 90, ips: [] } });

  await expect(admin.getByTestId('no-ip-limit')).toHaveClass(/text-danger/);

  await admin.getByRole('button', { name: 'New API key' }).click();
  await expect(admin.getByLabel('API key')).toHaveValue(KEY);
  await admin.getByRole('button', { name: 'Done' }).click();
  await expect(page.locator(`text=${KEY.slice(17)}`)).toHaveCount(0);
  await expect(admin.getByText('hxe_0123456789ab_…')).toBeVisible();

  await admin.getByRole('button', { name: 'Revoke' }).click();
  await expect(admin.getByText('hxe_0123456789ab_…')).toHaveCount(0);
  expect(writes.map((w) => w.path)).toEqual(['grants', 'keys', 'key']);
});
