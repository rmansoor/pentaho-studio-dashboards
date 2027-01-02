/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { useConsoleModal } from '@studio/common/lib/consoleModal';
import { Download, X } from 'lucide-react';
import { useState } from 'react';
import { createPortal } from 'react-dom';
import { Button, ErrorBox, IconButton, Spinner } from '@studio/common/components/ui';
import { describeFilter } from '@studio/common/analyzer/describe';
import { olapApi } from '@studio/common/lib/api';
import { drillThrough } from './lookups';
import { detailsQuery, sameNumber, type DetailsPlan } from '@studio/common/lib/details';
import { formatValue } from '@studio/common/lib/format';
import type { CubeMeta, ReportSpec } from '@studio/common/lib/types';
import { useReportResult } from '@studio/common/report/ReportView';
import { detailFields } from './drill';
import { currentLocale } from '@studio/common/lib/i18n';
import { csvStyle, PLAIN_CSV, type CsvStyle } from '@studio/common/lib/localeFormats';
import { widgetsTexts as t } from '../i18n/widgets';

/** What the drawer lists: a cube cell's fact rows (drill-through), or the rows behind a report line. */
export type DetailSource = { kind: 'olap'; catalog: string; plan: DetailsPlan; value: number | null; meta: CubeMeta } | { kind: 'report'; spec: ReportSpec };

export const DETAIL_LIMIT = 500;

interface Table {
  columns: string[];
  rows: unknown[][];
  truncated: boolean;
  format?: (v: unknown, col: number) => string;
}

/**
 * Text for a CSV cell, quoted when it holds a comma, quote or line break. Text starting with = + - @ (or a tab or
 * carriage return) gets a leading apostrophe, so Excel and Sheets show it instead of running it as a formula; numbers
 * are written as they are.
 */
export function csvCell(v: unknown, style: CsvStyle = PLAIN_CSV): string {
  if (v === null || v === undefined) return '';
  let t = typeof v === 'number' && style.decimal !== '.' ? String(v).replace('.', style.decimal) : String(v);
  if (typeof v === 'string' && /^[=+\-@\t\r]/.test(t)) t = `'${t}`;
  return /["\r\n]/.test(t) || t.includes(style.delimiter) ? `"${t.replace(/"/g, '""')}"` : t;
}

/** A file name for the rows behind a value: "details-sales-emea-2004.csv". */
export function csvName(title: string): string {
  const stem = title.normalize('NFKD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 60);
  return `details${stem ? `-${stem}` : ''}.csv`;
}
/** CWBA-1463: in the viewer's CSV style (de: ";" between values, "1234,5"), so it opens right in their spreadsheet. */
export const toCsv = (columns: string[], rows: unknown[][], style: CsvStyle = csvStyle()) =>
  [columns, ...rows].map((r) => r.map((v) => csvCell(v, style)).join(style.delimiter)).join('\r\n');

/**
 * The detail drawer (CWBA-146): a side panel with the rows behind a clicked number, the first 500, with CSV export.
 */
export function DetailDrawer({ source, title, note, onClose }: { source: DetailSource | null; title: string; note?: string; onClose: () => void }) {
  // CWBA-829: the Helix console dims and blocks its chrome while this drawer covers the page.
  useConsoleModal(source !== null);
  if (!source) return null;
  return createPortal(
    <div className="fixed inset-0 z-40 flex justify-end bg-black/20" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <aside role="dialog" aria-label={t('details.title')} className="flex h-full w-[min(760px,95vw)] flex-col border-l border-line bg-surface shadow-xl" onKeyDown={(e) => e.key === 'Escape' && onClose()}>
        <header className="flex items-start gap-2 border-b border-line px-4 py-3">
          <div className="min-w-0 flex-1">
            <h2 className="text-base font-semibold text-ink">{t('details.title')}</h2>
            <p className="truncate text-xs text-ink-soft" title={title}>{title}</p>
          </div>
          <IconButton label={t('details.close')} onClick={onClose} autoFocus><X size={16} /></IconButton>
        </header>
        {source.kind === 'olap' ? <OlapRows source={source} note={note} file={csvName(title)} /> : <ReportRows spec={source.spec} note={note} file={csvName(title)} />}
      </aside>
    </div>,
    document.body,
  );
}

/** What the details endpoint may add: a short text when the rows and the number don't match. */
type DrillAnswer = Awaited<ReturnType<typeof olapApi.drillThrough>> & { note?: string };

function OlapRows({ source, note, file }: { source: Extract<DetailSource, { kind: 'olap' }>; note?: string; file: string }) {
  const { catalog, plan, value, meta } = source;
  // "without this filter" holds for the number it was said about
  const [agreed, setAgreed] = useState<DetailsPlan | null>(null);
  // every filter the viewer sees, those by value looked up first, and what the cube gives for the rows' cell
  const found = useQuery({
    queryKey: ['details', catalog, plan],
    queryFn: async () => {
      const d = await detailsQuery(plan, (mdx) => olapApi.query(catalog, mdx));
      return { ...d, value: d.mdx ? (await olapApi.query(catalog, d.mdx)).cells[0]?.[0]?.[0] ?? null : null };
    },
    retry: false,
    staleTime: 60_000,
  });
  const leftOut = found.data?.leftOut.map((f) => describeFilter(f, (u) => meta.measures.find((m) => m.uniqueName === u)?.caption ?? u)).join('; ');
  const mdx = found.data?.mdx && (!leftOut || agreed === plan) ? found.data.mdx : null;
  const q = useQuery({
    queryKey: ['drill', catalog, mdx],
    // with every column; if the cube can't return them, the rows Mondrian gives by default
    queryFn: async (): Promise<DrillAnswer & { narrow: boolean }> => {
      try {
        return { ...(await drillThrough(catalog, mdx!, DETAIL_LIMIT, detailFields(meta))), narrow: false };
      } catch {
        return { ...(await drillThrough(catalog, mdx!, DETAIL_LIMIT)), narrow: true };
      }
    },
    enabled: !!mdx,
    retry: false,
    staleTime: 60_000,
  });
  const error = found.error ?? q.error;
  if (error) return <div className="p-4"><ErrorBox error={error} /></div>;
  if (!found.data || (mdx && !q.data)) return <div className="p-4"><Spinner label={t('details.fetching')} /></div>;
  if (!found.data.mdx) return <p className="p-4 text-sm text-ink-soft">{t('details.noRows')}</p>;
  const number = (v: unknown) => (typeof v === 'number' ? new Intl.NumberFormat(currentLocale()).format(v) : t('details.emptyValue'));
  return (
    <>
      {leftOut && (
        <Notice>
          <p>{t('details.leftOut', { filters: leftOut })}</p>
          {!mdx && <Button className="mt-2" size="sm" onClick={() => setAgreed(plan)}>{t('details.showWithout')}</Button>}
        </Notice>
      )}
      {!leftOut && !sameNumber(found.data.value, value) && (
        <Notice>{t('details.mismatch', { found: number(found.data.value), clicked: number(value) })}</Notice>
      )}
      {q.data?.note && <Notice>{q.data.note}</Notice>}
      {q.data && <Rows table={q.data} file={file} note={[q.data.narrow ? t('details.narrow') : '', note ?? ''].filter(Boolean).join(' · ') || undefined} />}
    </>
  );
}

const Notice = ({ children }: { children: React.ReactNode }) => (
  <div role="alert" className="mx-4 mt-3 rounded-md border border-line bg-sunken p-3 text-sm text-ink">{children}</div>
);

function ReportRows({ spec, note, file }: { spec: ReportSpec; note?: string; file: string }) {
  const res = useReportResult(spec);
  if (res.error) return <div className="p-4"><ErrorBox error={res.error} /></div>;
  if (!res.data) return <div className="p-4"><Spinner label={t('details.fetching')} /></div>;
  const table: Table = {
    columns: spec.columns.map((c) => c.caption),
    rows: res.data.rows,
    truncated: res.data.truncated,
    format: (v, i) => formatValue(v, spec.columns[i]?.dataType ?? 'STRING', spec.columns[i]?.format),
  };
  return <Rows table={table} note={note} file={file} />;
}

function Rows({ table, note, file }: { table: Table; note?: string; file: string }) {
  const show = (v: unknown, i: number) => (v === null || v === undefined ? '' : table.format ? table.format(v, i) : String(v));
  const download = () => {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([toCsv(table.columns, table.rows)], { type: 'text/csv' }));
    a.download = file;
    a.click();
    URL.revokeObjectURL(a.href);
  };
  return (
    <>
      <div className="flex items-center gap-2 px-4 py-2 text-xs text-ink-soft">
        <span className="flex-1" data-detail-count={table.rows.length}>
          {t(table.truncated ? 'details.rowsFirst' : 'details.rows', { count: table.rows.length, limit: DETAIL_LIMIT })}
          {note ? ` · ${note}` : ''}
        </span>
        <Button size="sm" onClick={download} disabled={!table.rows.length}><Download size={14} /> {t('details.download')}</Button>
      </div>
      <div className="min-h-0 flex-1 overflow-auto border-t border-line">
        <table className="pivot w-full text-xs">
          <thead className="sticky top-0 bg-surface"><tr>{table.columns.map((c, i) => <th key={i}>{c}</th>)}</tr></thead>
          <tbody>{table.rows.map((r, i) => <tr key={i}>{r.map((v, j) => <td key={j} className={typeof v === 'number' ? 'num' : ''}>{show(v, j)}</td>)}</tr>)}</tbody>
        </table>
      </div>
    </>
  );
}
