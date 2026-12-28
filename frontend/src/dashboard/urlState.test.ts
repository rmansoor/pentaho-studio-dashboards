/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { OPEN_DATE, dateValue, numberValue, relativeValue } from './dates';
import { olapFiltersFor } from './params';
import { readUrlParams, writeUrlParams } from './urlState';

const known = ['territory', 'country', 'when', 'qty', 'period', 'line'];

describe('writeUrlParams', () => {
  it('writes only parameters that differ from their defaults, keeping other hash keys', () => {
    const hash = writeUrlParams('#path=/home/admin/x.xboard&mode=edit', {
      territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }],
      country: [],
      line: [{ u: 'Ships', c: 'Ships' }],
    }, { line: [{ u: 'Ships', c: 'Ships' }] });
    expect(hash).toBe('#path=%2Fhome%2Fadmin%2Fx.xboard&mode=edit&f.territory=[Markets].[EMEA]');
  });

  it('writes an empty value when the user cleared a non-empty default, and nothing for an untouched dashboard', () => {
    expect(writeUrlParams('', { line: [] }, { line: [{ u: 'Ships', c: 'Ships' }] })).toBe('#f.line=');
    expect(writeUrlParams('#f.line=Ships', { line: [] }, { line: [] })).toBe('');
  });

  it('adds a caption only when it can’t be worked out from the unique name', () => {
    const hash = writeUrlParams('', { territory: [{ u: '[Markets].[EMEA]', c: 'Europe & Middle East' }] }, {});
    expect(readUrlParams(hash, known).territory).toEqual([{ u: '[Markets].[EMEA]', c: 'Europe & Middle East' }]);
    expect(hash).toContain('||');
  });
});

describe('readUrlParams', () => {
  it('round-trips members, report values, dates, periods and numbers', () => {
    const params = {
      territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }, { u: '[Markets].[APAC]', c: 'APAC' }],
      line: [{ u: 'Trucks and Buses', c: 'Trucks and Buses' }],
      when: [dateValue('2004-01-01'), dateValue('2004-12-31')],
      period: [relativeValue(3, 'month', true)],
      qty: [numberValue(10), numberValue(40)],
    };
    const hash = writeUrlParams('#mode=view', params, {});
    expect(readUrlParams(hash, known)).toEqual(params);
  });

  it('ignores unknown parameters, other keys and malformed special values', () => {
    expect(readUrlParams('#mode=view&f.nope=1&f.when=d:2004-13&f.qty=n:abc&f.period=rel:x', known)).toEqual({ when: [], qty: [], period: [] });
  });

  it('reads member names with escaped brackets and hand-typed links', () => {
    expect(readUrlParams('#f.country=[Markets].[EMEA].[Fr]]ance]', known).country).toEqual([{ u: '[Markets].[EMEA].[Fr]]ance]', c: 'Fr]ance' }]);
    expect(readUrlParams('#f.line=Classic+Cars&f.line=Ships', known).line).toEqual([{ u: 'Classic Cars', c: 'Classic Cars' }, { u: 'Ships', c: 'Ships' }]);
  });
});

describe('untrusted links', () => {
  it('drops malformed member names that would inject MDX, keeps plain values', () => {
    const hash = '#f.territory=[Markets].[Japan]}, {[Product].[Ships]&f.territory=[Markets].[EMEA]&f.country=[Markets].[Japan]) ON 0 FROM [X]--&f.line=Ships}';
    expect(readUrlParams(hash, known)).toEqual({ territory: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], country: [], line: [{ u: 'Ships}', c: 'Ships}' }] });
  });

  it('never writes a malformed member name into an analysis filter (matched by caption instead)', () => {
    const w = { id: 'w', type: 'analysis' as const, title: 'w', showTitle: true, bindings: [{ parameter: 'territory', target: { kind: 'olapLevel' as const, level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' } }] };
    const [f] = olapFiltersFor(w, { territory: [{ u: '[Markets].[Japan]}, {[X]', c: 'Japan' }] });
    expect(f.kind).toBe('captions');
  });

  it('round-trips open-ended date ranges', () => {
    const params = { when: [dateValue('2004-03-01'), OPEN_DATE] };
    expect(readUrlParams(writeUrlParams('', params, {}), known)).toEqual(params);
  });
});

describe('key-based member names in links (CWBA-184)', () => {
  it('round-trip, keeping a caption that differs from the key', () => {
    const params = { territory: [{ u: '[Markets].&[3]', c: 'EMEA' }], country: [{ u: '[Markets].&[3].&[FR]', c: 'FR' }] };
    const hash = writeUrlParams('', params, {});
    // a bare & would end the hash entry, so it stays encoded
    expect(hash).toBe('#f.territory=[Markets].%26[3]||EMEA&f.country=[Markets].%26[3].%26[FR]');
    expect(readUrlParams(hash, known)).toEqual(params);
  });

  it('becomes a member filter on an analysis widget, not a caption filter', () => {
    const w = { id: 'w', type: 'analysis' as const, title: 'w', showTitle: true, bindings: [{ parameter: 'territory', target: { kind: 'olapLevel' as const, level: '[Markets].[Territory]', hierarchy: '[Markets]', caption: 'Territory' } }] };
    expect(olapFiltersFor(w, { territory: [{ u: '[Markets].&[3]', c: 'EMEA' }] })[0].kind).toBe('members');
  });
});
