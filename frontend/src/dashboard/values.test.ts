import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { PromptSource } from '@studio/common/lib/types';

const api = vi.hoisted(() => ({
  members: vi.fn(),
  query: vi.fn(),
  getJson: vi.fn(),
}));
vi.mock('@studio/common/lib/api', () => ({
  olapApi: { members: api.members, query: api.query },
  getJson: api.getJson,
  pluginApi: () => '/pentaho/plugin/studio-reporting/api',
}));

const { fetchPromptValues, visibleChoices } = await import('./values');

const OLAP: PromptSource = { type: 'olap', catalog: 'SteelWheels', cube: 'SteelWheelsSales', level: '[Customers].[Customer]', hierarchy: '[Customers]' };
const META: PromptSource = { type: 'meta', domain: 'steel-wheels/metadata.xmi', model: 'orders', column: 'CITY', category: 'c' };
const NONE = { kind: 'none' as const, ignored: [] };

beforeEach(() => vi.clearAllMocks());

describe('fetchPromptValues', () => {
  it('searches a fixed list in the browser, ignoring case', async () => {
    expect(await fetchPromptValues({ type: 'static', values: ['Ships', 'Trains', 'Planes'] }, NONE, ' AIN ')).toEqual({ values: [{ u: 'Trains', c: 'Trains' }], truncated: false });
  });

  it('asks the members endpoint for a cube level, passing the search and limit, and reports truncation', async () => {
    api.members.mockResolvedValue({ members: [{ u: '[Customers].[Mini Gifts]', c: 'Mini Gifts' }], total: 900, truncated: true });
    const page = await fetchPromptValues(OLAP, NONE, 'mini', 500);
    expect(api.members).toHaveBeenCalledWith('SteelWheels', 'SteelWheelsSales', '[Customers].[Customer]', 'mini', 500);
    expect(page).toEqual({ values: [{ u: '[Customers].[Mini Gifts]', c: 'Mini Gifts' }], truncated: true });
  });

  it('sends no search for an empty text', async () => {
    api.members.mockResolvedValue({ members: [], total: 0, truncated: false });
    await fetchPromptValues(OLAP, NONE, '   ');
    expect(api.members.mock.calls[0][3]).toBeUndefined();
  });

  it('narrowed cube levels search inside the MDX and fetch one extra row to detect truncation', async () => {
    api.query.mockResolvedValue({ rows: [[{ u: 'a', c: 'A' }], [{ u: 'b', c: 'B' }], [{ u: 'c', c: 'C' }]], columns: [], cells: [] });
    const narrowing = { kind: 'olap' as const, parents: [{ hierarchy: '[Markets]', members: ['[Markets].[Japan]'] }], ignored: [] };
    const page = await fetchPromptValues(OLAP, narrowing, 'Toy', 2);
    const mdx: string = api.query.mock.calls[0][1];
    expect(mdx).toContain('Filter({[Customers].[Customer].Members}, InStr(LCase([Customers].CurrentMember.Caption), "toy") > 0)');
    expect(mdx).toContain(', 3) ON ROWS');
    expect(mdx).toContain('WHERE {[Markets].[Japan]}');
    expect(page).toEqual({ values: [{ u: 'a', c: 'A' }, { u: 'b', c: 'B' }], truncated: true });
  });

  it('asks the report values endpoint with search and the narrowing as `where`, dropping nulls', async () => {
    api.getJson.mockResolvedValue({ values: ['Paris', null, 'Nantes'], truncated: false });
    const narrowing = { kind: 'meta' as const, filters: [{ column: 'COUNTRY', op: 'IN' as const, values: ['France'] }], ignored: [] };
    const page = await fetchPromptValues(META, narrowing, 'a', 500);
    const url = new URL(api.getJson.mock.calls[0][0], 'http://x');
    expect(url.pathname).toBe('/pentaho/plugin/studio-reporting/api/meta/values');
    expect(Object.fromEntries(url.searchParams)).toEqual({ domain: 'steel-wheels/metadata.xmi', model: 'orders', column: 'CITY', search: 'a', limit: '500', where: '[{"column":"COUNTRY","values":["France"]}]' });
    expect(page.values.map((v) => v.c)).toEqual(['Paris', 'Nantes']);
  });
});

describe('visibleChoices', () => {
  const vals = (n: number) => Array.from({ length: n }, (_, i) => ({ u: `v${i}`, c: `v${i}` }));

  it('shows at most SHOWN results and counts the rest', () => {
    const { items, hidden } = visibleChoices(vals(250), [], 200);
    expect(items).toHaveLength(200);
    expect(hidden).toBe(50);
  });

  it('keeps chosen values visible first, even when a search or the limit hides them', () => {
    const chosen = [{ u: 'x', c: 'X' }];
    const { items, hidden } = visibleChoices(vals(3), chosen, 2);
    expect(items.map((v) => v.c)).toEqual(['X', 'v0']);
    expect(hidden).toBe(2);
  });

  it('does not repeat a chosen value that is also in the results', () => {
    const { items } = visibleChoices(vals(3), [{ u: 'v1', c: 'v1' }], 10);
    expect(items.map((v) => v.c)).toEqual(['v0', 'v1', 'v2']);
  });

  it('shows every chosen value even when there are more of them than SHOWN', () => {
    expect(visibleChoices([], vals(5), 2).items).toHaveLength(5);
  });
});
