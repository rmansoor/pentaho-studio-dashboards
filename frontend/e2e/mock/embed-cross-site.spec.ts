/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { expect, test, type BrowserContext } from '@playwright/test';

/*
 * CWBA-715: a dashboard in a site on another domain, with a token instead of the session. The host page uses the
 * real <studio-dashboard> (public/sdk) and the server's real embed page (backend/.../embed/app.js); the server's
 * answers are pretend. The server's own checks are in EmbedResourceTest.
 */
const SITE = 'https://portal.example.test';
const EVIL = 'https://evil.example.test';
const HELIX = 'https://helix.example.test';
const EMBED = `${HELIX}/pentaho/plugin/studio-dashboards/api/embed/`;
const read = (rel: string) => readFileSync(fileURLToPath(new URL(rel, import.meta.url)), 'utf8');
const SDK = read('../../public/sdk/studio-dashboard.js');
const APP_JS = read('../../../backend/src/main/resources/com/crosswalkdata/studio/dashboards/embed/app.js');
const APP_CSS = read('../../../backend/src/main/resources/com/crosswalkdata/studio/dashboards/embed/app.css');

/** What EmbedResource.viewReply sends: the same page and policy. */
const VIEW = '<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Dashboard</title><link rel="stylesheet" href="app.css"></head>'
  + '<body><main id="helix-embed" aria-busy="true"><p class="status" role="status">Loading…</p></main><script src="app.js"></script></body></html>';
const VIEW_CSP = `default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' blob:; object-src blob:; frame-src blob:; base-uri 'none'; form-action 'none'; frame-ancestors ${SITE}`;

/** A stand-in for the consent window: Allow posts the launch token, with the nonce, to the opener's site only. */
const CONSENT = `<!doctype html><button id="allow">Allow</button><script>
  var q = new URLSearchParams(location.search);
  document.getElementById('allow').onclick = function () {
    window.opener.postMessage({ type: 'helix-embed-launch', token: 'LAUNCH-1', nonce: q.get('nonce') }, q.get('origin'));
    window.close();
  };</script>`;

const host = (origin: string, body: string) => `<!doctype html><html><head><script src="${origin}/sdk.js"></script></head><body>${body}</body></html>`;
const html = (body: string, headers: Record<string, string> = {}) => ({ body, contentType: 'text/html', headers });

async function pretend(context: BrowserContext) {
  const seen: { method: string; url: string; headers: Record<string, string> }[] = [];
  await context.route(/^https:\/\/(portal|evil|helix)\.example\.test\//, async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    seen.push({ method: req.method(), url: req.url(), headers: await req.allHeaders() });
    if (url.pathname === '/sdk.js') return route.fulfill({ body: SDK, contentType: 'text/javascript' });
    if (url.origin === SITE && url.pathname === '/') {
      return route.fulfill(html(host(SITE, `<studio-dashboard mode="token" server="${HELIX}/pentaho" path="/public/Sales.xboard" height="400px"></studio-dashboard>`)));
    }
    if (url.origin === EVIL && url.pathname === '/') return route.fulfill(html(`<iframe id="f" src="${EMBED}view"></iframe>`));
    if (url.href.startsWith(EMBED + 'authorize?')) return route.fulfill(html(CONSENT, { 'X-Frame-Options': 'DENY' }));
    if (url.href === EMBED + 'view') return route.fulfill(html(VIEW, { 'Content-Security-Policy': VIEW_CSP }));
    if (url.href === EMBED + 'app.js') return route.fulfill({ body: APP_JS, contentType: 'text/javascript' });
    if (url.href === EMBED + 'app.css') return route.fulfill({ body: APP_CSS, contentType: 'text/css' });
    if (url.href === EMBED + 'session' && req.method() === 'POST') {
      return route.fulfill({ body: JSON.stringify({ token: 'VIEW-1', expiresIn: 600, title: 'Sales', origin: SITE }), contentType: 'application/json' });
    }
    if (url.href === EMBED + 'dashboard' && req.method() === 'POST') return route.fulfill({ body: '%PDF-1.4\n%%EOF\n', contentType: 'application/pdf' });
    return route.fulfill({ status: 404 });
  });
  return seen;
}

test('a site on another domain shows a dashboard after the user allows it', async ({ context, page }) => {
  const seen = await pretend(context);
  await page.goto(SITE + '/');
  const popupOpened = page.waitForEvent('popup');
  await page.getByRole('button', { name: 'Show the dashboard' }).click();
  const popup = await popupOpened;
  const authorize = new URL(popup.url());
  expect(authorize.searchParams.get('origin')).toBe(SITE);
  expect(authorize.searchParams.get('path')).toBe('/public/Sales.xboard');
  // Allow closes the consent window at once, which can end Playwright's click before it returns (CWBA-1100):
  // the click counts when the window closed, and any other failure still fails the test
  const closed = popup.waitForEvent('close');
  await popup.getByRole('button', { name: 'Allow' }).click().catch((e: Error) => {
    if (!popup.isClosed()) throw e;
  });
  await closed;

  const frame = page.frameLocator('studio-dashboard iframe');
  await expect(frame.locator('object.pdf')).toHaveAttribute('data', /^blob:https:\/\/helix\.example\.test\//);
  await expect(frame.getByRole('button', { name: 'Refresh' })).toBeVisible();

  const session = seen.find((s) => s.url === EMBED + 'session')!;
  expect(session.headers['x-helix-embed']).toBe('LAUNCH-1');
  expect(session.headers['x-helix-embed-parent']).toBe(SITE);
  expect(session.headers['origin']).toBe(HELIX);
  expect(session.headers['cookie']).toBeUndefined();
  const dashboard = seen.find((s) => s.url === EMBED + 'dashboard')!;
  expect(dashboard.headers['x-helix-embed']).toBe('VIEW-1');
  // no token ever travels in an address
  for (const s of seen) expect(s.url).not.toMatch(/LAUNCH-1|VIEW-1/);
});

test('a site that may not frame the view gets nothing to run', async ({ context, page }) => {
  const seen = await pretend(context);
  await page.goto(EVIL + '/');
  await page.waitForTimeout(500);
  // the browser refuses the frame (frame-ancestors), so the embed page's script never loads
  expect(seen.some((s) => s.url === EMBED + 'app.js')).toBe(false);
  expect(seen.some((s) => s.url === EMBED + 'session')).toBe(false);
});
