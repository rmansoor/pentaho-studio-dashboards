/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { MetaModel } from '@studio/common/lib/types';
import { FIELD_MIME, modelShape, readDragged, startFromField, suggestViews } from './fieldStart';
import { META } from './testFixtures';

const MODEL = {
  domain: 'orders.xmi', model: 'M', name: 'Orders',
  categories: [{ id: 'c1', name: 'Orders', columns: [
    { id: 'REGION', name: 'Region', dataType: 'STRING' },
    { id: 'ORDERED', name: 'Ordered', dataType: 'DATE' },
    { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' },
  ] }],
} as unknown as MetaModel;

describe('chart suggestions (CWBA-306)', () => {
  it('suggests from the fields, as the story says', () => {
    expect(suggestViews({ dims: [{ date: true }], measures: 1 })[0]).toBe('line');
    expect(suggestViews({ dims: [{ date: false }], measures: 1 })[0]).toBe('column');
    expect(suggestViews({ dims: [{ date: false }], measures: 2 })[0]).toBe('scatter');
    expect(suggestViews({ dims: [], measures: 2 })[0]).toBe('scatter');
    expect(suggestViews({ dims: [], measures: 1 })[0]).toBe('kpi');
    expect(suggestViews({ dims: [{ date: false }, { date: false }], measures: 1 })[0]).toBe('stackedColumn');
    expect(suggestViews({ dims: [{ date: true }, { date: false }], measures: 1 })[0]).toBe('stackedArea');
    expect(suggestViews({ dims: [{ date: false }], measures: 0 })).toEqual([]);
    expect(suggestViews({ dims: [{ date: false }], measures: 1 }).length).toBeLessThanOrEqual(4);
  });

  it('reads a model chart’s shape in drawing order', () => {
    const { query } = startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'ORDERED' }, { model: MODEL });
    expect(query.kind === 'chart' && modelShape(query.spec)).toEqual({ dims: [{ date: true }], measures: 1 });
  });
});

describe('drag a field to start a widget (CWBA-306)', () => {
  it('starts a model chart from a column: the first number by it, a date as a line', () => {
    const date = startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'ORDERED', dataset: { id: 'orders', name: 'Orders' } }, { model: MODEL });
    expect(date.title).toBe('Amount by ordered');
    expect(date.query).toMatchObject({ kind: 'chart', dataset: { id: 'orders' }, spec: { view: 'line', encoding: { x: 'ORDERED' }, measures: [{ column: 'AMOUNT', agg: 'SUM' }] } });
    const text = startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'REGION' }, { model: MODEL });
    expect(text.query).toMatchObject({ spec: { view: 'column' } });
    // a number: summed by the first text column
    const num = startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'AMOUNT' }, { model: MODEL });
    expect(num.query).toMatchObject({ spec: { dimensions: [{ column: 'REGION' }], measures: [{ column: 'AMOUNT', agg: 'SUM' }] } });
    // no numbers at all: a count of rows
    const names = { ...MODEL, categories: [{ ...MODEL.categories[0], columns: MODEL.categories[0].columns.filter((c) => c.id !== 'AMOUNT') }] } as MetaModel;
    expect(startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'REGION' }, { model: names }).query).toMatchObject({ spec: { measures: [{ agg: 'COUNT' }] } });
    expect(() => startFromField({ kind: 'column', domain: 'orders.xmi', model: 'M', column: 'SSN' }, { model: MODEL })).toThrow(/isn’t in the model/);
  });

  it('starts a cube chart from a level, and a KPI tile from a measure', () => {
    const level = META.dimensions[0].hierarchies[0].levels[0];
    const byLevel = startFromField({ kind: 'level', catalog: META.catalog, cube: META.cube, level: level.uniqueName }, { cube: META });
    expect(byLevel.query.kind).toBe('analysis');
    expect(byLevel.query.kind === 'analysis' && byLevel.query.spec.rows.map((r) => r.level)).toEqual([level.uniqueName]);
    const m = META.measures[0];
    const tile = startFromField({ kind: 'measure', catalog: META.catalog, cube: META.cube, measure: m.uniqueName }, { cube: META });
    expect(tile.query).toMatchObject({ kind: 'analysis', spec: { view: 'kpi', rows: [] } });
    expect(() => startFromField({ kind: 'level', catalog: 'x', cube: 'y', level: 'z' }, {})).toThrow(/cube couldn’t be read/);
  });

  it('takes only its own drags', () => {
    const ev = (data: Record<string, string>) => ({ dataTransfer: { getData: (k: string) => data[k] ?? '' } }) as unknown as Event;
    expect(readDragged(ev({ [FIELD_MIME]: JSON.stringify({ kind: 'column', domain: 'd', model: 'm', column: 'c' }) }))).toMatchObject({ kind: 'column' });
    expect(readDragged(ev({ 'text/plain': 'hello' }))).toBeNull();
    expect(readDragged(ev({ [FIELD_MIME]: '{not json' }))).toBeNull();
    expect(readDragged(ev({ [FIELD_MIME]: JSON.stringify({ kind: 'sql', sql: 'drop table x' }) }))).toBeNull();
  });
});
