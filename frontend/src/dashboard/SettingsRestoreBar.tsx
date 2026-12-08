import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Modal, toast } from '@studio/common/components/ui';
import { CONTEXT, getJson, postJson } from '@studio/common/lib/api';

const URL = `${CONTEXT}/plugin/studio-dashboards/api/system/settings-restore`;
const LABEL: Record<string, string> = {
  'load-time-queries.json': 'Load-time queries',
  'widget-assistant.json': 'Assistant settings',
  'dashboard-builder.json': 'Dashboard builder settings',
};

type Preview =
  | { queries: { name: string; connection: string; sql: string }[] }
  | { provider?: string; model?: string; on?: boolean; insightsSendData?: boolean; askSendsData?: boolean; hasKey?: boolean }
  | { onlyCertified: boolean }
  | { error: string };
interface Waiting {
  name: string;
  preview: Preview;
}

/**
 * Administrators only (the endpoint refuses everyone else, and then nothing shows): settings saved in the repository
 * before they moved to the server's file system, waiting because nothing shows an administrator wrote them last. The
 * old copies could also have been changed by authors, so each is shown in full (never the assistant's key) and only
 * the ones ticked are restored.
 */
export function SettingsRestoreBar() {
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [ticked, setTicked] = useState<Set<string>>(new Set());
  const pending = useQuery({ queryKey: ['settings-restore'], queryFn: () => getJson<{ pending: Waiting[] }>(URL), retry: false, staleTime: 5 * 60_000 });
  const restore = useMutation({
    mutationFn: (names: string[]) => postJson<{ restored: string[] }>(URL, { restore: names }),
    onSuccess: (r) => {
      toast(r.restored.length ? `Restored: ${r.restored.map((n) => LABEL[n] ?? n).join(', ')}.` : 'Nothing was restored.');
      setOpen(false);
      setTicked(new Set());
      for (const k of ['settings-restore', 'assistant-status', 'builder-settings', 'load-queries']) void qc.invalidateQueries({ queryKey: [k] });
    },
    onError: (e) => toast(e instanceof Error ? e.message : String(e), 'error'),
  });
  const waiting = pending.data?.pending ?? [];
  if (!waiting.length) return null;
  const tick = (n: string, on: boolean) => setTicked((t) => { const x = new Set(t); if (on) x.add(n); else x.delete(n); return x; });
  return (
    <>
      <div role="region" aria-label="Settings to restore" className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-accent-soft px-4 py-1.5 text-xs">
        <span>{waiting.map((w) => LABEL[w.name] ?? w.name).join(', ')} saved before this update {waiting.length > 1 ? 'are' : 'is'} off until you review and restore {waiting.length > 1 ? 'them' : 'it'}.</span>
        <Button size="sm" variant="primary" className="ml-auto" onClick={() => setOpen(true)}>Review…</Button>
      </div>
      <Modal
        open={open}
        onOpenChange={(o) => !o && setOpen(false)}
        title="Review settings saved before this update"
        width={760}
        footer={
          <>
            <Button onClick={() => setOpen(false)}>Cancel</Button>
            <Button variant="primary" disabled={!ticked.size || restore.isPending} onClick={() => restore.mutate([...ticked])}>Restore ticked</Button>
          </>
        }
      >
        <p className="mb-3 text-sm text-ink-soft">
          These settings were kept where authors could also change them, and nothing shows an administrator saved them last. Check each one; restore only what you recognise. What you don’t restore stays off until you save new settings.
        </p>
        <div className="space-y-3">
          {waiting.map((w) => (
            <section key={w.name} className="rounded-md border border-line p-3" aria-label={LABEL[w.name] ?? w.name}>
              <label className="flex items-center gap-2 text-sm font-medium">
                <input type="checkbox" checked={ticked.has(w.name)} onChange={(e) => tick(w.name, e.target.checked)} aria-label={`Restore ${LABEL[w.name] ?? w.name}`} />
                {LABEL[w.name] ?? w.name}
              </label>
              <PreviewOf p={w.preview} />
            </section>
          ))}
        </div>
      </Modal>
    </>
  );
}

function PreviewOf({ p }: { p: Preview }) {
  if ('error' in p) return <p className="mt-1 text-xs text-danger">{p.error}</p>;
  if ('queries' in p)
    return p.queries.length ? (
      <ul className="mt-2 space-y-2">
        {p.queries.map((q, i) => (
          <li key={i} className="text-xs">
            <div><span className="font-medium">{q.name || '(no name)'}</span> <span className="text-ink-soft">on {q.connection || '(no connection)'}</span></div>
            <pre className="mt-1 max-h-40 overflow-auto whitespace-pre-wrap break-all rounded bg-sunken p-2 font-mono text-[11px]">{q.sql}</pre>
          </li>
        ))}
      </ul>
    ) : <p className="mt-1 text-xs text-ink-soft">No queries.</p>;
  if ('onlyCertified' in p) return <p className="mt-1 text-xs">Only certified datasets in the dashboard builder: <b>{p.onlyCertified ? 'on' : 'off'}</b></p>;
  return (
    <dl className="mt-2 grid grid-cols-[max-content_1fr] gap-x-3 gap-y-0.5 text-xs">
      <dt className="text-ink-soft">Service</dt><dd>{p.provider ?? '—'}</dd>
      <dt className="text-ink-soft">Model</dt><dd>{p.model ?? '—'}</dd>
      <dt className="text-ink-soft">Assistant on</dt><dd>{p.on ? 'yes' : 'no'}</dd>
      <dt className="text-ink-soft">Insights send data</dt><dd>{p.insightsSendData ? 'yes' : 'no'}</dd>
      <dt className="text-ink-soft">Ask this dashboard sends data</dt><dd>{p.askSendsData ? 'yes' : 'no'}</dd>
      <dt className="text-ink-soft">Key</dt><dd>{p.hasKey ? 'saved (not shown)' : 'none'}</dd>
    </dl>
  );
}
