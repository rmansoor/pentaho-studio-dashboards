/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test, type Page, type Route } from '@playwright/test';
import { dashboardUrl, json, mockServer, on, type MockServer } from './harness';

/*
 * CWBA-830 in the browser with a pretend server: the data picker and the Save dialog every Studio tool shares. Data is
 * grouped by its catalog, says "Data" rather than "Cube", names repeats by their catalog, and works from the keyboard;
 * the Save dialog has a breadcrumb and a tree, asks before replacing, and keeps the name when a folder is refused.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const PATH = '/home/admin/Board.xboard';

const board = {
  version: 2, kind: 'dashboard', title: 'Board', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [] } }],
  widgets: [], parameters: [],
};
const META = {
  catalog: 'Lake', cube: 'Sales', caption: 'Sales',
  measures: [{ uniqueName: '[Measures].[Amount]', name: 'Amount', caption: 'Amount', aggregator: 'sum', calculated: false }],
  dimensions: [{ uniqueName: '[Region]', name: 'Region', caption: 'Region', type: 'OTHER', hierarchies: [{ uniqueName: '[Region]', name: 'Region', caption: 'Region', hasAll: true, levels: [
    { uniqueName: '[Region].[(All)]', name: '(All)', caption: '(All)', depth: 0, levelType: 'Regular', cardinality: 1 },
    { uniqueName: '[Region].[Region]', name: 'Region', caption: 'Region', depth: 1, levelType: 'Regular', cardinality: 3 },
  ] }] }],
};
const TREE: Record<string, { name: string; folder: boolean }[]> = {
  '/home/admin': [{ name: 'Reports', folder: true }, { name: 'Board.xboard', folder: false }, { name: 'Q4.xboard', folder: false }],
  '/home/admin/Reports': [],
  '/public': [{ name: 'Locked', folder: true }],
  '/public/Locked': [],
};
const pathOf = (id: string) => '/' + decodeURIComponent(id).split(':').filter(Boolean).join('/');

async function serve(page: Page): Promise<{ server: MockServer; saved: string[] }> {
  const saved: string[] = [];
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board), contentType: 'text/plain' })),
    on('PUT', FILE_API, (route: Route, url) => {
      const path = url.searchParams.get('path') ?? '';
      if (path.startsWith('/public/Locked/')) return json(route, { error: 'Forbidden' }, 403);
      saved.push(path);
      return route.fulfill({ status: 200, body: '' });
    }),
    on('GET', '/pentaho/plugin/analytics-studio/api/olap/cubes', (route) =>
      json(route, [{ catalog: 'SteelWheels', cube: 'SteelWheelsSales' }, { catalog: 'SampleData', cube: 'Sales' }, { catalog: 'Lake', cube: 'Sales' }])),
    on('GET', '/pentaho/plugin/analytics-studio/api/olap/cube', (route) => json(route, META)),
    on('GET', '/pentaho/plugin/studio-reporting/api/meta/models', (route) =>
      json(route, [{ domain: 'steel-wheels.xmi', model: 'BV_ORDERS', name: 'Orders', description: 'BM_MODEL' }])),
    on('GET', '/pentaho/plugin/data-access/api/v2/datasets', (route) => json(route, { datasets: [] })),
    on('GET', '/pentaho/plugin/studio-dashboards/api/builder/settings', (route) => json(route, { onlyCertified: false, admin: false })),
    async (route, url) => {
      const tree = /^\/pentaho\/api\/repo\/files\/([^/]+)\/tree$/.exec(url.pathname);
      if (!tree) return false;
      const folder = pathOf(tree[1]!);
      await json(route, { file: { name: folder, path: folder, folder: true }, children: (TREE[folder] ?? []).map((f) => ({ file: { ...f, path: `${folder}/${f.name}` } })) });
      return true;
    },
  );
  return { server, saved };
}

test('one data picker: grouped by catalog, no "Cube", repeats named, and the keyboard picks', async ({ page }) => {
  await serve(page);
  await page.goto(dashboardUrl(PATH, 'edit'));
  await page.getByRole('button', { name: 'Add widget' }).click();
  await page.getByRole('menuitem', { name: 'Chart or table from data…' }).click();
  const dialog = page.getByRole('dialog', { name: 'Chart or table from data' });
  const list = dialog.getByRole('listbox', { name: 'Data you can open' });
  await expect(list.getByRole('group')).toHaveText([/^Lake/, /^SampleData/, /^steel-wheels/, /^SteelWheels/]);
  await expect(list.getByRole('option', { name: /Sales · Lake/ })).toBeVisible();
  await expect(list.getByRole('option', { name: /Sales · SampleData/ })).toBeVisible();
  // a generated description isn't shown
  await expect(list.getByRole('option', { name: /Orders/ })).not.toContainText('BM_MODEL');
  await expect(dialog).not.toContainText(/cube/i);

  await dialog.getByRole('searchbox').or(dialog.getByLabel('Search data')).fill('lake');
  await expect(list.getByRole('option')).toHaveCount(1);
  await page.keyboard.press('ArrowDown');
  await expect(list.getByRole('option', { name: /Sales · Lake/ })).toHaveAttribute('aria-selected', 'true');
  await page.keyboard.press('Enter');
  await expect(dialog).toBeHidden();
});

test('one Save dialog: breadcrumb, tree, a question before replacing, and the name kept when a folder is refused', async ({ page }) => {
  const { saved } = await serve(page);
  await page.goto(dashboardUrl(PATH, 'edit'));
  await page.getByRole('button', { name: /^Save as/ }).click();
  const dialog = page.getByRole('dialog', { name: 'Save dashboard as' });
  await expect(dialog.getByRole('navigation', { name: 'Folder path' })).toHaveText(/Home\s*\/\s*admin/);
  await expect(dialog.getByRole('tree', { name: 'Folders' }).getByRole('treeitem')).toHaveCount(3);
  await expect(dialog.getByText('File name', { exact: true })).toBeVisible();

  const name = dialog.getByLabel('File name');
  await name.fill('Q4');
  await dialog.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(dialog.getByRole('alertdialog', { name: 'Replace “Q4.xboard”?' })).toBeVisible();
  await dialog.getByRole('alertdialog').getByRole('button', { name: 'Cancel' }).click();

  // a folder the server refuses: the dialog stays, says why, and keeps the name
  await dialog.getByRole('tree', { name: 'Folders' }).getByRole('button', { name: 'Public' }).click();
  await dialog.getByRole('option', { name: /Locked/ }).dblclick();
  await name.fill('Mine');
  await dialog.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(dialog.getByRole('alert')).toContainText('You can’t save in this folder');
  await expect(name).toHaveValue('Mine');
  expect(saved).toEqual([]);

  await dialog.getByRole('navigation', { name: 'Folder path' }).getByRole('button', { name: 'Public' }).click();
  await dialog.getByRole('tree', { name: 'Folders' }).getByRole('button', { name: 'Home' }).click();
  await dialog.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(dialog).toBeHidden();
  expect(saved).toEqual(['/home/admin/Mine.xboard']);
});
