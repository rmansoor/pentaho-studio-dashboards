/* SPDX-FileCopyrightText: 2027 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, expect, it, vi } from 'vitest';
import { loadBrand, resetBrand } from '@studio/common/lib/brand';
import { dashboardTexts } from './dashboard';

// CWBA-1491 (BR-13): Studio Dashboards' texts name the product through {product} (the server's brand), never "Helix",
// so a white-labelled server shows its own name. Comments may still say Helix.
const FILES = import.meta.glob<string>(['./*.ts', './*/*.ts', '!./**/*.test.ts', '!./index.ts'], { query: '?raw', import: 'default', eager: true });

afterEach(() => {
  resetBrand();
  vi.unstubAllGlobals();
});

it('no text names Helix', () => {
  expect(Object.keys(FILES).length).toBeGreaterThan(5);
  const found: string[] = [];
  for (const [file, source] of Object.entries(FILES)) {
    source.split('\n').forEach((line: string, i: number) => {
      const code = line.replace(/\/\/.*$/, '').replace(/\/\*.*?\*\//g, '');
      for (const m of code.matchAll(/(['"`])((?:\\.|(?!\1).)*)\1/g)) {
        if (/\bHelix\b/.test(m[2]!)) found.push(`${file}:${i + 1}: ${m[2]}`);
      }
    });
  }
  expect(found).toEqual([]);
});

it('names the brand once it is read', async () => {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ schema: 1, isDefault: false, name: 'Acme Analytics', shortName: 'Acme', css: '/pentaho/api/helix/brand.css?v=1' }), { status: 200 })));
  await loadBrand();
  expect(dashboardTexts('query.expired')).toBe('Your Acme Analytics session has expired. Please log in again.');
});
