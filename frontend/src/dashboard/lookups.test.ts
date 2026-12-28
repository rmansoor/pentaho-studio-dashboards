/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';

const api = vi.hoisted(() => {
  class ApiError extends Error {
    status: number;
    constructor(status: number, message: string) {
      super(message);
      this.status = status;
    }
  }
  return {
    ApiError,
    olapApi: { members: vi.fn(), query: vi.fn(), drillThrough: vi.fn() },
    metaApi: { query: vi.fn(), values: vi.fn() },
    getJson: vi.fn(),
  };
});
vi.mock('@studio/common/lib/api', () => ({
  ApiError: api.ApiError,
  CONTEXT: '/pentaho',
  olapApi: api.olapApi,
  metaApi: api.metaApi,
  getJson: api.getJson,
  pluginApi: () => '/pentaho/plugin/studio-reporting/api',
}));

const { drillThrough, levelMembers, membersMdx, previewColumnValues } = await import('./lookups');
const { fetchPromptValues } = await import('./values');
const { setPreview } = await import('./preview');

const m = (u: string) => ({ u, c: u.slice(u.lastIndexOf('[') + 1, -1), l: '[Markets].[Country]', h: '[Markets]', d: 1 });

afterEach(() => {
  setPreview(null);
  vi.clearAllMocks();
});

describe('member and value lists in a preview as role (CWBA-164)', () => {
  it('uses the members endpoint normally, and an MDX query (run as the role) in a preview', async () => {
    api.olapApi.members.mockResolvedValue({ members: [m('[Markets].[France]')], total: 1, truncated: false });
    await levelMembers('SteelWheels', 'SteelWheelsSales', '[Markets].[Country]', 'fr', 50);
    expect(api.olapApi.members).toHaveBeenCalledWith('SteelWheels', 'SteelWheelsSales', '[Markets].[Country]', 'fr', 50);
    expect(api.olapApi.query).not.toHaveBeenCalled();

    setPreview({ role: 'Sales EMEA', path: null });
    api.olapApi.query.mockResolvedValue({ columns: [], rows: [[m('[Markets].[France]')], [m('[Markets].[Spain]')], [m('[Markets].[Sweden]')]], cells: [] });
    const r = await levelMembers('SteelWheels', 'SteelWheelsSales', '[Markets].[Country]', 'S"x', 2);
    expect(api.olapApi.members).toHaveBeenCalledTimes(1);
    const mdx = api.olapApi.query.mock.calls[0][1] as string;
    expect(mdx).toBe(
      'SELECT {[Measures].DefaultMember} ON COLUMNS, Head(Filter({[Markets].[Country].Members}, InStr(LCase([Markets].[Country].Hierarchy.CurrentMember.Caption), "s""x") > 0), 3) ON ROWS FROM [SteelWheelsSales]',
    );
    expect(r.members.map((x) => x.u)).toEqual(['[Markets].[France]', '[Markets].[Spain]']);
    expect(r.truncated).toBe(true);
  });

  it('refuses a level name that is not one', () => {
    expect(() => membersMdx('C', '[Markets].[Country]} ON 0 FROM [X]', undefined, 10)).toThrow();
    expect(() => membersMdx('C', 'Markets', undefined, 10)).toThrow();
  });

  it('lists a model column as a distinct query in a preview', async () => {
    api.metaApi.query.mockResolvedValue({ columns: ['c'], rows: [['Lyon'], [null], ['Paris'], ['Rome']], truncated: false });
    const r = await previewColumnValues('d', 'm', 'CITY', 'r', 2);
    expect(api.metaApi.query.mock.calls[0][0]).toEqual({
      domain: 'd',
      model: 'm',
      distinct: true,
      limit: 3,
      columns: [{ column: 'CITY', aggregation: 'NONE' }],
      filters: [{ column: 'CITY', op: 'CONTAINS', values: ['r'], combine: 'AND' }],
      sorts: [{ column: 'CITY', aggregation: 'NONE', dir: 'ASC' }],
    });
    expect(r).toEqual({ values: ['Lyon', 'Paris'], truncated: true });
  });

  it('a filter control never reads the values endpoint (run as the administrator) in a preview', async () => {
    setPreview({ role: 'Sales EMEA', path: null });
    api.metaApi.query.mockResolvedValue({ columns: ['c'], rows: [['Lyon']], truncated: false });
    api.olapApi.query.mockResolvedValue({ columns: [], rows: [[m('[Markets].[France]')]], cells: [] });
    const meta = await fetchPromptValues({ type: 'meta', domain: 'd', model: 'm', column: 'CITY' } as never, { kind: 'none' } as never, '');
    const olap = await fetchPromptValues({ type: 'olap', catalog: 'C', cube: 'K', level: '[Markets].[Country]', hierarchy: '[Markets]' } as never, { kind: 'none' } as never, '');
    expect(meta.values).toEqual([{ u: 'Lyon', c: 'Lyon' }]);
    expect(olap.values).toEqual([{ u: '[Markets].[France]', c: 'France' }]);
    expect(api.getJson).not.toHaveBeenCalled();
    expect(api.olapApi.members).not.toHaveBeenCalled();
  });

  it('refuses detail rows in a preview instead of listing them as the administrator', async () => {
    setPreview({ role: 'Sales EMEA', path: null });
    await expect(drillThrough('C', 'SELECT 1', 10)).rejects.toMatchObject({ status: 501 });
    expect(api.olapApi.drillThrough).not.toHaveBeenCalled();
    setPreview(null);
    api.olapApi.drillThrough.mockResolvedValue({ columns: [], rows: [], truncated: false });
    await drillThrough('C', 'SELECT 1', 10);
    expect(api.olapApi.drillThrough).toHaveBeenCalledTimes(1);
  });
});
