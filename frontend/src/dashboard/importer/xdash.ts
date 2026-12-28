/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { DashboardLayoutItem, DashboardParameter, DashboardSpec, DashboardWidget, PromptControl, ReportColumn, ReportSpec } from '@studio/common/lib/types';
import { AGGREGATION, paramColumns, parseMql, type Mql } from './mql';
import { split, templateCells } from './layout';
import { convertXanalyzer, type ConvertedAnalysis } from './xanalyzer';
import { all, attr, kid, kids, parseXml, text } from './xml';
import { dashboardTexts as t } from '../../i18n/dashboard';

/**
 * Dashboard Designer dashboard (.xdash) → Studio dashboard (.xboard) (CWBA-144).
 *
 * - The page template (13 XUL layouts) becomes grid positions; filters go in a row on top.
 * - Analyzer panels become analysis widgets, each report converted to an .xview saved next to the dashboard.
 * - Chart panels (ChartBeans over a metadata query) become report widgets over the same query.
 * - Filters with metadata (MQL) lists become filter widgets; a list whose MQL takes another filter's value depends on it.
 * - Panel parameters become bindings; content linking becomes click-to-filter.
 * Whatever doesn't carry over is listed in the import report (`notes`).
 */
export interface ImportContext {
  /** Reads a repository file as text. */
  readFile(path: string): Promise<string>;
  /** This server's id for a metadata domain the .xdash names (e.g. "steel-wheels" → "steel-wheels.xmi"), or null. */
  domainFor(domain: string, model: string): Promise<string | null>;
  /** The folder the dashboard and its converted files are written to. */
  folder: string;
  /** Reports become .prpt files (Quick reports are .prpt files on this server, CWBA-706), else .xtable. */
  prptReports?: boolean;
}

export interface ImportResult {
  dashboard: DashboardSpec;
  /** Files to write first: converted analyses (.xview) and reports (.xtable, or .prpt with `prptReports`). */
  files: { path: string; content: string }[];
  /** The import report: what changed or didn't carry over. */
  notes: string[];
}

/** Dashboard Designer filter components → Studio controls. */
const CONTROLS: Record<string, { control: PromptControl; multi: boolean }> = {
  radioComponent: { control: 'radio', multi: false },
  selectComponent: { control: 'dropdown', multi: false },
  selectMultiComponent: { control: 'list', multi: true },
  checkComponent: { control: 'checkbox', multi: true },
  multiButtonComponent: { control: 'buttons', multi: false },
  buttonComponent: { control: 'buttons', multi: false },
  textInputComponent: { control: 'text', multi: false },
};

const ROWS = 16; // grid rows for the panels (rowHeight 40)
const FILTER_ROW = 4; // room for a short radio or check list, or two rows of buttons

/** "94236__dollar_[Markets].[Territory]" → "94236$[Markets].[Territory]"; "Territory1299169703971" stays. */
export const ddKey = (id: string) => {
  const s = id.replace(/__dollar_/g, '$');
  const parts = s.split('$');
  return parts.length === 3 && parts[0] === parts[1] ? `${parts[1]}$${parts[2]}` : s;
};

/** A readable Studio parameter name for a Dashboard Designer one. */
export function friendlyName(key: string): { name: string; label: string } {
  const level = /\$(\[.*\])$/.exec(key)?.[1];
  const label = level ? (level.match(/\[([^\]]*)\]$/)?.[1] ?? key) : key.replace(/\d{6,}$/, '').trim() || key;
  return { name: label.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_|_$/g, '') || 'param', label };
}

const fileName = (s: string) => s.replace(/[\\/:*?"<>|]+/g, ' ').replace(/\s+/g, ' ').trim() || 'Untitled';

/** The widget-level JSON-ish parameter list Dashboard Designer writes: [{name, var, const}]. */
function widgetParams(w: Element) {
  return kids(kid(w, 'parameters')).map((p) => ({ name: text(p, 'name'), v: text(p, 'var'), c: text(p, 'const') }));
}

export async function convertXdash(xml: string, ctx: ImportContext): Promise<ImportResult> {
  const doc = parseXml(xml);
  const root = doc.documentElement;
  if (root.localName !== 'dashboard') throw new Error(t('importer.notXdash'));
  const notes: string[] = [];
  const files: ImportResult['files'] = [];
  const title = text(root, 'heading') || text(root, 'title') || t('importer.imported');

  // panels: titles and flex from the layout overlay
  const panelTitle: Record<number, string> = {};
  const panelFlex: Record<number, number> = {};
  for (const b of all(kid(root, 'layout'), 'box')) {
    const m = /^Panel_(\d+)$/.exec(b.getAttribute('id') ?? '');
    if (!m) continue;
    const t = attr(b, 'title');
    if (t && !/^Untitled \d+$/.test(t)) panelTitle[Number(m[1])] = t;
    const f = Number(b.getAttribute('flex'));
    if (f > 0) panelFlex[Number(m[1])] = f;
  }

  // parameters: Dashboard Designer key → Studio name
  const names = new Map<string, DashboardParameter>();
  const taken = new Set<string>();
  const declared = new Map(kids(kid(root, 'parameters'), 'parameter').map((p) => [ddKey(text(p, 'name')), text(p, 'defaultValue')]));
  const param = (rawKey: string): string => {
    const key = ddKey(rawKey);
    const hit = names.get(key);
    if (hit) return hit.name;
    const f = friendlyName(key);
    let name = f.name;
    for (let i = 2; taken.has(name); i++) name = `${f.name}_${i}`;
    taken.add(name);
    const def = declared.get(key) ?? '';
    names.set(key, { name, label: f.label, type: 'members', defaults: def ? def.split('|').filter(Boolean).map((v) => ({ u: v, c: v })) : [] });
    return name;
  };

  const widgets: DashboardWidget[] = [];
  const panelOf: Record<string, number> = {};
  const filters: string[] = [];
  const converted = new Map<string, { file: ConvertedAnalysis; path: string }>();
  // one path per converted file: two panels with the same title get "Name" and "Name (2)" instead of overwriting
  const usedPaths = new Set<string>();
  const uniquePath = (base: string, ext: string) => {
    let path = `${ctx.folder}/${base}.${ext}`;
    for (let n = 2; usedPaths.has(path.toLowerCase()); n++) path = `${ctx.folder}/${base} (${n}).${ext}`;
    usedPaths.add(path.toLowerCase());
    return path;
  };

  for (const w of kids(kid(root, 'widgets'), 'widget')) {
    const type = text(w, 'type');
    const guid = text(w, 'GUID') || String(widgets.length + 1);
    const id = `w${guid}`;
    const html = text(w, 'htmlObject');
    const panel = Number(/Panel_(\d+)$/.exec(html)?.[1] ?? 0);
    const panelName = panelTitle[panel] ?? text(w, 'localizedName') ?? text(w, 'title');
    const params = widgetParams(w);

    if (type === 'AnalyzerComponent') {
      const src = text(w, 'xactionPath') || text(w, 'path');
      let conv = converted.get(src);
      if (!conv) {
        try {
          const file = convertXanalyzer(await ctx.readFile(src), text(w, 'localizedName') || panelName);
          const path = uniquePath(fileName(text(w, 'localizedName') || src.split('/').pop()!.replace(/\.xanalyzer$/, '')), 'xview');
          conv = { file, path };
          converted.set(src, conv);
          files.push({ path, content: JSON.stringify(file.spec, null, 2) });
          file.notes.forEach((n) => notes.push(`${panelName}: ${n}`));
        } catch (e) {
          notes.push(`${panelName}: couldn’t read the Analyzer report ${src} (${(e as Error).message}); the panel was skipped.`);
          continue;
        }
      }
      // bindings: a report parameter fed by a dashboard parameter or another panel's output
      const bindings: DashboardWidget['bindings'] = [];
      const titleVars: Record<string, string> = {};
      for (const p of params) {
        if (!p.v) continue; // constants such as "Output Type"
        const target = conv.file.params[p.name];
        const name = param(p.v);
        titleVars[p.name] = name;
        if (target) bindings.push({ parameter: name, target: { kind: 'olapLevel', level: target.level, hierarchy: target.hierarchy, caption: target.caption } });
        else notes.push(`${panelName}: the report has no filter named “${p.name}”, so it doesn’t follow that parameter.`);
      }
      const outs = kids(kid(w, 'outputParameters')).filter((o) => text(o, 'enabled') === 'true').map((o) => text(o, 'id'));
      if (outs.length > 1) notes.push(`${panelName}: clicking can set one parameter in Studio; it sets ${friendlyName(ddKey(outs[0])).label} (not ${outs.slice(1).map((o) => friendlyName(ddKey(o)).label).join(', ')}).`);
      widgets.push({
        id, type: 'analysis', showTitle: true,
        title: panelName.replace(/\{([^}]+)\}/g, (m, n: string) => (titleVars[n] ? `{${titleVars[n]}}` : m)),
        path: conv.path,
        ...(bindings.length ? { bindings } : {}),
        ...(outs.length ? { linkParameter: param(outs[0]) } : {}),
      });
      panelOf[id] = panel;
    } else if (type === 'PentahoChartComponent') {
      const q = kid(w, 'mqlQuery');
      const queryXml = text(q, 'query');
      if (!queryXml) {
        notes.push(`${panelName}: the chart has no query; skipped.`);
        continue;
      }
      const mql = parseMql(queryXml);
      const domain = await ctx.domainFor(mql.domain, mql.model);
      if (!domain) {
        notes.push(`${panelName}: the metadata model ${mql.domain}/${mql.model} isn’t on this server; skipped.`);
        continue;
      }
      const cols = all(q, 'cols').flatMap((c) => kids(c));
      const colInfo = (id: string) => cols.find((c) => text(c, 'id') === id);
      const report = reportFromMql(mql, domain, panelName, (cid) => ({ name: text(colInfo(cid), 'name'), type: text(colInfo(cid), 'type') }));
      if (mql.conditions.length) notes.push(`${panelName}: the chart’s query conditions (${mql.conditions.join('; ')}) aren’t carried over.`);
      const path = uniquePath(fileName(panelName), ctx.prptReports ? 'prpt' : 'xtable');
      files.push({ path, content: JSON.stringify(report, null, 2) });
      const plot = kids(kid(w, 'chartModel')).map((c) => c.localName).find((n) => /Plot$/.test(n)) ?? 'chart';
      notes.push(`${panelName}: the ${plot === 'dialPlot' ? 'dial' : plot.replace(/Plot$/, '')} chart is shown as a table of the same query${plot === 'dialPlot' ? '; its colour ranges aren’t carried over' : ''}.`);
      widgets.push({ id, type: 'report', title: panelName, showTitle: true, path });
      panelOf[id] = panel;
    } else if (CONTROLS[type]) {
      const ddParam = text(w, 'parameter');
      if (!ddParam) {
        notes.push(t('importer.filterNoParam', { type }));
        continue;
      }
      const name = param(ddParam);
      const cfg = CONTROLS[type];
      const multi = text(w, 'isMultiple') ? text(w, 'isMultiple') === 'true' : cfg.multi;
      const filterTitle = text(w, 'title') || names.get(ddKey(ddParam))!.label;
      const mqlText = params.find((p) => p.name === 'mql')?.c;
      let source: NonNullable<DashboardWidget['prompt']>['source'];
      if (mqlText) {
        const mql = parseMql(mqlText);
        const domain = await ctx.domainFor(mql.domain, mql.model);
        const sel = mql.selections[0];
        if (!domain || !sel) {
          notes.push(`${filterTitle}: the metadata model ${mql.domain}/${mql.model} isn’t on this server; the filter was skipped.`);
          continue;
        }
        source = { type: 'meta', domain, model: mql.model, column: sel.column, category: sel.view };
        // a list whose query takes another filter's value depends on that filter
        const deps = Object.keys(paramColumns(mql))
          .map((mp) => params.find((p) => p.name === `__dollar_${mp}` || p.name === `$${mp}`)?.v)
          .filter((v): v is string => !!v)
          .map((v) => param(v));
        if (deps.length) names.get(ddKey(ddParam))!.dependsOn = deps;
      } else if (cfg.control === 'text') {
        source = { type: 'static', values: [] };
      } else {
        notes.push(`${filterTitle}: only filters with a metadata list carry over; this one was skipped.`);
        continue;
      }
      widgets.push({ id, type: 'prompt', title: filterTitle, showTitle: true, prompt: { parameter: name, control: cfg.control, multi, source } });
      filters.push(id);
    } else {
      notes.push(`${panelName || type}: ${type} panels aren’t supported; skipped.`);
    }
  }

  // layout: filters in a row on top, panels from the template below
  const lg: DashboardLayoutItem[] = [];
  const top = filters.length ? FILTER_ROW : 0;
  split(12, filters.map(() => 1)).forEach((w, i, arr) => lg.push({ i: filters[i], x: arr.slice(0, i).reduce((a, b) => a + b, 0), y: 0, w, h: FILTER_ROW }));
  const used = [...new Set(Object.values(panelOf))].filter((p) => p > 0).sort((a, b) => a - b);
  const template = text(root, 'template-ref');
  const cells = templateCells(template, used, top, ROWS, panelFlex);
  for (const [wid, p] of Object.entries(panelOf)) {
    const c = cells.find((x) => x.panel === p);
    if (c) lg.push({ i: wid, x: c.x, y: c.y, w: c.w, h: c.h });
    else lg.push({ i: wid, x: 0, y: top + ROWS, w: 12, h: 8 });
  }

  const usedParams = new Set(widgets.flatMap((w) => [...(w.bindings ?? []).map((b) => b.parameter), w.linkParameter ?? '', w.prompt?.parameter ?? '']));
  for (const [key, def] of declared) {
    if (!names.has(key) || !usedParams.has(names.get(key)!.name)) notes.push(def ? t('importer.paramDroppedDefault', { name: friendlyName(key).label, value: def }) : t('importer.paramDropped', { name: friendlyName(key).label }));
  }
  const theme = text(root, 'theme-ref');
  if (theme && !/crystal/i.test(theme)) notes.push(t('importer.theme', { theme }));

  const dashboard: DashboardSpec = {
    version: 2,
    kind: 'dashboard',
    title,
    ...(text(kid(root, 'documentation'), 'description') ? { description: text(kid(root, 'documentation'), 'description') } : {}),
    theme: 'light',
    rowHeight: 40,
    pages: [{ id: 'p1', title: t('defaults.page', { n: 1 }), layouts: { lg } }],
    widgets,
    parameters: [...names.values()].filter((p) => usedParams.has(p.name)),
  };
  return { dashboard, files, notes };
}

/** A report over a metadata query: its selections as columns, sorted as the query sorts. */
export function reportFromMql(mql: Mql, domain: string, title: string, info: (column: string) => { name: string; type: string }): ReportSpec {
  const columns: ReportColumn[] = mql.selections.map((s, i) => {
    const { name, type } = info(s.column);
    const numeric = /FLOAT|NUMERIC|INTEGER|DECIMAL|BIGINT/i.test(type) || s.aggregation !== 'NONE';
    const agg = AGGREGATION[s.aggregation] ?? 'NONE';
    const order = mql.orders.find((o) => o.column === s.column);
    return {
      id: `c${i + 1}`,
      column: s.column,
      category: s.view,
      caption: agg === 'NONE' ? name || s.column : `${name || s.column} (${agg.toLowerCase()})`,
      dataType: numeric ? 'NUMERIC' : 'STRING',
      aggregation: agg,
      summary: 'NONE',
      ...(order ? { sort: order.direction === 'DESC' ? ('DESC' as const) : ('ASC' as const) } : {}),
      ...(numeric ? { format: { category: 'number' as const, decimals: 2 } } : {}),
    } as ReportColumn;
  });
  return {
    version: 1, kind: 'report', title, domain, model: mql.model, columns, groups: [], filters: [],
    options: { distinct: false, rowLimit: 1000, pageSize: 50, template: 'clean', showGrandTotal: false, showRowNumbers: false },
  };
}
