/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { chartExtrasFor, paramNumber } from './chartExtras';

/* CWBA-168: a chart widget's forecast, targets and the dashboard's events, as the chart draws them. */

const events = [{ id: 'e1', at: '2026-03', label: 'Price change' }];

describe('chart extras for a widget (CWBA-168)', () => {
  it('reads a number parameter as a target', () => {
    expect(paramNumber({ Goal: [{ u: '1500', c: '1,500' }] }, 'Goal')).toBe(1500);
    expect(paramNumber({ Goal: [{ u: '', c: '42' }] }, 'Goal')).toBe(42);
    expect(paramNumber({ Goal: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] }, 'Goal')).toBeNull();
    expect(paramNumber({}, 'Goal')).toBeNull();
  });

  it('resolves forecast, references and events, leaving out what has no value', () => {
    const widget = {
      chartExtras: {
        forecast: { periods: 3, season: 12 },
        references: [
          { id: 'r1', label: 'Target', parameter: 'Goal' },
          { id: 'r2', label: 'Floor', value: 100, to: 200, color: '#0072b2' },
          { id: 'r3', label: 'Gone', parameter: 'Missing' },
        ],
      },
    };
    expect(chartExtrasFor(widget, { events }, { Goal: [{ u: '900', c: '900' }] })).toEqual({
      forecast: { periods: 3, season: 12 },
      references: [{ label: 'Target', value: 900, to: undefined, color: undefined }, { label: 'Floor', value: 100, to: 200, color: '#0072b2' }],
      events: [{ at: '2026-03', label: 'Price change' }],
    });
    // a widget can hide the events; nothing at all gives nothing
    expect(chartExtrasFor({ chartExtras: { events: false } }, { events }, {})).toBeUndefined();
    expect(chartExtrasFor({}, undefined, {})).toBeUndefined();
    expect(chartExtrasFor({ chartExtras: { forecast: { periods: 0 } } }, {}, {})).toBeUndefined();
    expect(chartExtrasFor({}, { events }, {})?.events).toHaveLength(1);
  });
});
