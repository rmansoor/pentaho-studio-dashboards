/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, mockServer, on } from './harness';

/*
 * CWBA-849, in the browser with a pretend server: the filter bar a generated dashboard gets is one compact row on a
 * desktop, labels beside the boxes, and still sets the filters; on a phone its filters move into the Filters sheet.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const prompt = (id: string, title: string, values: string[]) => ({
  id, type: 'prompt', title, showTitle: false,
  prompt: { parameter: id, control: 'dropdown', multi: false, source: { type: 'static', values }, inline: true },
});
const spec = {
  version: 2, kind: 'dashboard', title: 'Sales overview', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'bar', x: 0, y: 0, w: 12, h: 1 }, { i: 'note', x: 0, y: 1, w: 12, h: 3 }] } }],
  widgets: [
    { id: 'bar', type: 'container', title: 'Filters', showTitle: false, container: { style: 'card', tabs: [{ id: 't1', title: 'Filters', layout: [
      { i: 'years', x: 0, y: 0, w: 4, h: 1 }, { i: 'territory', x: 4, y: 0, w: 4, h: 1 }, { i: 'line', x: 8, y: 0, w: 4, h: 1 },
    ] }] } },
    prompt('years', 'Years', ['2003', '2004', '2005']),
    prompt('territory', 'Territory', ['APAC', 'EMEA', 'NA']),
    prompt('line', 'Line', ['Classic Cars', 'Motorcycles']),
    { id: 'note', type: 'text', title: 'Note', showTitle: false, text: 'Sales notes' },
  ],
  parameters: ['years', 'territory', 'line'].map((name) => ({ name, label: name, type: 'members', defaults: [] })),
};

const MENU = (title: string) => `${title} menu`;

async function open(page: import('@playwright/test').Page, width: number, mode: 'edit' | 'view' = 'view') {
  await page.setViewportSize({ width, height: 800 });
  const server = await mockServer(page);
  server.handlers.push(on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(spec), contentType: 'text/plain' })));
  await page.goto(dashboardUrl('/public/Sales.xboard', mode));
}

test('desktop: the filters sit in one row no taller than 48 px, labels beside the boxes, and still filter', async ({ page }) => {
  await open(page, 1280);
  const bar = page.locator('[data-filter-bar]');
  await expect(bar).toBeVisible();
  const box = (await bar.boundingBox())!;
  expect(box.height).toBeLessThanOrEqual(48);
  const years = page.getByRole('combobox', { name: 'Years' });
  const tops = await Promise.all(['Years', 'Territory', 'Line'].map(async (n) => (await page.getByRole('combobox', { name: n }).boundingBox())!.y));
  expect(Math.max(...tops) - Math.min(...tops)).toBeLessThan(4);
  // the label is on the same line as its box, to its left
  const label = (await bar.getByText('Years', { exact: true }).boundingBox())!;
  const ybox = (await years.boundingBox())!;
  expect(label.x + label.width).toBeLessThanOrEqual(ybox.x + 1);
  expect(Math.abs(label.y + label.height / 2 - (ybox.y + ybox.height / 2))).toBeLessThan(6);
  // no card title bars for the filters
  await expect(bar.locator('.border-b')).toHaveCount(0);
  await years.selectOption('2004');
  await expect(page).toHaveURL(/years/);
  await page.screenshot({ path: 'test-results/cwba-849-filter-bar.png' });
});

test('phone: the bar leaves the page and its filters are in the Filters sheet', async ({ page }) => {
  await open(page, 390);
  await expect(page.locator('[data-widget-id="note"]')).toBeVisible();
  await expect(page.locator('[data-filter-bar]')).toHaveCount(0);
  await page.getByRole('button', { name: /Filters/ }).click();
  for (const n of ['Years', 'Territory', 'Line']) await expect(page.getByRole('combobox', { name: n })).toBeVisible();
});

test('edit: the bar keeps one row, with a menu for the bar and one per filter to move it out', async ({ page }) => {
  await open(page, 1280, 'edit');
  const bar = page.locator('[data-filter-bar]');
  await expect(bar).toBeVisible();
  expect((await bar.boundingBox())!.height).toBeLessThanOrEqual(48);
  await expect(bar.getByRole('button', { name: 'Move or resize Filters' })).toBeVisible();
  await expect(bar.getByRole('button', { name: MENU('Filters') })).toBeVisible();
  await bar.getByRole('button', { name: MENU('Years') }).click();
  await expect(page.getByRole('menuitem', { name: 'Move out to Page 1' })).toBeVisible();
  await page.keyboard.press('Escape');
  await page.screenshot({ path: 'test-results/cwba-849-filter-bar-edit.png' });
});
