/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, it } from 'vitest';
import { detailsQuery } from '@studio/common/lib/details';
import type { AnalysisSpec, CellSetJson, CubeMeta, OlapMember } from '@studio/common/lib/types';
import type { PivotModel } from '@studio/common/lib/pivot';
import { cellDetails } from './drill';
import { windowMeasures } from './time';

/*
 * CWBA-420: what Show details asks the cube for, for one number under the filters a viewer sees. DetailsRunTest.java
 * runs the same queries on a real cube and checks the rows; see `about` in the golden file for how to refresh it.
 */
const node = (globalThis as unknown as { process: { env: Record<string, string | undefined>; cwd(): string } }).process;
const DIR = `${node.cwd()}/../backend/src/test/resources`;
type Fs = { readFileSync(path: string, encoding: string): string; writeFileSync(path: string, text: string): void };
interface Case {
  name: string;
  spec: AnalysisSpec;
  /** The filter that is the dashboard's period. */
  period?: string;
  cell: OlapMember;
  rows: number[];
  lookups?: string[];
  found?: { u: string; c: string }[][][];
  query?: string | null;
}
const { readFileSync, writeFileSync } = (await import(/* @vite-ignore */ 'node:fs' as string)) as Fs;
const golden = JSON.parse(readFileSync(`${DIR}/details-golden.json`, 'utf8')) as { cases: Case[] };
const meta = (JSON.parse(readFileSync(`${DIR}/inline-cube-golden.json`, 'utf8')) as { metas: Record<string, CubeMeta> }).metas.Lab;

async function browser(c: Case) {
  const spec = c.period ? windowMeasures(c.spec, c.spec.filters.find((f) => f.id === c.period)) : c.spec;
  const value = c.rows.reduce((a, b) => a + b, 0);
  const model = { rows: [{ kind: 'data', headers: [{ caption: c.cell.c, member: c.cell }], values: [value] }], columns: [{ key: 'a', path: [], measure: spec.measures[0] }] } as unknown as PivotModel;
  const d = cellDetails(model, 0, 0, spec, meta)!;
  expect(d.value).toBe(value);
  expect(d.note).toBeUndefined();
  const lookups: string[] = [];
  const q = await detailsQuery(d.plan, async (mdx) => {
    lookups.push(mdx);
    return { columns: [], rows: c.found?.[lookups.length - 1] ?? [], cells: [] } as unknown as CellSetJson;
  });
  expect(q.leftOut).toEqual([]);
  return { lookups, query: q.mdx };
}

if (node.env.UPDATE_GOLDEN) {
  for (const c of golden.cases) Object.assign(c, await browser(c));
  writeFileSync(`${DIR}/details-golden.json`, JSON.stringify(golden, null, 2) + '\n');
}

for (const c of golden.cases) {
  it(c.name, async () => {
    expect(await browser(c)).toEqual({ lookups: c.lookups, query: c.query });
  });
}
