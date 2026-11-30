import { describe, expect, it } from 'vitest';
import type { DashboardParameter, DashboardWidget, PromptSource } from '@studio/common/lib/types';
import { narrowedMembersMdx, narrowingFor, narrowingProblem, pruneSelection } from './cascade';
import { newDashboard, setDependsOn } from './spec';

const olap = (level: string, hierarchy: string, cube = 'SteelWheelsSales'): PromptSource => ({ type: 'olap', catalog: 'SteelWheels', cube, level, hierarchy });
const meta = (column: string, model = 'orders'): PromptSource => ({ type: 'meta', domain: 'steel-wheels/metadata.xmi', model, column, category: 'c' });
const prompt = (id: string, parameter: string, source: PromptSource): DashboardWidget => ({ id, type: 'prompt', title: id, showTitle: true, prompt: { parameter, control: 'dropdown', multi: true, source } });
const param = (name: string, dependsOn?: string[]): DashboardParameter => ({ name, label: name, type: 'members', defaults: [], ...(dependsOn ? { dependsOn } : {}) });

const TERR = olap('[Markets].[Territory]', '[Markets]');
const COUNTRY = olap('[Markets].[Country]', '[Markets]');
const LINE = olap('[Product].[Line]', '[Product]');
const CUSTOMER = olap('[Customers].[Customer]', '[Customers]');

describe('narrowingProblem', () => {
  it('allows levels of the same cube and columns of the same model', () => {
    expect(narrowingProblem(COUNTRY, TERR)).toBeNull();
    expect(narrowingProblem(meta('CITY'), meta('COUNTRY'))).toBeNull();
  });

  it('explains every pairing it cannot narrow', () => {
    expect(narrowingProblem(COUNTRY, olap('[Markets].[Territory]', '[Markets]', 'Other'))).toMatch(/same cube/);
    expect(narrowingProblem(COUNTRY, meta('TERRITORY'))).toMatch(/same cube/);
    expect(narrowingProblem(meta('CITY'), meta('COUNTRY', 'customers'))).toMatch(/same report model/);
    expect(narrowingProblem(COUNTRY, COUNTRY)).toMatch(/same level/);
    expect(narrowingProblem({ type: 'static', values: ['a'] }, TERR)).toMatch(/fixed list/);
    expect(narrowingProblem(COUNTRY, undefined)).toMatch(/No filter/);
  });
});

describe('narrowingFor', () => {
  const spec = {
    widgets: [prompt('w1', 'territory', TERR), prompt('w2', 'country', COUNTRY), prompt('w3', 'line', LINE), prompt('w4', 'city', meta('CITY')), prompt('w5', 'mcountry', meta('COUNTRY'))],
    parameters: [param('territory'), param('country', ['territory']), param('line'), param('customer', ['territory', 'line', 'mcountry']), param('city', ['mcountry', 'territory'])],
  };

  it('does nothing while the parents are on All', () => {
    expect(narrowingFor(spec, 'country', COUNTRY, {})).toEqual({ kind: 'none', ignored: [] });
  });

  it('collects the members of OLAP parents with their hierarchies', () => {
    const n = narrowingFor(spec, 'customer', CUSTOMER, { territory: [{ u: '[Markets].[APAC]', c: 'APAC' }], line: [{ u: '[Product].[Trains]', c: 'Trains' }] });
    expect(n).toEqual({
      kind: 'olap',
      parents: [{ hierarchy: '[Markets]', members: ['[Markets].[APAC]'] }, { hierarchy: '[Product]', members: ['[Product].[Trains]'] }],
      ignored: ['mcountry'],
    });
  });

  it('turns report-model parents into IN filters and reports parents from elsewhere as ignored', () => {
    const n = narrowingFor(spec, 'city', meta('CITY'), { mcountry: [{ u: 'France', c: 'France' }, { u: 'Spain', c: 'Spain' }], territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] });
    expect(n).toEqual({ kind: 'meta', filters: [{ column: 'COUNTRY', op: 'IN', values: ['France', 'Spain'] }], ignored: ['territory'] });
  });

  it('skips parent values that are not member unique names (a value clicked in a report)', () => {
    expect(narrowingFor(spec, 'country', COUNTRY, { territory: [{ u: 'APAC', c: 'APAC' }] }).kind).toBe('none');
  });
});

describe('narrowedMembersMdx', () => {
  it('puts other hierarchies in the slicer, crossed', () => {
    expect(narrowedMembersMdx('SteelWheelsSales', '[Customers].[Customer]', '[Customers]', [
      { hierarchy: '[Markets]', members: ['[Markets].[Japan]'] },
      { hierarchy: '[Product]', members: ['[Product].[Trains]', '[Product].[Ships]'] },
    ])).toBe(
      'SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY {[Customers].[Customer].Members} ON ROWS FROM [SteelWheelsSales] WHERE CrossJoin({[Markets].[Japan]}, {[Product].[Trains], [Product].[Ships]})',
    );
  });

  it('uses Exists for the child’s own hierarchy (Mondrian refuses it in the slicer) and for repeated hierarchies', () => {
    expect(narrowedMembersMdx('SteelWheelsSales', '[Markets].[Country]', '[Markets]', [{ hierarchy: '[Markets]', members: ['[Markets].[APAC]'] }])).toBe(
      'SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY Exists({[Markets].[Country].Members}, {[Markets].[APAC]}) ON ROWS FROM [SteelWheelsSales]',
    );
    expect(narrowedMembersMdx('C]x', '[Customers].[Customer]', '[Customers]', [
      { hierarchy: '[Markets]', members: ['[Markets].[EMEA]'] },
      { hierarchy: '[Markets]', members: ['[Markets].[EMEA].[France]'] },
    ])).toBe('SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY {[Customers].[Customer].Members} ON ROWS FROM [C]]x] WHERE Exists({[Markets].[EMEA]}, {[Markets].[EMEA].[France]})');
  });
});

describe('search and pruneSelection', () => {
  it('adds a case-insensitive caption search and a Head limit', () => {
    expect(narrowedMembersMdx('SteelWheelsSales', '[Markets].[Country]', '[Markets]', [{ hierarchy: '[Product]', members: ['[Product].[Trains]'] }], { search: 'Fr"a', hierarchy: '[Markets]' }, 51)).toBe(
      'SELECT {[Measures].DefaultMember} ON COLUMNS, NON EMPTY Head(Filter({[Markets].[Country].Members}, InStr(LCase([Markets].CurrentMember.Caption), "fr""a") > 0), 51) ON ROWS FROM [SteelWheelsSales] WHERE {[Product].[Trains]}',
    );
  });

  it('drops choices the narrowed list no longer offers, and keeps the same array otherwise', () => {
    const cur = [{ u: '[Markets].[APAC].[Japan]', c: 'Japan' }, { u: '[Markets].[EMEA].[France]', c: 'France' }];
    expect(pruneSelection(cur, [{ u: '[Markets].[EMEA].[France]', c: 'France' }])).toEqual([cur[1]]);
    expect(pruneSelection(cur, cur)).toBe(cur);
    const none: { u: string; c: string }[] = [];
    expect(pruneSelection(none, [])).toBe(none);
  });
});

describe('setDependsOn', () => {
  it('stores, de-duplicates, ignores self-references and clears', () => {
    const d = { ...newDashboard(), parameters: [param('territory'), param('country')] };
    const s = setDependsOn(d, 'country', ['territory', 'territory', 'country']);
    expect(s.parameters[1].dependsOn).toEqual(['territory']);
    expect(setDependsOn(s, 'country', ['territory'])).toBe(s);
    expect(setDependsOn(s, 'country', []).parameters[1]).not.toHaveProperty('dependsOn');
  });
});
