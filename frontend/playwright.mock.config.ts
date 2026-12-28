/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { defineConfig } from '@playwright/test';

/**
 * Browser tests that need no Pentaho server (CWBA-163): the built app with a pretend server in each test
 * (e2e/mock/harness.ts). Build first, then: npm run test:e2e:mock. Uses the installed Chrome.
 */
export default defineConfig({
  testDir: 'e2e/mock',
  timeout: 30_000,
  retries: 0,
  reporter: 'list',
  use: { channel: 'chrome', headless: true, viewport: { width: 1440, height: 1000 } },
});
