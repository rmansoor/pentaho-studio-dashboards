/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { App } from './App';

vi.mock('./dashboard/DashboardApp', () => ({ DashboardApp: () => <main>page</main> }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn(async () => new Response('en_US')));
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const bar = () => host.querySelector('nav[aria-label="Helix console"]');
const show = async () => {
  await act(async () => root.render(<App />));
  await vi.waitFor(() => expect(host.querySelector('main')).not.toBeNull());
};

it('leads back to the console when the page is open on its own (CWBA-387)', async () => {
  await show();
  expect(bar()?.querySelector('a')?.getAttribute('href')).toBe('/pentaho/console/home');
});

it('shows no bar inside the console, which has its own', async () => {
  vi.spyOn(window, 'parent', 'get').mockReturnValue({} as Window);
  await show();
  expect(bar()).toBeNull();
});
