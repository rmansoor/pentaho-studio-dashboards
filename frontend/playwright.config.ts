/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { defineConfig } from '@playwright/test';

/**
 * Smoke test against a running Pentaho server with the studio-dashboards plugin deployed (CWBA-142):
 *   npm run test:e2e
 * PENTAHO_URL (default http://localhost:8090/pentaho), PENTAHO_USER / PENTAHO_PASSWORD (default: the local test
 * server's admin/password). Uses the installed Chrome, so no browser download is needed.
 */
export default defineConfig({
  testDir: 'e2e',
  // e2e/mock runs without a server: playwright.mock.config.ts
  testIgnore: 'mock/**',
  timeout: 120_000,
  retries: 0,
  reporter: 'list',
  use: { channel: 'chrome', headless: true, viewport: { width: 1440, height: 1000 } },
});
