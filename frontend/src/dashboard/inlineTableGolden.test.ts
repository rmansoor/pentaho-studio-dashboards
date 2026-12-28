/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, it } from 'vitest';
import { formatValue } from '@studio/common/lib/format';
import { displaySpec, layoutReport, newReport } from '@studio/common/report/reportModel';
import { evaluateRules } from '@studio/common/report/rules';
import type { ReportColumn, ReportGroup, ReportSpec } from '@studio/common/lib/types';
import goldenText from '../../../backend/src/test/resources/inline-table-golden.json?raw';

/*
 * CWBA-351: a table built in the dashboard looks the same in its PDF as on screen. The PDF is drawn on the server
 * (InlineTableStyle.java), so both sides check one golden file: here, the browser's own code (formatValue,
 * layoutReport, evaluateRules) must give its `expected`; InlineTableStyleTest checks the server gives the same.
 * UPDATE_GOLDEN=1 writes `expected` from the browser's code instead.
 */

/** Node's process, which the app's types don't include (tests run in frontend/). */
const node = (globalThis as unknown as { process: { env: Record<string, string | undefined>; cwd(): string } }).process;

interface Case {
  name: string;
  spec: { groups: Partial<ReportGroup>[]; columns: Partial<ReportColumn>[] };
  rows: unknown[][];
  expected?: { text: string[][]; effects: Record<string, unknown> };
}

/** The case as the dashboard's table holds it: groups laid out as columns, leading the columns, as in the PDF. */
function reportSpec(c: Case): ReportSpec {
  const base = newReport('sales.xmi', 'M', 'Model');
  return {
    ...base,
    groups: c.spec.groups.map((g, i) => ({ id: `g${i}`, category: 'c', caption: g.column!, summary: 'NONE', layout: 'column', showSummary: false, ...g }) as ReportGroup),
    columns: c.spec.columns.map((col, i) => ({ id: `c${i}`, category: 'c', caption: col.column!, aggregation: 'NONE', summary: 'NONE', ...col }) as ReportColumn),
    options: { ...base.options, showGrandTotal: false },
  };
}

function browser(c: Case) {
  const spec = reportSpec(c);
  const view = displaySpec(spec);
  // laid out with the display spec, as the dashboard's table is
  const lines = layoutReport(view, { columns: [], rows: c.rows as never, truncated: false } as never);
  const data = lines.map((l, i) => ({ l, i })).filter(({ l }) => l.kind === 'data');
  const text = data.map(({ l }) => view.columns.map((col, ci) => formatValue(l.values[ci], col.dataType, col.format)));
  const fx = evaluateRules(view, lines);
  const effects: Record<string, unknown> = {};
  data.forEach(({ i }, r) => view.columns.forEach((_, ci) => {
    const e = fx.get(`${i}:${ci}`);
    if (e) effects[`${r}:${ci}`] = JSON.parse(JSON.stringify(e));
  }));
  return { text, effects };
}

it('formats numbers and dates in en-US, as the PDF does', () => {
  // the PDF has no reader's locale; the browser's numbers match it only in en-US
  expect(new Intl.NumberFormat().resolvedOptions().locale).toMatch(/^en(-US)?$/);
});

it("the browser's formats and conditional formatting are the golden file's", async () => {
  const golden = JSON.parse(goldenText) as { about: string; cases: Case[] };
  if (node.env.UPDATE_GOLDEN) {
    for (const c of golden.cases) c.expected = browser(c);
    const fs = (await import(/* @vite-ignore */ 'node:fs' as string)) as { writeFileSync(path: string, text: string): void };
    fs.writeFileSync(`${node.cwd()}/../backend/src/test/resources/inline-table-golden.json`, JSON.stringify(golden, null, 2) + '\n');
  }
  for (const c of golden.cases) {
    expect(c.expected, `${c.name}: run with UPDATE_GOLDEN=1 to fill in expected`).toBeDefined();
    expect(browser(c), c.name).toEqual(c.expected);
  }
});
