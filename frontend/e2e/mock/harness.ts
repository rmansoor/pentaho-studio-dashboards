/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { readFileSync, existsSync } from 'node:fs';
import { extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { Page, Route } from '@playwright/test';

/*
 * A pretend Pentaho server for browser tests that need no server: the built app (npm run build, dist/) is served at
 * the address Pentaho serves it from, and every /pentaho request is answered here. Tests add the answers they need;
 * anything else gets 404, so a test sees exactly the requests it expects.
 */
export const ORIGIN = 'http://studio.test';
const DIST = fileURLToPath(new URL('../../dist/', import.meta.url));
const WEB = '/pentaho/content/studio-dashboards/resources/web/';
const TYPES: Record<string, string> = { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html', '.svg': 'image/svg+xml', '.json': 'application/json', '.woff2': 'font/woff2', '.png': 'image/png' };

export type Handler = (route: Route, url: URL) => Promise<boolean | void> | boolean | void;

/** A repository path as Pentaho writes it in /api/repos addresses. */
export const repoId = (path: string) => encodeURIComponent(':' + path.split('/').filter(Boolean).join(':')).replace(/%3A/g, ':');
export const dashboardUrl = (path: string, mode: 'edit' | 'view' = 'edit') => `${ORIGIN}/pentaho/api/repos/${repoId(path)}/xboard.${mode}`;

export interface MockServer {
  /** Answers tried in order before the built-in ones; return true when handled. */
  handlers: Handler[];
  /** Every request to /pentaho, as "METHOD pathname?query". */
  requests: string[];
}

export async function mockServer(page: Page): Promise<MockServer> {
  if (!existsSync(join(DIST, 'index.html'))) throw new Error('Build the app first: npm run build');
  const server: MockServer = { handlers: [], requests: [] };
  await page.route(`${ORIGIN}/**`, async (route) => {
    const url = new URL(route.request().url());
    const method = route.request().method();
    if (!url.pathname.startsWith(WEB)) server.requests.push(`${method} ${url.pathname}${url.search}`);
    for (const h of server.handlers) if (await h(route, url)) return;
    // the app itself
    if (url.pathname.startsWith(WEB)) {
      const file = join(DIST, decodeURIComponent(url.pathname.slice(WEB.length)) || 'index.html');
      if (existsSync(file)) return route.fulfill({ body: readFileSync(file), contentType: TYPES[extname(file)] ?? 'application/octet-stream' });
      return route.fulfill({ status: 404 });
    }
    if (/^\/pentaho\/api\/repos\/.+\/xboard\.(edit|view)$/.test(url.pathname) || url.pathname.endsWith('/dashboards.new')) {
      return route.fulfill({ body: readFileSync(join(DIST, 'index.html')), contentType: 'text/html' });
    }
    if (url.pathname === '/pentaho/api/csrf/token') return route.fulfill({ status: 204 });
    if (url.pathname === '/pentaho/api/session/userName') return route.fulfill({ body: 'admin', contentType: 'text/plain' });
    if (url.pathname === '/pentaho/api/authorization/action/isauthorized') return route.fulfill({ body: 'true', contentType: 'text/plain' });
    return route.fulfill({ status: 404, body: '{}', contentType: 'application/json' });
  });
  return server;
}

/** A handler for one address (pathname, without query) and method. */
export function on(method: string, pathname: string, answer: (route: Route, url: URL) => Promise<void> | void): Handler {
  return async (route, url) => {
    if (route.request().method() !== method || url.pathname !== pathname) return false;
    await answer(route, url);
    return true;
  };
}
export const json = (route: Route, body: unknown, status = 200) => route.fulfill({ status, body: JSON.stringify(body), contentType: 'application/json' });
