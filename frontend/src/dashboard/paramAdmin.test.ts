/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardSpec } from '@studio/common/lib/types';
import { addParam, isUnused, nameProblem, paramUsage, removeParams, renameParam, renameProblem, sameValues, setParamDefaults, setParamLabel, unusedParams, usageText } from './paramAdmin';
import { TERRITORY, dashboard, widget } from './testFixtures';

const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA' };
const spec: DashboardSpec = {
  ...dashboard(
    [
      widget({ id: 'f', type: 'prompt', title: 'Territory', prompt: { parameter: 'territory', control: 'dropdown', multi: false, source: { type: 'static', values: [] } } }),
      widget({ id: 'c', type: 'prompt', title: 'Country', prompt: { parameter: 'country', control: 'dropdown', multi: false, source: { type: 'static', values: [] } } }),
      widget({ id: 'a', type: 'analysis', title: 'Sales in {territory}', bindings: [{ parameter: 'territory', target: TERRITORY }], linkParameter: 'territory' }),
      widget({ id: 't', type: 'text', title: 'Note', text: 'Showing {territory} for {period}' }),
      widget({ id: 's', type: 'prompt', title: 'Price', prompt: { parameter: 'price', control: 'scenario', multi: false, source: { type: 'static', values: [] } } }),
    ],
    [
      { name: 'territory', label: 'territory', type: 'members', defaults: [] },
      { name: 'country', label: 'Country', type: 'members', defaults: [], dependsOn: ['territory'] },
      { name: 'period', label: 'Period', type: 'dateRange', defaults: [] },
      { name: 'price', label: 'Price', type: 'scenario', defaults: [] },
      { name: 'old', label: 'Old', type: 'members', defaults: [] },
    ],
  ),
  time: { parameter: 'period' },
};

describe('parameter usage (CWBA-198)', () => {
  it('finds every place a parameter is used', () => {
    const u = paramUsage(spec, 'territory');
    expect(u.setBy.map((w) => w.id)).toEqual(['f']);
    expect(u.listens.map((w) => w.id)).toEqual(['a']);
    expect(u.clicks.map((w) => w.id)).toEqual(['a']);
    expect(u.shows.map((w) => w.id)).toEqual(['a', 't']);
    expect(u.narrows).toEqual(['country']);
    expect(usageText(u)).toBe('set by “Territory”; set by clicking “Sales in {territory}”; filters “Sales in {territory}”; shown in “Sales in {territory}”, “Note”; narrows country');
    expect(paramUsage(spec, 'period').period).toBe(true);
    expect(isUnused(paramUsage(spec, 'old'))).toBe(true);
    expect(usageText(paramUsage(spec, 'old'))).toBe('Not used');
    expect(unusedParams(spec)).toEqual(['old']);
  });
});

describe('editing parameters', () => {
  it('renames everywhere the dashboard names it', () => {
    const r = renameParam(spec, 'territory', 'region');
    expect(r.parameters.map((p) => p.name)).toEqual(['region', 'country', 'period', 'price', 'old']);
    expect(r.parameters[1].dependsOn).toEqual(['region']);
    const w = Object.fromEntries(r.widgets.map((x) => [x.id, x]));
    expect(w.f.prompt?.parameter).toBe('region');
    expect(w.a.bindings?.[0].parameter).toBe('region');
    expect(w.a.linkParameter).toBe('region');
    expect(w.a.title).toBe('Sales in {region}');
    expect(w.t.text).toBe('Showing {region} for {period}');
    expect(paramUsage(r, 'territory').listens).toEqual([]);
    expect(renameParam(spec, 'period', 'when').time?.parameter).toBe('when');
    // a Pentaho content widget it is passed to (CWBA-200)
    const withContent = { ...spec, widgets: [...spec.widgets, widget({ id: 'r', type: 'embed', title: 'Report', path: '/r.prpt', contentParams: [{ parameter: 'territory', name: 'sMarket' }] })] };
    expect(usageText(paramUsage(withContent, 'territory'))).toContain('passed on by “Report”');
    expect(renameParam(withContent, 'territory', 'region').widgets.at(-1)?.contentParams).toEqual([{ parameter: 'region', name: 'sMarket' }]);
    // carried to a linked dashboard (CWBA-155)
    const withLink = { ...spec, widgets: [...spec.widgets, widget({ id: 'l', type: 'analysis', title: 'Map', clickOpen: { path: '/d.xboard', parameter: 'country', carry: ['territory'] } })] };
    expect(isUnused(paramUsage({ ...withLink, parameters: [...withLink.parameters] }, 'territory'))).toBe(false);
    expect(renameParam(withLink, 'territory', 'region').widgets.at(-1)?.clickOpen).toEqual({ path: '/d.xboard', parameter: 'country', carry: ['region'] });
  });

  it('refuses bad names, taken names and renaming a what-if value', () => {
    expect(nameProblem(spec, 'my region')).toMatch(/no spaces/);
    expect(nameProblem(spec, '1st')).toMatch(/starting with a letter/);
    expect(nameProblem(spec, 'Country')).toMatch(/Another parameter/);
    expect(nameProblem(spec, 'Territory', 'territory')).toBeNull();
    expect(renameProblem(spec, 'price', 'cost')).toMatch(/formulas/);
    expect(() => renameParam(spec, 'territory', 'country')).toThrow(/Another parameter/);
    expect(renameParam(spec, 'territory', 'territory')).toBe(spec);
  });

  it('sets labels and defaults, adds, and removes only unused parameters', () => {
    let s = setParamLabel(spec, 'territory', '  Sales   territory ');
    expect(s.parameters[0].label).toBe('Sales territory');
    expect(setParamLabel(s, 'territory', '   ').parameters[0].label).toBe('territory');
    s = setParamDefaults(s, 'territory', [EMEA]);
    expect(s.parameters[0].defaults).toEqual([EMEA]);
    expect(sameValues(s.parameters[0].defaults, [EMEA])).toBe(true);
    expect(sameValues([], [EMEA])).toBe(false);
    s = addParam(s, 'channel', 'Channel');
    expect(s.parameters.at(-1)).toEqual({ name: 'channel', label: 'Channel', type: 'members', defaults: [] });
    expect(() => addParam(s, 'channel')).toThrow();
    s = removeParams(s, ['old', 'territory', 'channel']);
    expect(s.parameters.map((p) => p.name)).toEqual(['territory', 'country', 'period', 'price']);
    expect(removeParams(s, ['territory'])).toBe(s);
  });
});
