/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { all, kid, kids, parseXml, text } from './xml';

/** A Pentaho Metadata query (MQL XML), as Dashboard Designer stores it for filters and charts (CWBA-144). */
export interface Mql {
  domain: string;
  model: string;
  selections: { view: string; column: string; aggregation: string }[];
  /** Raw MQL conditions, e.g. EQUALS([BC_X.BC_X_TERRITORY];[param:F_TERRITORY]). */
  conditions: string[];
  params: { name: string; defaultValue: string }[];
  orders: { view: string; column: string; direction: 'ASC' | 'DESC' }[];
}

export function parseMql(xml: string): Mql {
  const doc = parseXml(xml);
  const root = all(doc, 'mql')[0] ?? doc.documentElement;
  return {
    domain: text(root, 'domain_id'),
    model: text(root, 'model_id'),
    selections: kids(kid(root, 'selections'), 'selection').map((s) => ({ view: text(s, 'view'), column: text(s, 'column'), aggregation: text(s, 'aggregation') || 'NONE' })),
    conditions: kids(kid(root, 'constraints'), 'constraint').map((c) => text(c, 'condition')).filter(Boolean),
    params: kids(kid(root, 'parameters'), 'parameter').map((p) => ({ name: p.getAttribute('name') ?? '', defaultValue: p.getAttribute('defaultValue') ?? '' })),
    orders: kids(kid(root, 'orders'), 'order').map((o) => ({ view: text(o, 'view_id'), column: text(o, 'column_id'), direction: text(o, 'direction') === 'DESC' ? 'DESC' : 'ASC' })),
  };
}

/** The MQL parameters a condition compares a column with: EQUALS([v.COL];[param:P]) → { P: 'COL' }. */
export function paramColumns(m: Mql): Record<string, string> {
  const out: Record<string, string> = {};
  for (const c of m.conditions) {
    const r = /\[([\w$-]+)\.([\w$-]+)\]\s*;\s*\[param:([^\]]+)\]/.exec(c);
    if (r) out[r[3]] = r[2];
  }
  return out;
}

/** Studio's aggregation names for MQL's. */
export const AGGREGATION: Record<string, string> = { NONE: 'NONE', SUM: 'SUM', AVERAGE: 'AVERAGE', AVG: 'AVERAGE', COUNT: 'COUNT', COUNT_DISTINCT: 'COUNT_DISTINCT', MIN: 'MINIMUM', MINIMUM: 'MINIMUM', MAX: 'MAXIMUM', MAXIMUM: 'MAXIMUM' };
