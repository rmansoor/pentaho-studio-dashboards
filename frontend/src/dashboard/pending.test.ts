/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { appliesOnButton, changed, drop, hold, shown } from './pending';
import { dashboard } from './testFixtures';

const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA' };
const APAC = { u: '[Markets].[APAC]', c: 'APAC' };
const Y2005 = { u: '[Time].[2005]', c: '2005' };

describe('filters applied with a button (CWBA-199)', () => {
  it('is a dashboard setting, off by default', () => {
    expect(appliesOnButton(dashboard([]))).toBe(false);
    expect(appliesOnButton({ ...dashboard([]), applyFilters: 'button' })).toBe(true);
  });

  it('holds changes, forgetting one set back to the applied value', () => {
    const applied = { territory: [EMEA], years: [] };
    let p = hold({}, applied, 'territory', [APAC]);
    p = hold(p, applied, 'years', [Y2005]);
    expect(changed(p, applied)).toEqual(['territory', 'years']);
    expect(shown(applied, p)).toEqual({ territory: [APAC], years: [Y2005] });
    p = hold(p, applied, 'territory', [EMEA]);
    expect(p).toEqual({ years: [Y2005] });
    expect(hold(p, applied, 'territory', [EMEA])).toBe(p);
    expect(shown(applied, {})).toBe(applied);
  });

  it('drops a parameter applied at once by a click or a chip', () => {
    const p = { territory: [APAC], years: [Y2005] };
    expect(drop(p, ['territory'])).toEqual({ years: [Y2005] });
    expect(drop(p, ['other'])).toBe(p);
    // once applied, a held value is no longer a change
    expect(changed(p, { territory: [APAC], years: [] })).toEqual(['years']);
  });
});
