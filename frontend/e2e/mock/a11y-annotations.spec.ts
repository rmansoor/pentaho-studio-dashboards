/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-167, in the browser with a pretend server: axe finds nothing serious in view and edit mode (WCAG 2.2 AA), the
 * chart tells a screen reader its data, and a keyboard-only edit session moves and resizes a widget, adds a note and
 * saves it, and the note is there after a reload.
 */
const PATH = '/home/admin/Story.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const chart = {
  version: 1, kind: 'modelChart', title: 'Sales by region', source: { domain: 'orders.xmi', model: 'M', modelName: 'Orders' },
  dimensions: [{ column: 'REGION', category: 'c1', caption: 'Region', dataType: 'STRING' }],
  measures: [{ column: 'AMOUNT', category: 'c1', caption: 'Amount', dataType: 'NUMERIC', agg: 'SUM' }],
  filters: [], limit: 1000, view: 'column', encoding: { x: 'REGION' }, options: { legend: 'bottom', dataLabels: false, palette: 'studio' },
};
const dashboard = {
  version: 2, kind: 'dashboard', title: 'Story', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'intro', x: 0, y: 0, w: 6, h: 3 }, { i: 'sales', x: 0, y: 3, w: 8, h: 8 }] } }],
  widgets: [
    { id: 'intro', type: 'text', title: 'Intro', showTitle: true, text: 'Sales this year' },
    { id: 'sales', type: 'analysis', title: 'Sales by region', showTitle: true, query: { kind: 'chart', spec: chart } },
  ],
  parameters: [],
};
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const cells = { columns: [[m('m:AMOUNT:SUM', 'Amount')]], rows: [[m('REGION=EMEA', 'EMEA')], [m('REGION=NA', 'NA')], [m('REGION=APAC', 'APAC')]], cells: [[[10, '10']], [[25, '25']], [[4, '4']]] };

async function axe(page: Page, where: string) {
  const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']).analyze();
  const line = (v: (typeof violations)[number]) => `${v.impact} ${v.id}: ${v.nodes.map((n) => `${n.target.join(' ')} ${n.html.slice(0, 120)}`).join(', ')}`;
  const minor = violations.filter((v) => v.impact !== 'serious' && v.impact !== 'critical');
  if (minor.length) console.log(`axe on ${where}, not failing:\n  ${minor.map(line).join('\n  ')}`);
  expect(violations.filter((v) => v.impact === 'serious' || v.impact === 'critical').map(line), `axe on ${where}`).toEqual([]);
}

async function serve(page: Page) {
  const server = await mockServer(page);
  const saved: string[] = [JSON.stringify(dashboard)];
  server.handlers.push(
    on('GET', FILE_API, (route) => route.fulfill({ body: saved.at(-1)!, contentType: 'text/plain' })),
    on('PUT', FILE_API, (route) => {
      saved.push(route.request().postData()!);
      return route.fulfill({ body: '' });
    }),
    on('POST', '/pentaho/plugin/studio-dashboards/api/builder/model-chart', (route) => json(route, cells)),
  );
  return saved;
}

/** Tab until the focused element matches, as a keyboard user would; fails after `max` presses. */
async function tabTo(page: Page, selector: string, text?: string, max = 60) {
  for (let i = 0; i < max; i++) {
    await page.keyboard.press('Tab');
    const hit = await page.evaluate(([sel, txt]) => {
      const el = document.activeElement;
      return !!el?.matches(sel) && (!txt || el.textContent?.trim() === txt);
    }, [selector, text ?? ''] as const);
    if (hit) return;
  }
  throw new Error(`never reached ${selector} ${text ?? ''}`);
}

test('axe finds nothing serious in view and edit mode, and the chart is described', async ({ page }) => {
  await serve(page);
  await page.goto(dashboardUrl(PATH, 'view'));
  await expect(page.locator('[data-chart-summary]')).toHaveText('Column: Sales by region. 3 values of Amount. Highest: NA, 25. Lowest: APAC, 4.');
  await expect(page.getByRole('figure', { name: 'Sales by region' })).toBeVisible();
  await axe(page, 'view mode');
  await page.goto(dashboardUrl(PATH, 'edit'));
  await expect(page.getByRole('button', { name: 'Move or resize Sales by region' })).toBeVisible();
  await axe(page, 'edit mode');
});

test('a keyboard-only edit session moves, resizes and annotates a widget, and it survives a reload', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', (e) => errors.push(e.message));
  const saved = await serve(page);
  await page.goto(dashboardUrl(PATH, 'edit'));
  await expect(page.locator('[data-chart-summary]')).toBeVisible();

  // move the chart one column right, then one row taller, with the keyboard only
  await tabTo(page, '[data-move-handle="sales"]');
  await page.keyboard.press('ArrowRight');
  await expect(page.getByTestId('arrange-status')).toHaveText('Sales by region moved to column 2, row 4.');
  await page.keyboard.press('Shift+ArrowDown');
  await expect(page.getByTestId('arrange-status')).toHaveText('Sales by region is now 8 columns wide and 9 rows high.');

  // its menu, then Annotations…, then a note
  await page.keyboard.press('Tab');
  await expect(page.locator(':focus')).toHaveAttribute('aria-label', /Sales by region/);
  await page.keyboard.press('Enter');
  const item = page.getByRole('menuitem', { name: 'Annotations…' });
  await expect(item).toBeVisible();
  // arrow down to it, giving the menu time to take focus (on a slow machine 20 quick presses could all miss)
  const focused = () => item.evaluate((el) => el === document.activeElement || el.contains(document.activeElement));
  await expect
    .poll(async () => (await focused()) || (await page.keyboard.press('ArrowDown'), false), { timeout: 10_000, intervals: [100] })
    .toBe(true);
  await page.keyboard.press('Enter');
  const dialog = page.getByRole('dialog', { name: 'Annotations: Sales by region' });
  await expect(dialog).toBeVisible();
  await tabTo(page, 'button', 'Note');
  await page.keyboard.press('Enter');
  await tabTo(page, 'textarea');
  await page.keyboard.type('NA leads');
  await tabTo(page, 'button', 'Done');
  await page.keyboard.press('Enter');
  await expect(dialog).toBeHidden();
  await expect(page.locator('[data-callout]')).toHaveText('NA leads');

  // colour-blind-safe chart colours for the whole dashboard, from the theme menu
  await page.getByRole('button', { name: 'Theme' }).focus();
  await page.keyboard.press('Enter');
  const safe = page.getByRole('menuitemcheckbox', { name: 'Chart colours: Colour-blind safe' }).or(page.getByRole('menuitem', { name: 'Chart colours: Colour-blind safe' }));
  await expect(safe).toBeVisible();
  // arrow down to it, waiting for the menu to take focus; fails here, not at the save, if focus never gets there
  const onSafe = () => safe.evaluate((el) => el === document.activeElement || el.contains(document.activeElement));
  await expect
    .poll(async () => (await onSafe()) || (await page.keyboard.press('ArrowDown'), false), { timeout: 10_000, intervals: [100], message: 'focus never reached the colour-blind item' })
    .toBe(true);
  await page.keyboard.press('Enter');
  await expect(safe).toBeHidden();
  // the choice took: the item is ticked when the menu opens again (opened with the mouse: this only checks)
  await page.getByRole('button', { name: 'Theme' }).click();
  await expect(safe).toBeVisible();
  await expect(safe.locator('svg.lucide-check')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(safe).toBeHidden();

  // save with the keyboard
  await page.keyboard.press('Control+s');
  await expect.poll(() => saved.length).toBe(2);
  const spec = JSON.parse(saved[1]);
  expect(spec.pages[0].layouts.lg.find((it: { i: string }) => it.i === 'sales')).toMatchObject({ x: 1, w: 8, h: 9 });
  expect(spec.palette).toBe('colorblind');
  expect(spec.widgets.find((w: { id: string }) => w.id === 'sales').annotations).toMatchObject([{ kind: 'callout', text: 'NA leads' }]);

  await page.reload();
  await expect(page.locator('[data-callout]')).toHaveText('NA leads');
  expect(errors).toEqual([]);
});

test('a save straight after a menu pick, in the same moment, keeps the pick (CWBA-813)', async ({ page }) => {
  const saved = await serve(page);
  await page.goto(dashboardUrl(PATH, 'edit'));
  await expect(page.locator('[data-chart-summary]')).toBeVisible();
  await page.getByRole('button', { name: 'Theme' }).click();
  const safe = page.getByRole('menuitem', { name: 'Chart colours: Colour-blind safe' });
  await expect(safe).toBeVisible();
  // pick the item and press Ctrl+S in one task, with no time for the page to catch up in between
  await safe.evaluate((el) => {
    (el as HTMLElement).click();
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 's', ctrlKey: true, bubbles: true, cancelable: true }));
  });
  await expect.poll(() => saved.length).toBe(2);
  expect(JSON.parse(saved[1]).palette).toBe('colorblind');
});
