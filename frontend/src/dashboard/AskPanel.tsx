import { useQueryClient } from '@tanstack/react-query';
import { ChevronDown, ChevronRight, MessageCircleQuestion, Plus, X } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { analysisExec } from '@studio/common/analyzer/exec';
import { Button, IconButton, Spinner, cx, inputCls } from '@studio/common/components/ui';
import { olapApi } from '@studio/common/lib/api';
import { exists, homeFolder, saveFile } from '@studio/common/lib/repo';
import type { CubeMeta, DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import { assistantApi, fileStem } from './assistant';
import { askDashboard, asWidgetSpec, cubeFilters, type Answer, type AskFigure, type RanQuery } from './askDashboard';
import { useWidgetSources } from './FilterPicker';
import type { ParamState } from './params';

const EXAMPLES = ['Why did sales dip in the latest month?', 'Which territory grew the most last year?', 'What were the top 3 product lines in 2004?'];

interface Turn {
  question: string;
  answer?: Answer;
  error?: string;
}

/**
 * Ask this dashboard (CWBA-157): a side panel where a viewer asks questions about the dashboard's cube, within the
 * filters set now. Each answer shows its figures and the queries it ran (with their numbers and MDX), and any query
 * can be added to the dashboard as a widget.
 */
export function AskPanel({ open, onClose, spec, params, folder, onCreated }: {
  open: boolean;
  onClose: () => void;
  spec: DashboardSpec;
  /** The filters as the viewer has them now (periods resolved). */
  params: ParamState;
  folder: string | null;
  onCreated: (w: { path: string; title: string; bindings: NonNullable<DashboardWidget['bindings']> }) => void;
}) {
  const qc = useQueryClient();
  const { sources, loading } = useWidgetSources(spec, open);
  // the dashboard's cubes, the one most widgets read first
  const cubes = useMemo(() => {
    const by = new Map<string, { catalog: string; cube: string; meta: CubeMeta; widgetIds: string[] }>();
    for (const s of sources) {
      if (s.kind !== 'olap') continue;
      const k = `${s.catalog}|${s.cube}`;
      const e = by.get(k) ?? { catalog: s.catalog, cube: s.cube, meta: s.meta, widgetIds: [] };
      e.widgetIds.push(s.widgetId);
      by.set(k, e);
    }
    return [...by.values()].sort((a, b) => b.widgetIds.length - a.widgetIds.length);
  }, [sources]);
  const [cubeKey, setCubeKey] = useState('');
  const cube = cubes.find((c) => `${c.catalog}|${c.cube}` === cubeKey) ?? cubes[0];
  const [question, setQuestion] = useState('');
  const [turns, setTurns] = useState<Turn[]>([]);
  const [busy, setBusy] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    const esc = (e: KeyboardEvent) => e.key === 'Escape' && !busy && onClose();
    window.addEventListener('keydown', esc);
    return () => window.removeEventListener('keydown', esc);
  }, [open, busy, onClose]);

  const ask = async () => {
    const q = question.trim();
    if (!q || !cube || busy) return;
    setQuestion('');
    setTurns((t) => [...t, { question: q }]);
    const { filters, described } = cubeFilters(spec, cube.widgetIds, params);
    const context = { title: spec.title, widgets: spec.widgets.filter((w) => w.type !== 'section' && w.type !== 'container').map((w) => `${w.title} (${w.type === 'prompt' ? 'filter' : w.type})`), filters: described };
    try {
      const answer = await askDashboard(q, cube.meta, context, filters, {
        step: async (body) => (await assistantApi.ask({ ...body, source: { kind: 'olap', catalog: cube.catalog, cube: cube.cube } })).step,
        members: async (level) => (await olapApi.members(cube.catalog, cube.cube, level, undefined, 1000)).members,
        runMdx: (mdx) => olapApi.query(cube.catalog, mdx),
        onStep: setBusy,
      });
      setTurns((t) => t.map((x, i) => (i === t.length - 1 ? { ...x, answer } : x)));
    } catch (e) {
      setTurns((t) => t.map((x, i) => (i === t.length - 1 ? { ...x, error: e instanceof Error ? e.message : String(e) } : x)));
    } finally {
      setBusy(null);
    }
  };

  const addAsWidget = async (q: RanQuery) => {
    if (!q.spec || !cube) return;
    const saved = asWidgetSpec(q.spec);
    const dir = folder ?? (await homeFolder());
    const stem = fileStem(saved.title);
    let path = `${dir}/${stem}.xview`;
    for (let n = 2; await exists(path); n++) path = `${dir}/${stem} (${n}).xview`;
    await saveFile(path, JSON.stringify({ ...saved, exec: analysisExec(saved, cube.meta) }, null, 2));
    void qc.invalidateQueries({ queryKey: ['file', path] });
    onCreated({ path, title: saved.title, bindings: cubeFilters(spec, cube.widgetIds, params).bindings });
  };

  if (!open) return null;
  return createPortal(
    <div className="fixed inset-y-0 right-0 z-40 flex w-[min(520px,95vw)] flex-col border-l border-line bg-surface shadow-xl" role="dialog" aria-label="Ask this dashboard">
      <div className="flex h-11 shrink-0 items-center gap-2 border-b border-line px-3">
        <MessageCircleQuestion size={16} className="text-accent" />
        <span className="flex-1 text-sm font-semibold">Ask this dashboard</span>
        <IconButton label="Close" onClick={onClose}><X size={16} /></IconButton>
      </div>
      <div className="min-h-0 flex-1 space-y-4 overflow-auto p-3" aria-live="polite">
        {loading && !cube && <Spinner label="Reading the dashboard’s data…" />}
        {!loading && !cube && <p className="text-sm text-ink-soft">Questions work on dashboards with analyses on a cube.</p>}
        {cube && !turns.length && (
          <div className="text-sm text-ink-soft">
            <p className="mb-2">Ask about the numbers on this dashboard. Answers use the filters you’ve set and show the queries they ran.</p>
            <p className="mb-1 text-xs">For example:</p>
            <ul className="space-y-1">
              {EXAMPLES.map((e) => <li key={e}><button className="text-left text-accent hover:underline" onClick={() => setQuestion(e)}>{e}</button></li>)}
            </ul>
          </div>
        )}
        {turns.map((t, i) => (
          <div key={i} className="space-y-2">
            <p className="ml-8 rounded-lg bg-accent-soft px-3 py-2 text-sm">{t.question}</p>
            {t.error && <p role="alert" className="rounded-md bg-danger/10 px-3 py-2 text-sm text-danger">{t.error}</p>}
            {t.answer && <AnswerCard answer={t.answer} onAdd={addAsWidget} />}
            {!t.answer && !t.error && busy && i === turns.length - 1 && <Spinner label={`${busy}…`} />}
          </div>
        ))}
      </div>
      <div className="shrink-0 border-t border-line p-3">
        {cubes.length > 1 && (
          <select className={cx(inputCls, 'mb-2 h-8')} aria-label="Cube" value={cube ? `${cube.catalog}|${cube.cube}` : ''} onChange={(e) => setCubeKey(e.target.value)}>
            {cubes.map((c) => <option key={`${c.catalog}|${c.cube}`} value={`${c.catalog}|${c.cube}`}>{c.meta.caption || c.cube}</option>)}
          </select>
        )}
        <div className="flex gap-2">
          <textarea
            className={cx(inputCls, 'h-16 flex-1 py-2')}
            aria-label="Your question"
            placeholder={EXAMPLES[0]}
            maxLength={1000}
            value={question}
            disabled={!cube}
            onChange={(e) => setQuestion(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); void ask(); } }}
          />
          <Button variant="primary" disabled={!cube || !question.trim() || !!busy} onClick={() => void ask()}>Ask</Button>
        </div>
        <p className="mt-1 text-[11px] text-ink-faint">Answers come from the dashboard’s data, run as you. The questions and the numbers they use go to the assistant’s service.</p>
      </div>
    </div>,
    document.body,
  );
}

const fmt = (v: string) => {
  const n = Number(v.replace(/,/g, ''));
  return Number.isFinite(n) ? n.toLocaleString(undefined, { maximumFractionDigits: 2 }) : v;
};

/** How a worked-out figure was reached, as the server checked it ("1,111,260.1 − 877,418.97"); empty for a copied value. */
export function arithmetic(f: AskFigure): string {
  const [a, b] = (f.of ?? []).map(fmt);
  switch (f.op) {
    case 'difference': return `${a} − ${b}${f.direction === 'down' ? ' (a fall)' : ''}`;
    case 'sum': return (f.of ?? []).map(fmt).join(' + ');
    case 'ratio': return `${a} ÷ ${b}`;
    case 'percent': return `${a} as a % of ${b}`;
    case 'percent_change': return `% change from ${b} to ${a}${f.direction === 'down' ? ' (a fall)' : ''}`;
    case 'share': return `${a} as a % of the ${f.column} total`;
    case 'total': return `total of ${f.column}`;
    case 'max': return f.of?.length ? `highest of ${f.of.map(fmt).join(', ')}` : `highest ${f.column}`;
    case 'min': return f.of?.length ? `lowest of ${f.of.map(fmt).join(', ')}` : `lowest ${f.column}`;
    default: return '';
  }
}

function AnswerCard({ answer, onAdd }: { answer: Answer; onAdd: (q: RanQuery) => void }) {
  const [show, setShow] = useState(false);
  const titleOf = (id: string) => answer.queries.find((q) => q.id === id)?.title ?? id;
  return (
    <div className="mr-4 space-y-2 rounded-lg border border-line px-3 py-2 text-sm" data-answer>
      <p className="whitespace-pre-wrap">{answer.text}</p>
      {answer.figures.length > 0 && (
        <ul className="space-y-0.5 text-xs" aria-label="Figures">
          {answer.figures.map((f, i) => (
            <li key={i}>
              <span className="font-medium tabular-nums">{fmt(f.value)}{f.op === 'percent' || f.op === 'percent_change' || f.op === 'share' ? '%' : ''}</span>{' '}
              <span className="text-ink-soft">{f.label}{arithmetic(f) && <> · <span className="tabular-nums">{arithmetic(f)}</span></>} · from “{titleOf(f.query)}”</span>
            </li>
          ))}
        </ul>
      )}
      {answer.problem && <p className="text-xs text-ink-soft">{answer.problem}</p>}
      {answer.queries.length > 0 && (
        <button className="inline-flex items-center gap-1 text-xs text-accent hover:underline" onClick={() => setShow(!show)} aria-expanded={show}>
          {show ? <ChevronDown size={12} /> : <ChevronRight size={12} />} Queries it ran ({answer.queries.length})
        </button>
      )}
      {show && answer.queries.map((q) => (
        <div key={q.id} className="rounded-md bg-sunken p-2 text-xs" data-query={q.id}>
          <div className="mb-1 flex items-center gap-2">
            <span className="flex-1 font-medium">{q.title}</span>
            {q.spec && <Button size="sm" variant="ghost" onClick={() => onAdd(q)}><Plus size={12} /> Add as widget</Button>}
          </div>
          {q.result.error ? (
            <p className="text-danger">{q.result.error}</p>
          ) : (
            <table className="w-full tabular-nums">
              <thead><tr>{q.result.columns?.map((c, i) => <th key={i} className={cx('py-0.5 font-medium', i ? 'text-right' : 'text-left')}>{c}</th>)}</tr></thead>
              <tbody>
                {q.result.rows?.slice(0, 12).map((r, i) => (
                  <tr key={i}>{r.map((c, j) => <td key={j} className={cx('py-0.5', j ? 'text-right' : 'text-left')}>{typeof c === 'number' ? c.toLocaleString(undefined, { maximumFractionDigits: 2 }) : c ?? ''}</td>)}</tr>
                ))}
              </tbody>
            </table>
          )}
          {(q.result.rows?.length ?? 0) > 12 && <p className="mt-1 text-ink-faint">and {q.result.rows!.length - 12} more rows</p>}
          {q.mdx && (
            <details className="mt-1">
              <summary className="cursor-pointer text-ink-soft">MDX</summary>
              <pre className="mt-1 whitespace-pre-wrap break-all font-mono text-[10px]">{q.mdx}</pre>
            </details>
          )}
        </div>
      ))}
    </div>
  );
}
