import { describe, expect, it, vi } from 'vitest';
import type { MetaModel, OlapMember } from '@studio/common/lib/types';
import { META } from './testFixtures';
import { AnswerError, buildWidget, cubeCatalog, fileStem, modelCatalog, toAnalysis, toReport, type MetaAnswer, type OlapAnswer } from './assistant';

const TERRITORIES: OlapMember[] = ['APAC', 'EMEA', 'Japan', 'NA'].map((t) => ({ u: `[Markets].[${t}]`, c: t, l: '[Markets].[Territory]', h: '[Markets]', d: 1 }));
const members = async () => TERRITORIES;
const answer = (over: Partial<OlapAnswer> = {}): OlapAnswer => ({
  title: 'Sales by territory', problem: null, chart: 'stackedColumn', rows: ['[Time].[Quarters]'], columns: ['[Markets].[Territory]'],
  measures: ['[Measures].[Sales]'], filters: [], latest: { level: '[Time].[Quarters]', count: 4 }, top: null, ...over,
});
const MODEL: MetaModel = {
  domain: 'steel-wheels', model: 'BV_ORDERS', name: 'Orders',
  categories: [
    { id: 'CUST', name: 'Customer', columns: [{ id: 'COUNTRY', category: 'CUST', name: 'Country', dataType: 'STRING', defaultAggregation: 'NONE', aggregations: ['NONE'] }] },
    { id: 'FACT', name: 'Orders', columns: [{ id: 'TOTAL', category: 'FACT', name: 'Total', dataType: 'NUMERIC', defaultAggregation: 'SUM', aggregations: ['SUM'] }] },
  ],
};

describe('natural-language widget builder (CWBA-151)', () => {
  it('describes a cube by names only: levels below All with their date formats, and measures', () => {
    const c = cubeCatalog(META);
    expect(c.kind).toBe('olap');
    if (c.kind !== 'olap') return;
    expect(c.levels.map((l) => l.u)).toEqual(['[Markets].[Territory]', '[Time].[Years]', '[Time].[Quarters]', '[Time].[Months]']);
    expect(c.levels.find((l) => l.u === '[Time].[Quarters]')).toMatchObject({ caption: 'Time › Quarters', dateFormat: "[yyyy].['QTR'q]" });
    expect(c.measures).toEqual([{ u: '[Measures].[Sales]', caption: 'Sales' }, { u: '[Measures].[Quantity]', caption: 'Quantity' }]);
    expect(modelCatalog(MODEL)).toEqual({ kind: 'meta', domain: 'steel-wheels', model: 'BV_ORDERS', columns: [{ id: 'COUNTRY', category: 'CUST', caption: 'Country', dataType: 'STRING' }, { id: 'TOTAL', category: 'FACT', caption: 'Total', dataType: 'NUMERIC' }] });
  });

  it('turns "the last 4 quarters" into the latest periods with data, and "top 5" into a top filter', async () => {
    const spec = await toAnalysis(answer({ top: { level: '[Markets].[Territory]', count: 5, measure: '[Measures].[Quantity]', bottom: false } }), META, members);
    expect(spec.view).toBe('stackedColumn');
    expect(spec.rows).toEqual([{ level: '[Time].[Quarters]', hierarchy: '[Time]', caption: 'Quarters' }]);
    expect(spec.measures).toEqual([{ id: 'm1', kind: 'base', base: '[Measures].[Sales]', caption: 'Sales' }]);
    expect(spec.filters).toEqual([
      { id: 'a-latest', kind: 'lastN', level: '[Time].[Quarters]', hierarchy: '[Time]', caption: 'Quarters', from: 'last', count: 4, measure: '[Measures].[Sales]' },
      { id: 'a-top', kind: 'topN', level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory', mode: 'top', count: 5, measure: '[Measures].[Quantity]' },
    ]);
  });

  it('finds members by the name people use, and says which exist when one is wrong', async () => {
    const spec = await toAnalysis(answer({ latest: null, filters: [{ level: '[Markets].[Territory]', members: ['emea', 'Jap'], exclude: true }] }), META, members);
    expect(spec.filters[0]).toMatchObject({ kind: 'members', mode: 'exclude', members: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[Japan]', c: 'Japan' }] });
    await expect(toAnalysis(answer({ filters: [{ level: '[Markets].[Territory]', members: ['Europe'], exclude: false }] }), META, members)).rejects.toThrow(
      'No member named "Europe" on Territory. Its members include: APAC, EMEA, Japan, NA.',
    );
    await expect(toAnalysis(answer({ rows: ['[Time].[Years]'], columns: ['[Time].[Quarters]'] }), META, members)).rejects.toBeInstanceOf(AnswerError);
    await expect(toAnalysis(answer({ measures: [] }), META, members)).rejects.toThrow('measure');
  });

  it('turns a report answer into a report: totals per line, sorted and limited', () => {
    const a: MetaAnswer = { title: 'Top countries', problem: null, columns: [{ column: 'CUST|COUNTRY', aggregation: 'NONE' }, { column: 'FACT|TOTAL', aggregation: 'SUM' }], groups: [], filters: [{ column: 'CUST|COUNTRY', op: 'NOT_EQUAL', values: ['USA'] }], sort: { column: 'FACT|TOTAL', descending: true }, limit: 10 };
    const r = toReport(a, MODEL);
    expect(r.columns.map((c) => [c.column, c.category, c.aggregation, c.summary, c.sort])).toEqual([['COUNTRY', 'CUST', 'NONE', 'NONE', undefined], ['TOTAL', 'FACT', 'SUM', 'SUM', 'DESC']]);
    expect(r.filters[0]).toMatchObject({ column: 'COUNTRY', op: 'NOT_EQUAL', values: ['USA'] });
    expect(r.options.rowLimit).toBe(10);
    expect(() => toReport({ ...a, sort: { column: 'CUST|NOPE', descending: false } }, MODEL)).toThrow(AnswerError);
  });

  it('runs the query, and gives the model one retry with the error, then shows it', async () => {
    const ask = vi.fn()
      .mockResolvedValueOnce(answer({ latest: null, filters: [{ level: '[Markets].[Territory]', members: ['Europe'], exclude: false }] }))
      .mockResolvedValueOnce(answer({ latest: null, filters: [{ level: '[Markets].[Territory]', members: ['EMEA'], exclude: false }] }));
    const runMdx = vi.fn().mockResolvedValue({ rows: [1, 2] });
    const built = await buildWidget('sales for europe', { kind: 'olap', meta: META }, { ask, members, runMdx, runReport: vi.fn() });
    expect(built.kind).toBe('analysis');
    expect(ask).toHaveBeenCalledTimes(2);
    expect(ask.mock.calls[1][0].error).toContain('No member named "Europe"');
    expect(ask.mock.calls[1][0].previous).toBeTruthy();
    expect(runMdx).toHaveBeenCalledTimes(1);
    // the saved document can run on the server (schedules, PDFs)
    expect(built.kind === 'analysis' ? built.spec.exec?.mdx : '').toContain('[Markets].[EMEA]');
    // a query that fails twice
    const failing = vi.fn().mockRejectedValue(new Error('MDX: unknown function'));
    await expect(buildWidget('x', { kind: 'olap', meta: META }, { ask: vi.fn().mockResolvedValue(answer()), members, runMdx: failing, runReport: vi.fn() })).rejects.toThrow(
      "The widget couldn't be built: MDX: unknown function",
    );
  });

  it('reports run through the reporting query', async () => {
    const a: MetaAnswer = { title: 'Totals', problem: 'No margin column.', columns: [{ column: 'FACT|TOTAL', aggregation: 'SUM' }], groups: [], filters: [], sort: null, limit: null };
    const runReport = vi.fn().mockResolvedValue({ rows: [] });
    const built = await buildWidget('totals and margin', { kind: 'meta', model: MODEL }, { ask: vi.fn().mockResolvedValue(a), members, runMdx: vi.fn(), runReport });
    expect(built).toMatchObject({ kind: 'report', problem: 'No margin column.', rows: 0 });
    expect(runReport).toHaveBeenCalledTimes(1);
    expect(built.spec.exec).toBeTruthy();
  });

  it('file names from titles', () => {
    expect(fileStem('Sales: EMEA / APAC?')).toBe('Sales EMEA APAC');
    expect(fileStem('  ')).toBe('Assistant widget');
  });
});
