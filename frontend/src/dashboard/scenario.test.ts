/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { AnalysisSpec } from '@studio/common/lib/types';
import { ANALYSIS, dashboard, widget } from './testFixtures';
import { clampScenario, scenarioExec, scenarioKey, scenarioNumber, scenarioRange, scenarioText, usesScenario, withScenario, withScenarioDefaults } from './scenario';

const FORMULA = '[Measures].[Sales] * (1 + Param("price", 0) / 100)';
const WHATIF: AnalysisSpec = { ...ANALYSIS, measures: [...ANALYSIS.measures, { id: 'p', kind: 'calc', caption: 'Projected sales', expression: FORMULA }] };
const slider = widget({ id: 's', type: 'prompt', prompt: { parameter: 'price', control: 'scenario', multi: false, source: { type: 'static', values: [] }, range: { min: -20, max: 20, step: 0.5 } } });
const price = [{ name: 'price', label: 'Price change %', type: 'scenario' as const, defaults: [{ u: 'n:5', c: '+5' }] }];

describe('what-if parameters (CWBA-148)', () => {
  it('reads one number', () => {
    expect(scenarioNumber([{ u: 'n:-2.5', c: '-2.5' }])).toBe(-2.5);
    expect(scenarioNumber([])).toBeNull();
    expect(scenarioNumber([{ u: '5', c: '5' }])).toBeNull();
    expect(scenarioNumber([{ u: 'n:1', c: '1' }, { u: 'n:2', c: '2' }])).toBeNull();
  });

  it('puts the slider value into the formulas that use it', () => {
    expect(usesScenario(WHATIF)).toBe(true);
    expect(usesScenario(ANALYSIS)).toBe(false);
    const out = withScenario(WHATIF, { price: [{ u: 'n:-3', c: '-3' }] });
    expect(out.measures.at(-1)!.expression).toBe('[Measures].[Sales] * (1 + (-3) / 100)');
    // no number: the formula's own fallback
    expect(withScenario(WHATIF, {}).measures.at(-1)!.expression).toBe('[Measures].[Sales] * (1 + 0 / 100)');
    expect(withScenario(ANALYSIS, { price: [{ u: 'n:1', c: '1' }] })).toBe(ANALYSIS);
  });

  it('keys the query on the values its formulas read only', () => {
    expect(scenarioKey(WHATIF, { price: [{ u: 'n:5', c: '5' }], other: [{ u: 'x', c: 'x' }] })).toBe('price=5');
    expect(scenarioKey(ANALYSIS, { price: [{ u: 'n:5', c: '5' }] })).toBe('');
  });

  it('an unset slider is at the dashboard default', () => {
    const spec = dashboard([slider], price);
    expect(withScenarioDefaults({ price: [] }, spec).price).toEqual([{ u: 'n:5', c: '+5' }]);
    const set = { price: [{ u: 'n:1', c: '+1' }] };
    expect(withScenarioDefaults(set, spec)).toBe(set);
  });

  it('bounds come from the slider', () => {
    const spec = dashboard([slider], price);
    expect(scenarioRange(spec, 'price')).toEqual({ min: -20, max: 20, step: 0.5 });
    expect(scenarioRange(spec, 'other')).toBeNull();
    expect(clampScenario(50, scenarioRange(spec, 'price'))).toBe(20);
    expect(scenarioText(5)).toBe('+5');
    expect(scenarioText(-2.5)).toBe('-2.5');
  });

  it('scheduled runs get a marker, and parameters the dashboard lacks keep the fallback', () => {
    const both: AnalysisSpec = { ...WHATIF, measures: [...WHATIF.measures, { id: 'q', kind: 'calc', caption: 'Churn', expression: 'Param("churn", 2) + Param("price", 0)' }] };
    const { spec, params } = scenarioExec(both, dashboard([slider], price));
    expect(spec.measures.at(-2)!.expression).toBe('[Measures].[Sales] * (1 + /*@p:price*/5/*@/p*/ / 100)');
    expect(spec.measures.at(-1)!.expression).toBe('2 + /*@p:price*/5/*@/p*/');
    expect(params.map((p) => p.name)).toEqual(['price']);
  });
});
