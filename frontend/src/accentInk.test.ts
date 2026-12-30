/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';

/*
 * CWBA-1390: text on the accent colour uses text-accent-ink, which the Helix theme sets for light and dark (white on
 * the light theme's accent is fine; in dark mode it is 2.8:1). Hard-coded white on the accent must not come back.
 */
const sources = import.meta.glob<string>(['./**/*.{ts,tsx}', '!./**/*.{test,spec}.{ts,tsx}'], { query: '?raw', import: 'default', eager: true });

describe('text on the accent (CWBA-1390)', () => {
  it('is never hard-coded white', () => {
    const white = /['"`][^'"`\n]*(\bbg-accent\b[^'"`\n]*\btext-white\b|\btext-white\b[^'"`\n]*\bbg-accent\b)/;
    expect(Object.keys(sources).length).toBeGreaterThan(10);
    const found = Object.entries(sources).flatMap(([file, text]) => text.split('\n').flatMap((line, i) => (white.test(line) ? [`${file}:${i + 1}`] : [])));
    expect(found).toEqual([]);
  });
});
