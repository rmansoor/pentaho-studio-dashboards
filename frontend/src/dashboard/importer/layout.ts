/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

/**
 * Dashboard Designer's 13 page templates (templates/xul/*.xul in pentaho-platform-plugin-dashboards), as nested
 * boxes: H(...) lays its children out side by side, V(...) on top of each other, a number is Panel_<n>.
 * Turned into Studio grid positions on 12 columns (CWBA-144).
 */
export const TEMPLATES: Record<string, string> = {
  '01-2-by-2': 'V(H(1,2),H(3,4))',
  '02-2-then-1': 'V(H(V(1,2),V(3)))',
  '03-2-over-1': 'V(H(1,2),H(3))',
  '04-1-then-2': 'V(H(V(1),V(2,3)))',
  '05-1-over-2': 'V(H(1),H(2,3))',
  '06-top-bot': 'V(H(1),H(2))',
  '07-2-col': 'V(H(V(1),V(2)))',
  '08-3-col': 'V(H(V(1),V(2),V(3)))',
  '09-3-over-1': 'V(H(1,2,3),H(4))',
  '10-3-by-3': 'V(H(1,2,3),H(4,5,6),H(7,8,9))',
  '11-1-by-1': 'V(H(1))',
  '12-3-over-3': 'V(H(1,2,3),H(4,5,6))',
  '13-3-over-2': 'V(H(1,2,3),H(4,5))',
};

type Node = { kind: 'H' | 'V'; items: Node[] } | { kind: 'P'; panel: number };

function parse(s: string): Node {
  let i = 0;
  const node = (): Node => {
    if (s[i] === 'H' || s[i] === 'V') {
      const kind = s[i] as 'H' | 'V';
      i += 2; // "H("
      const items: Node[] = [];
      while (s[i] !== ')') {
        items.push(node());
        if (s[i] === ',') i++;
      }
      i++;
      return { kind, items };
    }
    let n = '';
    while (/\d/.test(s[i])) n += s[i++];
    return { kind: 'P', panel: Number(n) };
  };
  return node();
}

/** Splits `total` into whole parts proportional to `weights`, summing to `total` (at least 1 each). */
export function split(total: number, weights: number[]): number[] {
  const sum = weights.reduce((a, b) => a + b, 0) || 1;
  let acc = 0;
  let prev = 0;
  return weights.map((w) => {
    acc += w;
    const edge = Math.round((acc / sum) * total);
    const size = Math.max(1, edge - prev);
    prev = edge;
    return size;
  });
}

export interface Cell {
  panel: number;
  x: number;
  y: number;
  w: number;
  h: number;
}

/**
 * Grid cells for a template: 12 columns wide, `height` rows tall, starting at row `top`. `flex` overrides a panel's
 * weight (the .xdash overlay can stretch a panel); unknown templates fall back to one column of panels.
 */
export function templateCells(template: string, panels: number[], top: number, height: number, flex: Record<number, number> = {}): Cell[] {
  const key = template.replace(/^.*\//, '').replace(/\.xul$/, '');
  const tree = TEMPLATES[key] ? parse(TEMPLATES[key]) : { kind: 'V' as const, items: panels.map((p) => ({ kind: 'P' as const, panel: p })) };
  // a box holding a single panel takes that panel's weight (e.g. a stretched panel in a top/bottom template)
  const weight = (n: Node): number => (n.kind === 'P' ? flex[n.panel] ?? 1 : n.items.length === 1 ? weight(n.items[0]) : 1);
  const out: Cell[] = [];
  const place = (n: Node, x: number, y: number, w: number, h: number) => {
    if (n.kind === 'P') {
      out.push({ panel: n.panel, x, y, w, h });
      return;
    }
    const sizes = split(n.kind === 'H' ? w : h, n.items.map(weight));
    let at = n.kind === 'H' ? x : y;
    n.items.forEach((c, i) => {
      if (n.kind === 'H') place(c, at, y, sizes[i], h);
      else place(c, x, at, w, sizes[i]);
      at += sizes[i];
    });
  };
  place(tree, 0, top, 12, height);
  return out;
}
