/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { contentQuery, contentUrl, hasParameterDefinition, loadContentParams, parseParameterXml } from './contentParams';
import { dateValue, numberValue, relativeValue } from './dates';

const NS = 'http://reporting.pentaho.org/namespaces/engine/parameter-attributes/core';
const XML = `<?xml version="1.0" encoding="UTF-8"?><parameters>
<parameter is-multi-select="false" name="sMarket" type="java.lang.String">
  <attribute name="role" namespace="${NS}" value="user"/><attribute name="label" namespace="${NS}" value="Region:"/>
  <values><value label="APAC" null="false" value="[Markets].[All Markets].[APAC]"/><value label="EMEA" null="false" value="[Markets].[All Markets].[EMEA]"/></values>
</parameter>
<parameter is-multi-select="true" name="sLine" type="java.lang.String">
  <attribute name="role" namespace="${NS}" value="user"/>
  <values><value label="Classic Cars" null="false" value="CC"/><value label="Planes" null="false" value="PL"/></values>
</parameter>
<parameter is-multi-select="false" name="hiddenOne"><attribute name="role" namespace="${NS}" value="user"/><attribute name="hidden" namespace="${NS}" value="true"/></parameter>
<parameter is-multi-select="false" name="output-target"><attribute name="role" namespace="${NS}" value="system"/></parameter>
</parameters>`;

const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA', key: 'EMEA-K' };
const APAC = { u: '[Markets].[APAC]', c: 'APAC' };

describe('filters passed to Pentaho content (CWBA-200)', () => {
  it('reads the report’s own user parameters and their choices', () => {
    const ps = parseParameterXml(XML);
    expect(ps.map((p) => p.name)).toEqual(['sMarket', 'sLine']);
    expect(ps[0]).toMatchObject({ label: 'Region', multi: false, values: [{ label: 'APAC', value: '[Markets].[All Markets].[APAC]' }, { label: 'EMEA', value: '[Markets].[All Markets].[EMEA]' }] });
    expect(ps[1].label).toBe('sLine');
    expect(parseParameterXml('<not xml')).toEqual([]);
    expect(hasParameterDefinition('/public/r.prpt')).toBe(true);
    expect(hasParameterDefinition('/public/a.xaction')).toBe(false);
  });

  it('sends members matched to the report’s choices by label, or as caption, key or unique name', () => {
    const own = parseParameterXml(XML);
    const params = { territory: [EMEA, APAC], line: [{ u: '[Product].[Planes]', c: 'planes' }, { u: '[Product].[Ships]', c: 'Ships' }], years: [] };
    expect(contentQuery([{ parameter: 'territory', name: 'sMarket' }], params, own)).toEqual([['sMarket', '[Markets].[All Markets].[EMEA]']]); // single-select: the first
    expect(contentQuery([{ parameter: 'line', name: 'sLine' }], params, own)).toEqual([['sLine', 'PL'], ['sLine', 'Ships']]); // no match: the caption
    expect(contentQuery([{ parameter: 'territory', name: 'T', send: 'caption' }], params)).toEqual([['T', 'EMEA'], ['T', 'APAC']]);
    expect(contentQuery([{ parameter: 'territory', name: 'T', send: 'key' }], params)).toEqual([['T', 'EMEA-K'], ['T', 'APAC']]);
    expect(contentQuery([{ parameter: 'territory', name: 'T', send: 'value' }], params)).toEqual([['T', '[Markets].[EMEA]'], ['T', '[Markets].[APAC]']]);
    // All, an unnamed mapping, and no mappings send nothing
    expect(contentQuery([{ parameter: 'years', name: 'sYear' }, { parameter: 'territory', name: '' }], params, own)).toEqual([]);
    expect(contentQuery(undefined, params)).toEqual([]);
  });

  it('sends dates, ranges, periods and numbers as plain values', () => {
    const params = {
      day: [dateValue('2005-03-01')],
      range: [dateValue('2005-01-01'), dateValue('2005-03-31')],
      period: [relativeValue(1, 'month', true)],
      amount: [numberValue(5)],
    };
    expect(contentQuery([{ parameter: 'day', name: 'D' }], params)).toEqual([['D', '2005-03-01']]);
    expect(contentQuery([{ parameter: 'range', name: 'FROM', toName: 'TO' }], params)).toEqual([['FROM', '2005-01-01'], ['TO', '2005-03-31']]);
    expect(contentQuery([{ parameter: 'range', name: 'FROM' }], params)).toEqual([['FROM', '2005-01-01']]);
    expect(contentQuery([{ parameter: 'period', name: 'P', toName: 'Q' }], params).map(([k]) => k)).toEqual(['P', 'Q']);
    expect(contentQuery([{ parameter: 'amount', name: 'N' }], params)).toEqual([['N', '5']]);
  });

  it('puts the values on the viewer’s address', () => {
    expect(contentUrl('/public/r.prpt', [])).toMatch(/\/api\/repos\/:public:r\.prpt\/viewer$/);
    expect(contentUrl('/public/r.prpt', [['sMarket', '[Markets].[All Markets].[EMEA]'], ['sLine', 'A & B']], true)).toMatch(/viewer\?sMarket=%5BMarkets%5D.%5BAll\+Markets%5D.%5BEMEA%5D&sLine=A\+%26\+B&showParameters=false$/);
  });

  describe('loading a report’s parameters', () => {
    afterEach(() => vi.unstubAllGlobals());
    it('reads the definition, and says when it can’t', async () => {
      const fetch = vi.fn().mockResolvedValueOnce(new Response(XML, { status: 200 })).mockResolvedValueOnce(new Response('', { status: 403 }));
      vi.stubGlobal('fetch', fetch);
      expect((await loadContentParams('/public/r.prpt')).map((p) => p.name)).toEqual(['sMarket', 'sLine']);
      expect(fetch.mock.calls[0][0]).toMatch(/\/api\/repos\/:public:r\.prpt\/parameter$/);
      await expect(loadContentParams('/public/r.prpt')).rejects.toThrow(/403/);
    });
  });
});
