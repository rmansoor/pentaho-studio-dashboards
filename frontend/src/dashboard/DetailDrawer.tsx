import { useQuery } from '@tanstack/react-query';
import { Download, X } from 'lucide-react';
import { createPortal } from 'react-dom';
import { Button, ErrorBox, IconButton, Spinner } from '@studio/common/components/ui';
import { olapApi } from '@studio/common/lib/api';
import { formatValue } from '@studio/common/lib/format';
import type { ReportSpec } from '@studio/common/lib/types';
import { useReportResult } from '@studio/common/report/ReportView';

/** What the drawer lists: a cube cell's fact rows (drill-through), or the rows behind a report line. */
export type DetailSource = { kind: 'olap'; catalog: string; mdx: string; fields?: string[] } | { kind: 'report'; spec: ReportSpec };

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
export function csvCell(v: unknown): string {
  if (v === null || v === undefined) return '';
  let t = String(v);
  if (typeof v === 'string' && /^[=+\-@\t\r]/.test(t)) t = `'${t}`;
  return /[",\r\n]/.test(t) ? `"${t.replace(/"/g, '""')}"` : t;
}

/** A file name for the rows behind a value: "details-sales-emea-2004.csv". */
export function csvName(title: string): string {
  const stem = title.normalize('NFKD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 60);
  return `details${stem ? `-${stem}` : ''}.csv`;
}
export const toCsv = (columns: string[], rows: unknown[][]) => [columns, ...rows].map((r) => r.map(csvCell).join(',')).join('\r\n');

/**
 * The detail drawer (CWBA-146): a side panel with the rows behind a clicked number, the first 500, with CSV export.
 */
export function DetailDrawer({ source, title, note, onClose }: { source: DetailSource | null; title: string; note?: string; onClose: () => void }) {
  if (!source) return null;
  return createPortal(
    <div className="fixed inset-0 z-40 flex justify-end bg-black/20" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <aside role="dialog" aria-label="Details" className="flex h-full w-[min(760px,95vw)] flex-col border-l border-line bg-surface shadow-xl" onKeyDown={(e) => e.key === 'Escape' && onClose()}>
        <header className="flex items-start gap-2 border-b border-line px-4 py-3">
          <div className="min-w-0 flex-1">
            <h2 className="text-base font-semibold text-ink">Details</h2>
            <p className="truncate text-xs text-ink-soft" title={title}>{title}</p>
          </div>
          <IconButton label="Close details" onClick={onClose} autoFocus><X size={16} /></IconButton>
        </header>
        {source.kind === 'olap' ? <OlapRows source={source} note={note} file={csvName(title)} /> : <ReportRows spec={source.spec} note={note} file={csvName(title)} />}
      </aside>
    </div>,
    document.body,
  );
}

function OlapRows({ source, note, file }: { source: Extract<DetailSource, { kind: 'olap' }>; note?: string; file: string }) {
  const q = useQuery({
    queryKey: ['drill', source.catalog, source.mdx, source.fields],
    // with the columns asked for; if the cube can't return them, the rows Mondrian gives by default
    queryFn: async () => {
      if (!source.fields?.length) return { ...(await olapApi.drillThrough(source.catalog, source.mdx, DETAIL_LIMIT)), narrow: false };
      try {
        return { ...(await olapApi.drillThrough(source.catalog, source.mdx, DETAIL_LIMIT, source.fields)), narrow: false };
      } catch {
        return { ...(await olapApi.drillThrough(source.catalog, source.mdx, DETAIL_LIMIT)), narrow: true };
      }
    },
    retry: false,
    staleTime: 60_000,
  });
  if (q.error) return <div className="p-4"><ErrorBox error={q.error} /></div>;
  if (!q.data) return <div className="p-4"><Spinner label="Fetching rows…" /></div>;
  return <Rows table={q.data} file={file} note={[q.data.narrow ? 'only the levels this value is split by' : '', note ?? ''].filter(Boolean).join(' · ') || undefined} />;
}

function ReportRows({ spec, note, file }: { spec: ReportSpec; note?: string; file: string }) {
  const res = useReportResult(spec);
  if (res.error) return <div className="p-4"><ErrorBox error={res.error} /></div>;
  if (!res.data) return <div className="p-4"><Spinner label="Fetching rows…" /></div>;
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
          {table.rows.length.toLocaleString()} {table.rows.length === 1 ? 'row' : 'rows'}
          {table.truncated ? ` (the first ${DETAIL_LIMIT.toLocaleString()})` : ''}
          {note ? ` · ${note}` : ''}
        </span>
        <Button size="sm" onClick={download} disabled={!table.rows.length}><Download size={14} /> Download CSV</Button>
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
