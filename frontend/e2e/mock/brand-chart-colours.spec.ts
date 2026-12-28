/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test, type Page } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-796 in the browser with a pretend server: a dashboard showing a brand theme with chart colours draws its charts
 * in them, unless the dashboard picks a palette.
 */
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const THEMES_API = '/pentaho/plugin/studio-dashboards/api/themes';
const MODEL_CHART = '/pentaho/plugin/studio-dashboards/api/builder/model-chart';
// colours no built-in palette has
const BRAND = ['#c71585', '#00ced1'];
const ACME = { id: 'acme', name: 'Acme', colors: { accent: '#0e7490' }, chart: BRAND };

const spec = {
  version: 1, kind: 'modelChart', title: 'Sales', source: { domain: 'orders.xmi', model: 'M', modelName: 'Orders' },
  dimensions: [{ column: 'REGION', category: 'c1', caption: 'Region', dataType: 'STRING' }],
  measures: [{ column: 'SALES', category: 'c1', caption: 'Sales', dataType: 'NUMERIC', agg: 'SUM' }],
  filters: [], limit: 1000, view: 'column', encoding: { x: 'REGION' }, options: { legend: 'none', dataLabels: false, palette: 'studio' },
};
const board = (palette?: string) => ({
  version: 2, kind: 'dashboard', title: 'Brand', theme: 'acme', rowHeight: 40, ...(palette ? { palette } : {}),
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: [{ i: 'c', x: 0, y: 0, w: 8, h: 8 }] } }],
  widgets: [{ id: 'c', type: 'analysis', title: 'Sales by region', showTitle: true, query: { kind: 'chart', spec } }],
  parameters: [],
});
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const cells = { columns: [[m('m:SALES:SUM', 'Sales')]], rows: [[m('REGION=East', 'East')], [m('REGION=West', 'West')]], cells: [[[50, '50']], [[80, '80']]] };

/** Whether the chart's canvas has pixels of this colour. */
const painted = (page: Page, hex: string) =>
  page.locator('[data-widget-id="c"] canvas').first().evaluate((el, hex) => {
    const c = el as HTMLCanvasElement;
    const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
    const d = c.getContext('2d')!.getImageData(0, 0, c.width, c.height).data;
    let n = 0;
    for (let i = 0; i < d.length; i += 4) if (Math.abs(d[i] - r) < 3 && Math.abs(d[i + 1] - g) < 3 && Math.abs(d[i + 2] - b) < 3) n++;
    return n > 50;
  }, hex);

for (const palette of [undefined, 'colorblind']) {
  test(palette ? 'a palette the dashboard picks wins over the brand colours' : 'charts use the brand theme’s chart colours', async ({ page }) => {
    const server = await mockServer(page);
    server.handlers.push(
      on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(board(palette)), contentType: 'text/plain' })),
      on('GET', THEMES_API, (route) => json(route, { themes: [ACME], admin: false })),
      on('POST', MODEL_CHART, (route) => json(route, cells)),
    );
    await page.goto(dashboardUrl('/public/Brand.xboard', 'view'));
    await expect(page.locator('[data-widget-id="c"] canvas').first()).toBeVisible();
    if (palette) {
      // Okabe–Ito's first colour
      await expect.poll(() => painted(page, '#0072b2')).toBe(true);
      expect(await painted(page, BRAND[0])).toBe(false);
    } else {
      await expect.poll(() => painted(page, BRAND[0])).toBe(true);
      expect(await painted(page, '#2f6fde')).toBe(false);
    }
  });
}
