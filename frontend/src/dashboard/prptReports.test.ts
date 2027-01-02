/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { NO_QUICK_SETTINGS, NoQuickSettings, forgetQuickSetting, quickReportsArePrpt, readPrptReport, readWidgetFile } from './prptReports';

const answer = (body: unknown, status = 200) => vi.fn(async () => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }));

/** CWBA-706: a report widget on a .prpt shows its Quick settings as a table. */
describe('report widgets on .prpt files', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    forgetQuickSetting();
  });

  it('reads the Quick settings from Studio Reporting', async () => {
    const fetch = answer({ settings: { kind: 'report', title: 'Sales' } });
    expect(await readPrptReport('/public/Sales.prpt', fetch as unknown as typeof globalThis.fetch)).toEqual({ kind: 'report', title: 'Sales' });
    expect(String((fetch.mock.calls[0] as unknown[])[0])).toContain('/plugin/studio-reporting/api/designer/quick/table?path=%2Fpublic%2FSales.prpt');
  });

  it('says to use a File or web page widget when the report has no Quick settings, and passes other refusals on', async () => {
    const none = readPrptReport('/public/Letter.prpt', answer({ error: 'This report has no Quick settings that can be used' }, 404) as unknown as typeof fetch);
    await expect(none).rejects.toBeInstanceOf(NoQuickSettings);
    await expect(none).rejects.toThrow(NO_QUICK_SETTINGS);
    expect(NO_QUICK_SETTINGS).toMatch(/File or web page widget/);
    await expect(readPrptReport('/public/Sales.prpt', answer({ error: 'You can’t open this report' }, 403) as unknown as typeof fetch)).rejects.toThrow('You can’t open this report');
  });

  it('reads a Studio file as before and a .prpt through Studio Reporting', async () => {
    const fetch = answer({ settings: { kind: 'report', title: 'Sales' } });
    vi.stubGlobal('fetch', fetch);
    await readWidgetFile('/public/Sales.prpt');
    expect(String((fetch.mock.calls[0] as unknown[])[0])).toContain('/quick/table?');
    vi.stubGlobal('fetch', answer({ kind: 'report', title: 'Old' }));
    expect(await readWidgetFile('/public/Old.xtable')).toEqual({ kind: 'report', title: 'Old' });
  });

  it('makes .xtable files as before when the setting is off or the server can’t say', async () => {
    expect(await quickReportsArePrpt(answer({ enabled: true }) as unknown as typeof fetch)).toBe(true);
    forgetQuickSetting();
    expect(await quickReportsArePrpt(answer({ enabled: false }) as unknown as typeof fetch)).toBe(false);
    forgetQuickSetting();
    expect(await quickReportsArePrpt(answer({ error: 'off' }, 404) as unknown as typeof fetch)).toBe(false);
    forgetQuickSetting();
    expect(await quickReportsArePrpt(vi.fn(async () => { throw new Error('down'); }) as unknown as typeof fetch)).toBe(false);
  });
});
