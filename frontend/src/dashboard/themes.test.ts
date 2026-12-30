/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { contrast, fontStack, isBuiltInTheme, resolveTheme, themeId, themeStyle, type BrandTheme } from './themes';

/* CWBA-166: brand themes on the Helix tokens. */

const ACME: BrandTheme = { id: 'acme', name: 'Acme', font: 'Georgia', colors: { accent: '#0e7490', bg: '#fafafa' }, logo: 'data:image/png;base64,AAAA' };

describe('brand themes (CWBA-166)', () => {
  it('puts the colours on the Helix tokens and makes the missing accents from the accent', () => {
    const s = themeStyle(ACME) as Record<string, string>;
    expect(s['--hx-accent']).toBe('#0e7490');
    expect(s['--hx-bg']).toBe('#fafafa');
    expect(s['--hx-accent-hover']).toContain('color-mix(in srgb, #0e7490');
    expect(s['--hx-accent-soft']).toContain('#0e7490 14%');
    expect(s['--hx-surface']).toBeUndefined();
    expect(s.fontFamily).toBe('"Georgia", Georgia, "Times New Roman", serif');
    expect((themeStyle({ ...ACME, dark: true, font: undefined }) as Record<string, string>).colorScheme).toBe('dark');
  });

  it('resolves built-in, brand and taken-away themes', () => {
    expect(resolveTheme('light', [ACME])).toEqual({ className: '', style: {} });
    expect(resolveTheme('ocean', [ACME]).className).toBe('theme-ocean');
    const brand = resolveTheme('acme', [ACME]);
    expect(brand.theme?.name).toBe('Acme');
    expect(brand.className).toBe('');
    expect(resolveTheme('acme', [{ ...ACME, dark: true }]).className).toBe('theme-dark');
    // the list not loaded yet, or the theme taken away: light
    expect(resolveTheme('acme', undefined)).toEqual({ className: '', style: {} });
    expect(resolveTheme('gone', [ACME]).theme).toBeUndefined();
    expect(isBuiltInTheme('slate')).toBe(true);
    expect(isBuiltInTheme('acme')).toBe(false);
  });

  it('makes an id from the name that is new and never a built-in one', () => {
    expect(themeId('Acme Corp!', [])).toBe('acme-corp');
    expect(themeId('Acme Corp', ['acme-corp', 'acme-corp-2'])).toBe('acme-corp-3');
    expect(themeId('Dark', [])).toBe('dark-brand');
    expect(themeId('Ñandú', [])).toBe('nandu');
    expect(themeId('***', [])).toBe('theme');
  });

  it('measures contrast as WCAG does, and names font stacks', () => {
    expect(contrast('#000000', '#ffffff')).toBeCloseTo(21, 0);
    expect(contrast('#3451d1', '#ffffff')).toBeGreaterThan(4.5);
    expect(contrast('#ffcc00', '#ffffff')).toBeLessThan(4.5);
    expect(fontStack('system-ui')).toBe('system-ui, sans-serif');
    expect(fontStack('Courier New')).toContain('monospace');
    expect(fontStack('Arial')).toBe('"Arial", system-ui, sans-serif');
  });
});

describe('brand theme text on the accent (CWBA-1390)', () => {
  it('takes white or the dark ink, whichever contrasts more with the accent', async () => {
    const { accentInk, contrast, themeStyle } = await import('./themes');
    expect(accentInk('#1d4ed8')).toBe('#ffffff'); // a dark blue
    expect(accentInk('#facc15')).toBe('#0f1230'); // a yellow
    for (const a of ['#1d4ed8', '#facc15', '#7c3aed', '#22c55e', '#0e7490']) expect(contrast(a, accentInk(a))).toBeGreaterThanOrEqual(4.5);
    const style = themeStyle({ id: 'b', name: 'B', colors: { accent: '#facc15' } } as never) as Record<string, string>;
    expect(style['--hx-accent-ink']).toBe('#0f1230');
  });
});
