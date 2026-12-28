/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-162, in the browser with a pretend server: a comment pinned to a point of a chart (March) stays on that point
 * when the viewer changes a filter that has nothing to do with it, shows the viewer's own value next to it, and a new
 * comment on the point sends only where the point is, never its value.
 */
const PATH = '/home/admin/Comments.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const COMMENTS_API = '/pentaho/plugin/studio-dashboards/api/comments';
const chart = {
  version: 1, kind: 'modelChart', title: 'Sales by month', source: { domain: 'orders.xmi', model: 'M', modelName: 'Orders' },
  dimensions: [{ column: 'MONTH', category: 'c1', caption: 'Month', dataType: 'STRING' }],
  measures: [{ column: 'AMOUNT', category: 'c1', caption: 'Amount', dataType: 'NUMERIC', agg: 'SUM' }],
  filters: [], limit: 1000, view: 'column', encoding: { x: 'MONTH' }, options: { legend: 'bottom', dataLabels: false, palette: 'studio' },
};
const dashboard = {
  version: 2, kind: 'dashboard', title: 'Comments', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'sales', x: 0, y: 0, w: 8, h: 8 }] } }],
  widgets: [{
    id: 'sales', type: 'analysis', title: 'Sales by month', showTitle: true, query: { kind: 'chart', spec: chart },
    bindings: [{ parameter: 'Region', target: { kind: 'metaColumn', column: 'REGION', category: 'c1', caption: 'Region', dataType: 'STRING' } }],
  }],
  parameters: [{ name: 'Region', label: 'Region', type: 'members', defaults: [{ u: 'East', c: 'East' }] }],
};
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const months = ['2026-01', '2026-02', '2026-03', '2026-04'];
const cells = (base: number) => ({ columns: [[m('m:AMOUNT:SUM', 'Amount')]], rows: months.map((x) => [m(`MONTH=${x}`, x)]), cells: months.map((_, i) => [[base + i, String(base + i)]]) });
const march = { widget: 'sales', cells: [{ column: 'MONTH', value: '2026-03' }] };

test('a comment stays on its point when an unrelated filter changes, and never carries a value', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  page.on('console', (msg) => msg.type() === 'error' && !/404|Failed to load resource/.test(msg.text()) && errors.push(msg.text()));
  const server = await mockServer(page);
  const comments: unknown[] = [{ id: 'c1', anchor: march, author: 'bob', at: Date.UTC(2026, 11, 20, 9), text: 'Price change landed this month', mentions: [], canDelete: false }];
  const posted: string[] = [];
  const chartBodies: string[] = [];
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(dashboard), contentType: 'text/plain' })),
    on('POST', '/pentaho/plugin/studio-dashboards/api/builder/model-chart', (route) => {
      const body = route.request().postData() ?? '';
      chartBodies.push(body);
      // the East filter gives other numbers than all regions: the comment's point is the same either way
      return json(route, cells(body.includes('East') ? 100 : 500));
    }),
    on('GET', COMMENTS_API, (route) => json(route, { comments, canMention: false, maxChars: 2000 })),
    on('POST', COMMENTS_API, (route) => {
      const body = route.request().postData()!;
      posted.push(body);
      const c = { id: `c${comments.length + 1}`, ...JSON.parse(body), author: 'admin', at: Date.now(), canDelete: true, mentions: [] };
      comments.push(c);
      return json(route, c);
    }),
    on('GET', `${COMMENTS_API}/inbox`, (route) => json(route, { mentions: [] })),
  );
  await page.goto(dashboardUrl(PATH, 'view'));
  const card = page.locator('[data-widget-id="sales"]');
  await expect(card.locator('canvas').first()).toBeVisible();

  // the comment's point is listed under the chart, and its thread shows the viewer's own value
  const chip = card.getByRole('button', { name: '2026-03: 1 comment' });
  await expect(chip).toBeVisible();
  await chip.click();
  const panel = page.getByRole('dialog', { name: 'Comments: Sales by month' });
  await expect(panel.getByText('Price change landed this month')).toBeVisible();
  await expect(panel.getByText('Your value now: 102').first()).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(panel).toBeHidden();

  // an unrelated filter changes: the chart runs again, the comment stays on March, with the new value
  await page.getByRole('button', { name: 'Clear Region' }).click();
  await expect.poll(() => chartBodies.some((b) => !b.includes('East'))).toBe(true);
  await expect(chip).toBeVisible();
  await chip.click();
  await expect(panel.getByText('Price change landed this month')).toBeVisible();
  await expect(panel.getByText('Your value now: 502').first()).toBeVisible();

  // a new comment on the point sends where it is, not what it shows
  await panel.getByRole('textbox').fill('Check the returns too');
  await panel.getByRole('button', { name: 'Comment', exact: true }).click();
  await expect.poll(() => posted.length).toBe(1);
  const sent = JSON.parse(posted[0]);
  expect(sent).toMatchObject({ path: PATH, text: 'Check the returns too', anchor: march });
  expect(posted[0]).not.toContain('502');
  await expect(panel.getByText('Check the returns too')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(card.getByRole('button', { name: '2026-03: 2 comments' })).toBeVisible();
  expect(errors).toEqual([]);
});

test('a server without the comments API shows no comment controls', async ({ page }) => {
  const server = await mockServer(page);
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(dashboard), contentType: 'text/plain' })),
    on('POST', '/pentaho/plugin/studio-dashboards/api/builder/model-chart', (route) => json(route, cells(100))),
  );
  await page.goto(dashboardUrl(PATH, 'view'));
  const card = page.locator('[data-widget-id="sales"]');
  await expect(card.locator('canvas').first()).toBeVisible();
  await expect.poll(() => server.requests.some((r) => r.startsWith(`GET ${COMMENTS_API}?`))).toBe(true);
  await expect(page.getByRole('button', { name: /^Mentions/ })).toHaveCount(0);
  await card.getByRole('button', { name: 'Menu for Sales by month' }).or(card.getByRole('button', { name: /Sales by month/ }).filter({ has: page.locator('svg') }).last()).first().click();
  await expect(page.getByRole('menuitem').first()).toBeVisible();
  await expect(page.getByRole('menuitem', { name: 'Comments…' })).toHaveCount(0);
  await expect(card.locator('[data-comment-strip]')).toHaveCount(0);
});
