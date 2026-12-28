/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useMemo } from 'react';
import { regionMapCountries } from '@studio/common/lib/geo';
import { currentLanguage } from '@studio/common/lib/i18n';
import { buildersTexts as t } from '../i18n/builders';

/** The country a region map shows (CWBA-794): every country there are regions for, named in the user's language. */
export function MapCountrySelect({ value, onChange, className }: { value: string | undefined; onChange: (cc: string | undefined) => void; className?: string }) {
  const countries = useMemo(() => {
    let names: Intl.DisplayNames | null = null;
    try {
      names = new Intl.DisplayNames([currentLanguage()], { type: 'region' });
    } catch {
      names = null;
    }
    return regionMapCountries()
      .map((cc) => ({ cc, name: names?.of(cc) ?? cc }))
      .sort((a, b) => a.name.localeCompare(b.name));
  }, []);
  return (
    <label className="block text-xs">
      {t('chart.mapCountry')}
      <select className={className} value={value ?? ''} onChange={(e) => onChange(e.target.value || undefined)}>
        <option value="">{t('chart.mapCountryPick')}</option>
        {countries.map((c) => <option key={c.cc} value={c.cc}>{c.name}</option>)}
      </select>
    </label>
  );
}
