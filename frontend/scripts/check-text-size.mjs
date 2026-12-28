#!/usr/bin/env node
/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

/**
 * CWBA-831: no text under 12 px in the UI. Fails on Tailwind's text-[9px] … text-[11.5px] (and rem equivalents) and on
 * CSS or inline font sizes under 12 px in the given folders. Text drawn to scale (a report canvas, rulers, chart ticks,
 * diagrams) zooms with its content and is allowed: list its files in .text-size-allow (one glob per line, # comments),
 * or end the line with a "small-text-ok" comment.
 *
 * Usage: node scripts/check-text-size.mjs [folder …]   (default: src). The same script is copied into each Studio
 * plugin and the console; keep the copies alike.
 */
import { readFileSync, readdirSync, existsSync, statSync } from 'node:fs';
import { join, relative, sep } from 'node:path';

const roots = process.argv.slice(2).length ? process.argv.slice(2) : ['src'];
const allowFile = '.text-size-allow';
const allow = existsSync(allowFile)
  ? readFileSync(allowFile, 'utf8').split('\n').map((l) => l.replace(/#.*/, '').trim()).filter(Boolean)
  : [];
const globRe = (g) => new RegExp('^' + g.split('**').map((p) => p.split('*').map((s) => s.replace(/[.+?^${}()|[\]\\]/g, '\\$&')).join('[^/]*')).join('.*') + '$');
const allowed = allow.map(globRe);

const SMALL = [
  // text-[11px], text-[10.5px], text-[0.6875rem]
  /\btext-\[(?:[0-9]|1[01])(?:\.\d+)?px\]/,
  /\btext-\[0?\.(?:[0-6]\d*|7[0-4]\d*)rem\]/,
  // font-size: 11px / fontSize: 11 / fontSize: '10px'
  /font-size:\s*(?:[0-9]|1[01])(?:\.\d+)?px/,
  /fontSize:\s*['"]?(?:[0-9]|1[01])(?:\.\d+)?(?:px)?['"]?\s*[,}]/,
];
const EXT = /\.(tsx?|css)$/;

const found = [];
function walk(dir) {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (name === 'node_modules' || name.startsWith('.')) continue;
    if (statSync(p).isDirectory()) walk(p);
    else if (EXT.test(name) && !/\.test\.|\.spec\.|\.d\.ts$/.test(name)) {
      const rel = relative('.', p).split(sep).join('/');
      if (allowed.some((r) => r.test(rel))) continue;
      readFileSync(p, 'utf8').split('\n').forEach((line, i) => {
        if (line.includes('small-text-ok')) return;
        if (SMALL.some((r) => r.test(line))) found.push(`${rel}:${i + 1}: ${line.trim().slice(0, 140)}`);
      });
    }
  }
}
for (const r of roots) if (existsSync(r)) walk(r);
if (found.length) {
  console.error(`Text under 12 px (CWBA-831): use text-xs (12 px) or larger, or mark content drawn to scale.\n${found.join('\n')}`);
  process.exit(1);
}
console.log('check-text-size: no text under 12 px.');
