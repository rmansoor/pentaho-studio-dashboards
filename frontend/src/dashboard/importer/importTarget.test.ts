/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it, vi } from 'vitest';
import { importFromHash, isXdashPath, prepareImport, withoutImport, type TargetDeps } from './importTarget';

/* CWBA-1018: Files' "Import as Helix dashboard" checks the file and works out where its copy goes; it writes nothing. */
const XDASH = '<?xml version="1.0"?><dashboard><title>Sales</title></dashboard>';
const deps = (over: Partial<TargetDeps> = {}): TargetDeps => ({
  readFile: vi.fn(async () => XDASH),
  canWrite: vi.fn(async () => true),
  exists: vi.fn(async () => false),
  homeFolder: vi.fn(async () => '/home/pat'),
  ...over,
});

describe('prepareImport (CWBA-1018)', () => {
  it('puts the copy in a new folder next to the file', async () => {
    const d = deps();
    expect(await prepareImport('/public/Sales/Overview.xdash', d)).toMatchObject({
      ok: true, name: 'Overview', folder: '/public/Sales/Overview (imported)', inHome: false,
    });
    expect(d.canWrite).toHaveBeenCalledWith('/public/Sales');
  });

  it('never reuses an earlier import’s folder', async () => {
    const taken = new Set(['/public/Overview (imported)', '/public/Overview (imported 2)']);
    const p = await prepareImport('/public/Overview.xdash', deps({ exists: async (f) => taken.has(f) }));
    expect(p).toMatchObject({ ok: true, folder: '/public/Overview (imported 3)' });
  });

  it('falls back to the home folder when the user can’t write next to the file', async () => {
    expect(await prepareImport('/public/Overview.xdash', deps({ canWrite: async () => false }))).toMatchObject({
      ok: true, folder: '/home/pat/Overview (imported)', inHome: true,
    });
    // a failing check counts as no
    expect(await prepareImport('/public/Overview.xdash', deps({ canWrite: async () => { throw new Error('down'); } }))).toMatchObject({ inHome: true });
  });

  it('refuses anything but an .xdash path, without reading it', async () => {
    for (const path of ['/public/notes.txt', '/public/Sales.xboard', 'public/Sales.xdash', '/public/../etc/Sales.xdash', '/public/a\u0000.xdash', '']) {
      const d = deps();
      const p = await prepareImport(path, d);
      expect(p.ok).toBe(false);
      expect(d.readFile).not.toHaveBeenCalled();
    }
    expect(isXdashPath('/public/Sales.XDASH')).toBe(true);
  });

  it('refuses a file it can’t read, or one that isn’t a Dashboard Designer file', async () => {
    const unreadable = await prepareImport('/public/Gone.xdash', deps({ readFile: async () => { throw new Error('403'); } }));
    expect(unreadable).toEqual({ ok: false, message: expect.stringContaining('/public/Gone.xdash can’t be opened') });
    const other = await prepareImport('/public/Fake.xdash', deps({ readFile: async () => '<report/>' }));
    expect(other).toEqual({ ok: false, message: expect.stringContaining('Not a Dashboard Designer file') });
  });
});

describe('#import in the address', () => {
  it('is read, then taken off', () => {
    expect(importFromHash('#import=%2Fpublic%2FSales.xdash')).toBe('/public/Sales.xdash');
    expect(importFromHash('#page=p1')).toBeNull();
    expect(withoutImport('#import=%2Fpublic%2FSales.xdash')).toBe('');
    expect(withoutImport('#page=p1&import=x')).toBe('#page=p1');
  });
});
