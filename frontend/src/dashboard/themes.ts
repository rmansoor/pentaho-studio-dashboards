/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { CSSProperties } from 'react';
import { ApiError, CONTEXT, getJson, send } from '@studio/common/lib/api';

/*
 * Brand themes (CWBA-166): an administrator's palette, typography and logo on the Helix (--hx-*) tokens, which any
 * dashboard can choose next to the built-in themes. The dashboard keeps the theme's id in `theme`; the server checks
 * every theme before storing it (BrandThemes.java) and the PDF uses the same list.
 */

export const BUILT_IN_THEMES = ['light', 'dark', 'slate', 'ocean'] as const;
/** CWBA-1492: the theme made from the server's published brand; its id is never an administrator's theme. */
export const COMPANY_THEME = 'company';
export type BuiltInTheme = (typeof BUILT_IN_THEMES)[number];
export const isBuiltInTheme = (id: string): id is BuiltInTheme => (BUILT_IN_THEMES as readonly string[]).includes(id);

export const COLOR_KEYS = ['accent', 'accentHover', 'accentSoft', 'bg', 'surface', 'fg', 'fgMuted', 'border'] as const;
export type ColorKey = (typeof COLOR_KEYS)[number];
/** Fonts the page has or every browser and the PDF can stand in for: none is downloaded. Same list as the server's. */
export const FONTS = ['Plus Jakarta Sans', 'system-ui', 'Arial', 'Helvetica', 'Verdana', 'Georgia', 'Times New Roman', 'Courier New'] as const;
export const MAX_LOGO_BYTES = 150 * 1024;

export interface BrandTheme {
  id: string;
  name: string;
  dark?: boolean;
  font?: (typeof FONTS)[number];
  /** A PNG or JPEG as a data: address. */
  logo?: string;
  colors: { accent: string } & Partial<Record<Exclude<ColorKey, 'accent'>, string>>;
  chart?: string[];
}
export interface BrandThemeList {
  themes: BrandTheme[];
  admin: boolean;
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/themes`;
/** CWBA-1492: the server's published brand, public; null when it can't be read (then there is no Company theme). */
export const brandApi = {
  get: (): Promise<PublicBrand | null> =>
    fetch(`${CONTEXT}/api/helix/brand`, { credentials: 'same-origin', headers: { Accept: 'application/json' } })
      .then((r) => (r.ok ? (r.json() as Promise<PublicBrand>) : null))
      .catch(() => null),
};
export const themesApi = {
  list: () => getJson<BrandThemeList>(url),
  save: async (themes: BrandTheme[]): Promise<BrandThemeList> => {
    const res = await send('PUT', url, { body: JSON.stringify({ themes }), headers: { 'Content-Type': 'application/json', Accept: 'application/json' } });
    const body = (await res.json().catch(() => ({}))) as BrandThemeList & { error?: string };
    if (!res.ok) throw new ApiError(res.status, body.error ?? `${res.status}`);
    return body;
  },
};

const VAR: Record<ColorKey, string> = {
  accent: '--hx-accent',
  accentHover: '--hx-accent-hover',
  accentSoft: '--hx-accent-soft',
  bg: '--hx-bg',
  surface: '--hx-surface',
  fg: '--hx-fg',
  fgMuted: '--hx-fg-muted',
  border: '--hx-border',
};
const FALLBACK: Record<string, string> = { serif: 'Georgia, "Times New Roman", serif', mono: '"Courier New", monospace', sans: 'system-ui, sans-serif' };
export function fontStack(font: string): string {
  const generic = font === 'Georgia' || font === 'Times New Roman' ? FALLBACK.serif : font === 'Courier New' ? FALLBACK.mono : FALLBACK.sans;
  return font === 'system-ui' ? FALLBACK.sans : `"${font}", ${generic}`;
}

/**
 * The style that puts a brand theme on an element: its colours over the Helix tokens (hover and soft accents made
 * from the accent when not given), and its font. Text sizes and spacing stay Studio's own.
 */
export function themeStyle(t: BrandTheme): CSSProperties {
  const style: Record<string, string> = {};
  for (const k of COLOR_KEYS) {
    const c = t.colors[k];
    if (c) style[VAR[k]] = c;
  }
  if (!t.colors.accentHover) style['--hx-accent-hover'] = `color-mix(in srgb, ${t.colors.accent} 80%, ${t.dark ? 'white' : 'black'})`;
  // CWBA-1390: text on the accent: white or the dark ink, whichever reads better on this accent
  if (/^#[0-9a-f]{6}$/i.test(t.colors.accent ?? '')) style['--hx-accent-ink'] = accentInk(t.colors.accent!);
  if (!t.colors.accentSoft) style['--hx-accent-soft'] = `color-mix(in srgb, ${t.colors.accent} ${t.dark ? 28 : 14}%, var(--hx-bg))`;
  if (t.font) {
    style['--font-sans'] = fontStack(t.font);
    style.fontFamily = fontStack(t.font);
  }
  if (t.dark) style.colorScheme = 'dark';
  return style as CSSProperties;
}

/** The public brand (GET /api/helix/brand, brand-v1): what the Company theme is made of. */
export interface PublicBrand {
  isDefault?: boolean;
  name?: string;
  font?: string;
  colors?: { light?: Record<string, string>; chart?: string[] } | null;
  logos?: Record<string, string | null | undefined>;
}

/** The pack's light colours that a dashboard theme has (the pack has no muted text or hover shades). */
const PACK_COLORS = ['accent', 'bg', 'surface', 'fg', 'border'] as const;
const HEX = /^#[0-9a-f]{6}$/i;
/** An image on this server only. */
const onThisServer = (u: string | null | undefined): u is string => !!u && u.startsWith('/') && !u.startsWith('//');

/**
 * CWBA-1492 (BR-14): the Company theme, from the server's published brand: named after it, its light colours, chart
 * colours, font (when Dashboards has it) and light word mark (else its mark). None for the Helix default or no answer.
 * Read live, so a new brand changes every Company dashboard at once; nothing of it is stored in a dashboard.
 */
export function companyTheme(b: PublicBrand | null | undefined): BrandTheme | null {
  if (!b || b.isDefault !== false || !b.name?.trim()) return null;
  const light = b.colors?.light;
  if (!light || !HEX.test(light.accent ?? '')) return null;
  const colors = {} as BrandTheme['colors'];
  for (const k of PACK_COLORS) if (HEX.test(light[k] ?? '')) colors[k] = light[k]!.toLowerCase();
  const theme: BrandTheme = { id: COMPANY_THEME, name: b.name.trim(), colors };
  if ((FONTS as readonly string[]).includes(b.font ?? '')) theme.font = b.font as BrandTheme['font'];
  const logo = [b.logos?.wordmarkLight, b.logos?.mark].find(onThisServer);
  if (logo) theme.logo = logo;
  const chart = (b.colors?.chart ?? []).filter((c) => HEX.test(c)).slice(0, 12).map((c) => c.toLowerCase());
  if (chart.length) theme.chart = chart;
  return theme;
}

/** The theme a dashboard shows: built in, the Company theme, a brand theme from the list, or light when its theme is gone. */
export function resolveTheme(id: string, brand: BrandTheme[] | undefined, company?: BrandTheme | null): { className: string; style: CSSProperties; theme?: BrandTheme } {
  if (isBuiltInTheme(id)) return { className: id === 'light' ? '' : `theme-${id}`, style: {} };
  if (id === COMPANY_THEME) return company ? { className: '', style: themeStyle(company), theme: company } : { className: '', style: {} };
  const theme = brand?.find((t) => t.id === id);
  if (!theme) return { className: '', style: {} };
  return { className: theme.dark ? 'theme-dark' : '', style: themeStyle(theme), theme };
}

/** A new theme's id from its name: lower case letters, digits and dashes, not taken. */
export function themeId(name: string, taken: string[]): string {
  const base = name.toLowerCase().normalize('NFKD').replace(/[\u0300-\u036f]/g, '').replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 32) || 'theme';
  let id = isBuiltInTheme(base) || base === COMPANY_THEME ? `${base}-brand` : base;
  for (let n = 2; taken.includes(id); n++) id = `${base}-${n}`;
  return id;
}

/** WCAG contrast ratio of two #rrggbb colours, to warn when text on the accent would be hard to read. */
export function contrast(a: string, b: string): number {
  const lum = (hex: string) => {
    const [r, g, bl] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((c) => (c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r + 0.7152 * g + 0.0722 * bl;
  };
  const [x, y] = [lum(a), lum(b)].sort((p, q) => q - p);
  return (x + 0.05) / (y + 0.05);
}

/** CWBA-1390: the text colour for an accent: white, or Helix's dark ink when that contrasts more. */
export const ACCENT_INKS = { light: '#ffffff', dark: '#0f1230' } as const;
export const accentInk = (accent: string): string =>
  contrast(accent, ACCENT_INKS.light) >= contrast(accent, ACCENT_INKS.dark) ? ACCENT_INKS.light : ACCENT_INKS.dark;

/** Reads a chosen logo file as a data: address, refusing anything but a PNG or JPEG within the size limit. */
export function readLogo(file: File): Promise<string> {
  if (!/^image\/(png|jpeg)$/.test(file.type)) return Promise.reject(new Error('type'));
  if (file.size > MAX_LOGO_BYTES) return Promise.reject(new Error('size'));
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(String(r.result));
    r.onerror = () => reject(r.error ?? new Error('read'));
    r.readAsDataURL(file);
  });
}
