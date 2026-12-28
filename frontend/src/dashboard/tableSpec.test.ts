/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { MetaModel, ReportFilter } from '@studio/common/lib/types';
import { startingReport, withDashboardFilters } from './builder';
import {
  TABLE_CAP, addColumn, addFilter, addGroup, aggregationsFor, fieldsOf, moveColumn, parseValues, removeColumn, removeGroup, setColumn, setFilter,
  setRowLimit, tableProblem,
} from './tableSpec';

const MODEL = {
  domain: 'sales.xmi',
  model: 'MODEL_1',
  name: 'Sales',
  categories: [
    { id: 'c1', name: 'Orders', columns: [
      { id: 'REGION', name: 'Region', dataType: 'STRING' },
      { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' },
      { id: 'ORDERED', name: 'Ordered', dataType: 'DATE' },
    ] },
  ],
} as unknown as MetaModel;
const F = fieldsOf(MODEL);
const f = (id: string) => F.find((x) => x.id === id)!;
const empty = { ...startingReport(MODEL, 'Sales'), columns: [] };

describe('table builder: editing a table (CWBA-300)', () => {
  it('adds columns once, from the model, in order; moves and removes them', () => {
    let s = addColumn(addColumn(empty, f('REGION')), f('AMOUNT'));
    expect(addColumn(s, f('REGION')).columns).toHaveLength(2);
    expect(s.columns.map((c) => [c.column, c.category, c.dataType])).toEqual([['REGION', 'c1', 'STRING'], ['AMOUNT', 'c1', 'NUMERIC']]);
    expect(s.columns[1].summary).toBe('SUM');
    s = moveColumn(s, s.columns[1].id, -1);
    expect(s.columns.map((c) => c.column)).toEqual(['AMOUNT', 'REGION']);
    expect(moveColumn(s, s.columns[0].id, -1)).toBe(s);
    expect(removeColumn(s, s.columns[0].id).columns.map((c) => c.column)).toEqual(['REGION']);
  });

  it('offers sums and averages only on numbers, and sorts on one column at a time', () => {
    expect(aggregationsFor('STRING')).not.toContain('SUM');
    expect(aggregationsFor('NUMERIC')).toContain('AVERAGE');
    let s = addColumn(addColumn(empty, f('REGION')), f('AMOUNT'));
    expect(setColumn(s, s.columns[0].id, { aggregation: 'SUM' })).toBe(s);
    s = setColumn(s, s.columns[1].id, { aggregation: 'SUM', sort: 'DESC' });
    s = setColumn(s, s.columns[0].id, { sort: 'ASC' });
    expect(s.columns.map((c) => c.sort)).toEqual(['ASC', undefined]);
  });

  it('groups by a field (taking it out of the columns) and filters on any field', () => {
    let s = addGroup(addColumn(addColumn(empty, f('REGION')), f('AMOUNT')), f('REGION'));
    expect(s.groups.map((g) => g.column)).toEqual(['REGION']);
    expect(s.columns.map((c) => c.column)).toEqual(['AMOUNT']);
    expect(removeGroup(s, s.groups[0].id).groups).toEqual([]);
    s = addFilter(s, f('ORDERED'));
    expect(s.filters[0]).toMatchObject({ column: 'ORDERED', dataType: 'DATE', values: [] });
    expect(tableProblem(s)).toMatch(/Ordered a value/);
    s = setFilter(s, s.filters[0].id, { op: 'GTE', values: parseValues(' 2004-01-01 , ,') });
    expect(s.filters[0].values).toEqual(['2004-01-01']);
    expect(tableProblem(s)).toBeNull();
    expect(tableProblem(empty)).toMatch(/at least one column/);
  });

  it('keeps the row limit within the server’s cap', () => {
    expect(setRowLimit(empty, 999999).options.rowLimit).toBe(TABLE_CAP);
    expect(setRowLimit(empty, 0).options.rowLimit).toBe(1);
    expect(setRowLimit(empty, Number('x')).options.rowLimit).toBe(TABLE_CAP);
  });

  it('lets the dashboard’s filter replace the table’s own on the same column', () => {
    const own: ReportFilter = { id: 'f1', column: 'REGION', category: 'c1', caption: 'Region', dataType: 'STRING', op: 'IN', values: ['NA'] };
    const other: ReportFilter = { ...own, id: 'f2', column: 'AMOUNT', op: 'GT', values: ['10'] };
    const dash: ReportFilter = { ...own, id: 'p-region', values: ['EMEA'] };
    const s = { ...empty, filters: [own, other] };
    expect(withDashboardFilters(s, [dash]).filters.map((x) => x.id)).toEqual(['f2']);
    expect(withDashboardFilters(s, []).filters).toHaveLength(2);
  });
});
