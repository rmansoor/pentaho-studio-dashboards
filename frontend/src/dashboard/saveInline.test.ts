/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it, vi } from 'vitest';
import type { MetaModel } from '@studio/common/lib/types';
import { startingReport, startingAnalysis } from './builder';
import { copyHere, copyProblem, saveInlineAs, type SaveDeps } from './saveInline';
import { META } from './testFixtures';

const MODEL = {
  domain: 'sales.xmi', model: 'MODEL_1', name: 'Sales',
  categories: [{ id: 'c1', name: 'Orders', columns: [{ id: 'REGION', name: 'Region', dataType: 'STRING' }, { id: 'AMOUNT', name: 'Amount', dataType: 'NUMERIC' }] }],
} as unknown as MetaModel;
const TABLE = { kind: 'report' as const, spec: startingReport(MODEL, 'Sales') };
const CHART = { kind: 'analysis' as const, spec: startingAnalysis(META, 'Sales by month') };

const deps = (o: Partial<SaveDeps> = {}): SaveDeps & { written: Record<string, string> } => {
  const written: Record<string, string> = {};
  return {
    written,
    canWrite: async () => true,
    exists: async (p) => p in written,
    write: async (p, c) => { written[p] = c; },
    cube: async () => META,
    quickPrpt: async () => false,
    createPrpt: async () => { throw new Error('not with the setting off'); },
    ...o,
  };
};

describe('save an inline widget as a file (CWBA-301)', () => {
  it('writes a table as .xtable with what the server needs to run it, and a chart as .xview', async () => {
    const d = deps();
    expect(await saveInlineAs(TABLE, '/home/suzy/Sales by region', 'Sales by region', d)).toBe('/home/suzy/Sales by region.xtable');
    const table = JSON.parse(d.written['/home/suzy/Sales by region.xtable']);
    expect(table).toMatchObject({ kind: 'report', title: 'Sales by region', domain: 'sales.xmi' });
    expect(table.exec.query.columns.length).toBeGreaterThan(0);
    expect(await saveInlineAs(CHART, '/home/suzy/Trend.xview', 'Trend', d)).toBe('/home/suzy/Trend.xview');
    expect(JSON.parse(d.written['/home/suzy/Trend.xview']).exec.mdx).toContain('SELECT');
    // a wrong extension is corrected to the kind's own
    expect(await saveInlineAs(TABLE, '/home/suzy/x.xview', 'x', d)).toBe('/home/suzy/x.xtable');
  });

  it('asks the server whether the folder is writable, and never overwrites', async () => {
    const canWrite = vi.fn(async (folder: string) => folder.startsWith('/home/suzy'));
    const d = deps({ canWrite });
    await expect(saveInlineAs(TABLE, '/public/Sales.xtable', 'S', d)).rejects.toThrow(/can’t save files in that folder/);
    expect(canWrite).toHaveBeenCalledWith('/public');
    expect(d.written).toEqual({});
    await saveInlineAs(TABLE, '/home/suzy/S.xtable', 'S', d);
    await expect(saveInlineAs(TABLE, '/home/suzy/S.xtable', 'S', d)).rejects.toThrow(/already a file named S.xtable/);
  });
});

describe('make a copy of a file in the dashboard (CWBA-301)', () => {
  it('copies the definition, without the file’s server snapshot', async () => {
    const q = await copyHere('/public/a.xtable', 'report', async () => ({ ...TABLE.spec, exec: { query: {} } }));
    expect(q.kind).toBe('report');
    expect((q.spec as unknown as Record<string, unknown>).exec).toBeUndefined();
    expect(q.spec).toMatchObject({ domain: 'sales.xmi' });
    const c = await copyHere('/public/a.xview', 'analysis', async () => CHART.spec);
    expect(c.kind).toBe('analysis');
  });

  it('refuses what a dashboard table can’t run, as the server would', () => {
    expect(copyProblem('report', { ...TABLE.spec, source: { kind: 'sql' } })).toMatch(/own SQL/);
    expect(copyProblem('report', { ...TABLE.spec, columns: [{ ...TABLE.spec.columns[0], calc: { kind: 'formula' } }] })).toMatch(/calculated/);
    expect(copyProblem('report', { ...TABLE.spec, options: { ...TABLE.spec.options, layout: 'crosstab' } })).toMatch(/crosstab/);
    expect(copyProblem('analysis', { kind: 'analysis' })).toMatch(/couldn’t be read/);
    expect(copyProblem('report', TABLE.spec)).toBeNull();
  });
});

describe('once Quick reports are .prpt files (CWBA-706)', () => {
  it('saves a table as a .prpt made by Studio Reporting, and never an .xtable', async () => {
    const made: { path: string; title: string }[] = [];
    const d = deps({ quickPrpt: async () => true, createPrpt: async (path, spec) => { made.push({ path, title: spec.title }); return path; } });
    expect(await saveInlineAs(TABLE, '/home/suzy/Sales by region', 'Sales by region', d)).toBe('/home/suzy/Sales by region.prpt');
    expect(made).toEqual([{ path: '/home/suzy/Sales by region.prpt', title: 'Sales by region' }]);
    expect(Object.keys(d.written)).toEqual([]);
    // a chart is still an .xview
    expect(await saveInlineAs(CHART, '/home/suzy/Trend', 'Trend', d)).toBe('/home/suzy/Trend.xview');
  });
});
