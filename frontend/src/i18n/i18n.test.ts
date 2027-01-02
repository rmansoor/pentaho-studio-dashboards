/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it } from 'vitest';
import { missingTexts, placeholderMismatches, pseudo, resetLanguage, type Catalog } from '@studio/common/lib/i18n';
import { buildersTexts } from './builders';
import { dashboardTexts } from './dashboard';
import { widgetsTexts } from './widgets';
import * as deBuilders from './de/builders';
import * as deDashboard from './de/dashboard';
import * as deWidgets from './de/widgets';
import * as esBuilders from './es/builders';
import * as esDashboard from './es/dashboard';
import * as esWidgets from './es/widgets';
import * as frBuilders from './fr/builders';
import * as frDashboard from './fr/dashboard';
import * as frWidgets from './fr/widgets';
import * as zhBuilders from './zh-CN/builders';
import * as zhDashboard from './zh-CN/dashboard';
import * as zhWidgets from './zh-CN/widgets';

/* CWBA-54: every Studio Dashboards text in every language, with the English one's placeholders. */

const AREAS = { dashboard: dashboardTexts, widgets: widgetsTexts, builders: buildersTexts };
const LANGUAGES = ['de', 'es', 'fr', 'it', 'ja', 'ko', 'nl', 'pt-BR', 'zh-CN', 'zh-TW'];

afterEach(() => resetLanguage('en'));

describe('Studio Dashboards texts (CWBA-54)', () => {
  for (const [area, t] of Object.entries(AREAS)) {
    for (const language of LANGUAGES) {
      it(`${area} has every text in ${language}, with the same placeholders`, () => {
        const other = t.others[language] as Catalog | undefined;
        expect(other).toBeDefined();
        expect(missingTexts(t.en, other!)).toEqual([]);
        expect(placeholderMismatches(t.en, other!)).toEqual([]);
      });
    }
  }

  it('marks every machine translation as not reviewed', () => {
    const files = [deBuilders, deDashboard, deWidgets, esBuilders, esDashboard, esWidgets, frBuilders, frDashboard, frWidgets, zhBuilders, zhDashboard, zhWidgets];
    for (const f of files) expect(f.reviewed).toBe(false);
  });

  it('uses typographic apostrophes in translations', () => {
    const leaves = (c: Catalog): string[] => Object.values(c).flatMap((v) => (typeof v === 'string' ? [v] : leaves(v)));
    for (const t of Object.values(AREAS)) {
      for (const language of LANGUAGES) expect(leaves(t.others[language]!).filter((s) => s.includes("'"))).toEqual([]);
    }
  });

  it('shows the pseudo-locale made from English', () => {
    resetLanguage('qps');
    expect(dashboardTexts('pages.add')).toBe(pseudo('Add page'));
    expect(dashboardTexts('toast.added', { title: 'Sales' })).toBe(pseudo('“{title}” added. Save the dashboard to keep it.').replace('{title}', 'Sales'));
    expect(dashboardTexts('sheet.apply', { count: 2 })).toContain('2');
  });

  it('switches language at once, and falls back to English for languages without texts', () => {
    resetLanguage('fr-FR');
    expect(dashboardTexts('pages.add')).toBe('Ajouter une page');
    expect(dashboardTexts('sheet.apply', { count: 1 })).toBe('Appliquer 1 modification');
    resetLanguage('sv');
    expect(dashboardTexts('pages.add')).toBe('Add page');
  });

  it('counts with plurals in English', () => {
    expect(dashboardTexts('applyBar.text', { count: 1 })).toBe('1 filter change not applied yet');
    expect(dashboardTexts('applyBar.text', { count: 3 })).toBe('3 filter changes not applied yet');
  });
});
