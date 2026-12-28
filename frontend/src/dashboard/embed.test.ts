/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { EMBED_SANDBOX, embedDecision, hostAllowed } from './embed';

const ORIGIN = 'https://bi.example.org';

describe('hostAllowed', () => {
  it('matches exact hosts and *.suffix subdomains, case-insensitively', () => {
    expect(hostAllowed('Example.com', ['example.com'])).toBe(true);
    expect(hostAllowed('www.example.com', ['example.com'])).toBe(false);
    expect(hostAllowed('maps.corp.example', ['*.corp.example'])).toBe(true);
    expect(hostAllowed('corp.example', ['*.corp.example'])).toBe(false);
    expect(hostAllowed('evilcorp.example', ['*.corp.example'])).toBe(false);
    expect(hostAllowed('example.com.evil.io', ['example.com'])).toBe(false);
  });
});

describe('embedDecision', () => {
  it('sandboxes any https site when the server lists no hosts', () => {
    expect(embedDecision('https://status.vendor.io/board', [], ORIGIN)).toEqual({ kind: 'sandboxed', src: 'https://status.vendor.io/board', sandbox: EMBED_SANDBOX });
  });

  it('frames pages on this server without a sandbox', () => {
    expect(embedDecision('https://bi.example.org/pentaho/Home', ['other.com'], ORIGIN)).toEqual({ kind: 'internal', src: 'https://bi.example.org/pentaho/Home' });
  });

  it('blocks hosts that are not on a non-empty list', () => {
    const d = embedDecision('https://elsewhere.io/', ['*.corp.example'], ORIGIN);
    expect(d.kind).toBe('blocked');
    expect(embedDecision('https://maps.corp.example/x', ['*.corp.example'], ORIGIN).kind).toBe('sandboxed');
  });

  it('allows plain http only for listed hosts', () => {
    expect(embedDecision('http://legacy.local/app', [], ORIGIN).kind).toBe('blocked');
    expect(embedDecision('http://legacy.local/app', ['legacy.local'], ORIGIN).kind).toBe('sandboxed');
  });

  it('refuses scripts, data, credentials in the address and garbage', () => {
    expect(embedDecision('javascript:alert(1)', [], ORIGIN).kind).toBe('blocked');
    expect(embedDecision('data:text/html,<b>x</b>', [], ORIGIN).kind).toBe('blocked');
    expect(embedDecision('https://user:pw@vendor.io/', [], ORIGIN).kind).toBe('blocked');
    expect(embedDecision('not a url', [], ORIGIN).kind).toBe('blocked');
  });

  it('never lets an external page combine scripts with this origin', () => {
    const d = embedDecision('https://vendor.io/', [], ORIGIN);
    expect(d.kind === 'sandboxed' && d.sandbox).not.toMatch(/allow-top-navigation/);
  });
});
