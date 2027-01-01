/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { contrast, fontStack, isBuiltInTheme, resolveTheme, themeId, themeStyle, type BrandTheme, companyTheme } from './themes';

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

// CWBA-1492 (BR-14): the Company theme, from the server's published brand (GET /api/helix/brand)
describe('the Company theme (CWBA-1492)', () => {
  const ACME = {
    schema: 1, isDefault: false, name: 'Acme Analytics', shortName: 'Acme', font: 'Georgia', css: '/pentaho/api/helix/brand.css?v=1',
    colors: { light: { accent: '#0b6e4f', bg: '#f6f8f7', surface: '#ffffff', fg: '#10201a', border: '#d5ded9', rail: '#0e1714' }, dark: { accent: '#4fc79b' }, chart: ['#0b6e4f', '#e07a5f'] },
    logos: { mark: '/pentaho/api/helix/brand/assets/aa.png', wordmarkLight: '/pentaho/api/helix/brand/assets/bb.png', wordmarkDark: null },
  };

  it('takes the brand’s light colours, chart colours, font and word mark, named after the brand', () => {
    const c = companyTheme(ACME)!;
    expect(c).toEqual({
      id: 'company', name: 'Acme Analytics', font: 'Georgia', logo: '/pentaho/api/helix/brand/assets/bb.png',
      colors: { accent: '#0b6e4f', bg: '#f6f8f7', surface: '#ffffff', fg: '#10201a', border: '#d5ded9' }, chart: ['#0b6e4f', '#e07a5f'],
    });
  });

  it('falls back to the mark, leaves out a font Dashboards can’t show, and is none for the Helix default', () => {
    const c = companyTheme({ ...ACME, font: 'Comic Sans', logos: { mark: '/pentaho/api/helix/brand/assets/aa.png', wordmarkLight: null } })!;
    expect(c.logo).toBe('/pentaho/api/helix/brand/assets/aa.png');
    expect(c.font).toBeUndefined();
    expect(companyTheme({ ...ACME, isDefault: true })).toBeNull();
    expect(companyTheme(null)).toBeNull();
    expect(companyTheme({ ...ACME, colors: null })).toBeNull();
    // a logo from another site is not shown
    expect(companyTheme({ ...ACME, logos: { wordmarkLight: 'https://evil.example/x.png' } })!.logo).toBeUndefined();
  });

  it('is what a company dashboard shows, and light when the server has no brand', () => {
    const c = companyTheme(ACME)!;
    const on = resolveTheme('company', [], c);
    expect(on.theme).toEqual(c);
    expect(on.style).toMatchObject({ '--hx-accent': '#0b6e4f' });
    expect(resolveTheme('company', [], null)).toEqual({ className: '', style: {} });
  });

  it('keeps its id for itself', () => {
    expect(themeId('Company', [])).toBe('company-brand');
  });
});
