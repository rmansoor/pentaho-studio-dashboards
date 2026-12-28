/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, test } from '@playwright/test';
import { dashboardUrl, json, mockServer, on } from './harness';

/*
 * CWBA-794, in the browser with a pretend server: a region map of Germany and a point map draw from mocked data. Only
 * Germany's region file is fetched, from the plugin itself, and only when its map is drawn; nothing goes outside.
 */
const PATH = '/home/admin/Maps.xboard';
const FILE_API = '/pentaho/plugin/studio-dashboards/api/file';
const MODEL_CHART = '/pentaho/plugin/studio-dashboards/api/builder/model-chart';
const src = { domain: 'orders.xmi', model: 'M', modelName: 'Orders' };
const dim = (column: string) => ({ column, category: 'c1', caption: column, dataType: 'STRING' });
const measure = (column: string, agg = 'SUM') => ({ column, category: 'c1', caption: column, dataType: 'NUMERIC', agg });
const chart = (view: string, dims: string[], measures: ReturnType<typeof measure>[], options = {}) => ({
  version: 1, kind: 'modelChart', title: view, source: src, dimensions: dims.map(dim), measures, filters: [], limit: 1000, view,
  encoding: { x: dims[0] }, options: { legend: 'none', dataLabels: false, palette: 'studio', ...options },
});
const regions = chart('regionmap', ['STATE'], [measure('SALES')], { mapCountry: 'DE' });
const points = chart('pointmap', ['CITY'], [measure('LAT', 'AVERAGE'), measure('LON', 'AVERAGE'), measure('SALES')]);
const widget = (id: string, title: string, spec: unknown) => ({ id, type: 'analysis', title, showTitle: true, query: { kind: 'chart', spec } });
const dashboard = (withMaps: boolean) => ({
  version: 2, kind: 'dashboard', title: 'Maps', theme: 'light', rowHeight: 40,
  pages: [{ id: 'p1', title: 'Page 1', layouts: { lg: withMaps ? [{ i: 'r', x: 0, y: 0, w: 6, h: 8 }, { i: 'p', x: 6, y: 0, w: 6, h: 8 }] : [{ i: 't', x: 0, y: 0, w: 6, h: 3 }] } }],
  widgets: withMaps ? [widget('r', 'Sales by state', regions), widget('p', 'Sales by city', points)] : [{ id: 't', type: 'text', title: 'Note', showTitle: true, text: 'No maps here' }],
  parameters: [],
});
const m = (u: string, c: string) => ({ u, c, l: '', h: '', d: 0 });
const byState = { columns: [[m('m:SALES:SUM', 'SALES')]], rows: [[m('STATE=DE-BY', 'DE-BY')], [m('STATE=Hesse', 'Hesse')]], cells: [[[50, '50']], [[20, '20']]] };
const byCity = {
  columns: [[m('m:LAT:AVERAGE', 'LAT')], [m('m:LON:AVERAGE', 'LON')], [m('m:SALES:SUM', 'SALES')]],
  rows: [[m('CITY=Berlin', 'Berlin')], [m('CITY=Lima', 'Lima')]],
  cells: [[[52.5, '52.5'], [13.4, '13.4'], [900, '900']], [[-12, '-12'], [-77, '-77'], [100, '100']]],
};

for (const withMaps of [true, false]) {
  test(withMaps ? 'a region map and a point map draw, fetching only Germany’s regions' : 'a dashboard without maps fetches no map data', async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', (e) => errors.push(e.message));
    const outside: string[] = [];
    page.on('request', (r) => !r.url().startsWith('http://studio.test/') && !r.url().startsWith('data:') && outside.push(r.url()));
    const server = await mockServer(page);
    server.handlers.push(
      on('GET', FILE_API, (route) => route.fulfill({ body: JSON.stringify(dashboard(withMaps)), contentType: 'text/plain' })),
      on('POST', MODEL_CHART, (route) => json(route, route.request().postDataJSON().query.spec.view === 'pointmap' ? byCity : byState)),
    );
    const assets: string[] = [];
    page.on('request', (r) => assets.push(new URL(r.url()).pathname.split('/').pop()!));
    await page.goto(dashboardUrl(PATH, 'view'));
    if (withMaps) {
      await expect(page.locator('[data-widget-id="r"] canvas').first()).toBeVisible();
      await expect(page.locator('[data-widget-id="p"] canvas').first()).toBeVisible();
      await expect.poll(() => assets.filter((a) => /^[A-Z]{2}-[\w-]+\.js$/.test(a))).toEqual([expect.stringMatching(/^DE-/)]);
    } else {
      await expect(page.getByText('No maps here')).toBeVisible();
      await page.waitForTimeout(500);
      expect(assets.filter((a) => /^[A-Z]{2}-[\w-]+\.js$/.test(a))).toEqual([]);
    }
    expect(outside).toEqual([]);
    expect(errors).toEqual([]);
  });
}
