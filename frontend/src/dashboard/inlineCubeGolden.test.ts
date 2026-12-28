/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { expect, it } from 'vitest';
import { QueryClient } from '@tanstack/react-query';
import type { CubeMeta, DashboardSpec } from '@studio/common/lib/types';
import { dashboardExec } from './exec';

/*
 * CWBA-350: a PDF or a schedule runs the query the server builds for a cube chart or KPI tile built in the dashboard
 * (InlineExec.java, MdxBuilder.java), not the snapshot the browser saved. Both sides check one golden file: here, the
 * browser's own code (dashboardExec, with buildMdx, analysisExec, scenarioExec, windowMeasures and kpiSpec) must give
 * each case's `expected`; InlineCubeGoldenTest checks the server gives the same, and refuses where the browser gives
 * nothing (null). UPDATE_GOLDEN=1 writes `expected` from the browser's code instead.
 */

/** Node's process, which the app's types don't include (tests run in frontend/). */
const node = (globalThis as unknown as { process: { env: Record<string, string | undefined>; cwd(): string } }).process;

/** The golden file lives with the backend's tests; read it with fs, since Vite doesn't serve files outside frontend/ as ?raw. */
const GOLDEN = () => `${node.cwd()}/../backend/src/test/resources/inline-cube-golden.json`;
type Fs = { readFileSync(path: string, encoding: string): string; writeFileSync(path: string, text: string): void };
const fsModule = async () => (await import(/* @vite-ignore */ 'node:fs' as string)) as Fs;

interface Case {
  name: string;
  dashboard: DashboardSpec;
  widgets: string[];
  /** The cube it's on, when not the file's `meta`. */
  meta?: string;
  expected?: Record<string, unknown>;
}

async function browser(meta: CubeMeta, c: Case): Promise<Record<string, unknown>> {
  const qc = new QueryClient();
  // dashboardExec reads the cube's description from the query cache (fresh for ten minutes), as the app does
  qc.setQueryData(['cube', meta.catalog, meta.cube], meta);
  const { widgets } = (await dashboardExec(c.dashboard, qc)) as { widgets: Record<string, unknown> };
  const out: Record<string, unknown> = {};
  for (const id of c.widgets) out[id] = widgets[id] === undefined ? null : JSON.parse(JSON.stringify(widgets[id]));
  return out;
}

it('formats dates and numbers in en-US, as the server writes them', () => {
  // what-if captions use toLocaleString(); the server writes en-US
  expect(new Intl.NumberFormat().resolvedOptions().locale).toMatch(/^en(-US)?$/);
});

it("the browser's snapshots for built cube charts and KPI tiles are the golden file's", async () => {
  const fs = await fsModule();
  const golden = JSON.parse(fs.readFileSync(GOLDEN(), 'utf8')) as { about: string; meta: CubeMeta; metas: Record<string, CubeMeta>; cases: Case[] };
  const metaOf = (c: Case) => (c.meta ? golden.metas[c.meta] : golden.meta);
  if (node.env.UPDATE_GOLDEN) {
    for (const c of golden.cases) c.expected = await browser(metaOf(c), c);
    fs.writeFileSync(GOLDEN(), JSON.stringify(golden, null, 2) + '\n');
  }
  for (const c of golden.cases) {
    expect(c.expected, `${c.name}: run with UPDATE_GOLDEN=1 to fill in expected`).toBeDefined();
    expect(await browser(metaOf(c), c), c.name).toEqual(c.expected);
  }
});
