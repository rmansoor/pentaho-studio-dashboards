/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { newSpec } from '@studio/common/analyzer/fields';
import type { LevelMeta, MeasureMeta } from '@studio/common/lib/types';
import { applyDrop } from './cubeDrop';

const months = { uniqueName: '[Time].[Months]', caption: 'Months' } as LevelMeta;
const territory = { uniqueName: '[Markets].[Territory]', caption: 'Territory' } as LevelMeta;
const sales = { uniqueName: '[Measures].[Sales]', caption: 'Sales' } as MeasureMeta;
const qty = { uniqueName: '[Measures].[Quantity]', caption: 'Quantity' } as MeasureMeta;
const base = newSpec('SteelWheels', 'SteelWheelsSales', 'S');

describe('chart builder: dropping fields (CWBA-303)', () => {
  it('puts levels on rows or columns and measures in Measures, once each', () => {
    let s = applyDrop(base, { from: 'list', kind: 'level', level: months, hierarchy: '[Time]' }, 'rows').spec;
    s = applyDrop(s, { from: 'list', kind: 'level', level: territory, hierarchy: '[Markets]' }, 'columns').spec;
    s = applyDrop(s, { from: 'list', kind: 'measure', measure: sales }, 'measures').spec;
    s = applyDrop(s, { from: 'list', kind: 'measure', measure: sales }, 'measures').spec;
    expect(s.rows.map((l) => l.level)).toEqual(['[Time].[Months]']);
    expect(s.columns.map((l) => l.level)).toEqual(['[Markets].[Territory]']);
    expect(s.measures.map((m) => m.base)).toEqual(['[Measures].[Sales]']);
  });

  it('refuses the wrong zone with a reason, and points filters at the dashboard', () => {
    expect(applyDrop(base, { from: 'list', kind: 'level', level: months, hierarchy: '[Time]' }, 'measures').message).toMatch(/rows or columns/);
    expect(applyDrop(base, { from: 'list', kind: 'measure', measure: sales }, 'rows').message).toMatch(/Measures zone/);
    expect(applyDrop(base, { from: 'list', kind: 'level', level: months, hierarchy: '[Time]' }, 'filters').message).toMatch(/dashboard’s filters/);
  });

  it('moves a level between axes and reorders measures', () => {
    let s = applyDrop(base, { from: 'list', kind: 'level', level: months, hierarchy: '[Time]' }, 'rows').spec;
    s = applyDrop(s, { from: 'rows', kind: 'level', index: 0 }, 'columns').spec;
    expect(s.rows).toEqual([]);
    expect(s.columns.map((l) => l.level)).toEqual(['[Time].[Months]']);
    s = applyDrop(applyDrop(s, { from: 'list', kind: 'measure', measure: sales }, 'measures').spec, { from: 'list', kind: 'measure', measure: qty }, 'measures').spec;
    s = applyDrop(s, { from: 'measures', kind: 'measure', index: 1 }, 'measures', 0).spec;
    expect(s.measures.map((m) => m.base)).toEqual(['[Measures].[Quantity]', '[Measures].[Sales]']);
  });
});
