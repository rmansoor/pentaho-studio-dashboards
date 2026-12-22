import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Modal, toast } from '@studio/common/components/ui';
import { CONTEXT, getJson, postJson } from '@studio/common/lib/api';
import { currentLocale } from '@studio/common/lib/i18n';
import { dashboardTexts as t } from '../i18n/dashboard';

const URL = `${CONTEXT}/plugin/studio-dashboards/api/system/settings-restore`;
const LABEL: Record<string, () => string> = {
  'load-time-queries.json': () => t('restore.loadQueries'),
  'widget-assistant.json': () => t('restore.assistant'),
  'dashboard-builder.json': () => t('restore.builder'),
};
const labelOf = (name: string) => LABEL[name]?.() ?? name;
const list = (names: string[]) => new Intl.ListFormat(currentLocale(), { type: 'unit' }).format(names);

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
      toast(r.restored.length ? t('restore.restored', { names: list(r.restored.map(labelOf)) }) : t('restore.nothing'));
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
      <div role="region" aria-label={t('restore.region')} className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-accent-soft px-4 py-1.5 text-xs">
        <span>{t('restore.waiting', { count: waiting.length, names: list(waiting.map((w) => labelOf(w.name))) })}</span>
        <Button size="sm" variant="primary" className="ml-auto" onClick={() => setOpen(true)}>{t('restore.review')}</Button>
      </div>
      <Modal
        open={open}
        onOpenChange={(o) => !o && setOpen(false)}
        title={t('restore.title')}
        width={760}
        footer={
          <>
            <Button onClick={() => setOpen(false)}>{t('restore.cancel')}</Button>
            <Button variant="primary" disabled={!ticked.size || restore.isPending} onClick={() => restore.mutate([...ticked])}>{t('restore.restoreTicked')}</Button>
          </>
        }
      >
        <p className="mb-3 text-sm text-ink-soft">
          {t('restore.intro')}
        </p>
        <div className="space-y-3">
          {waiting.map((w) => (
            <section key={w.name} className="rounded-md border border-line p-3" aria-label={labelOf(w.name)}>
              <label className="flex items-center gap-2 text-sm font-medium">
                <input type="checkbox" checked={ticked.has(w.name)} onChange={(e) => tick(w.name, e.target.checked)} aria-label={t('restore.restoreOne', { name: labelOf(w.name) })} />
                {labelOf(w.name)}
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
            <div><span className="font-medium">{q.name || t('restore.noName')}</span> <span className="text-ink-soft">{t('restore.on', { connection: q.connection || t('restore.noConnection') })}</span></div>
            <pre className="mt-1 max-h-40 overflow-auto whitespace-pre-wrap break-all rounded bg-sunken p-2 font-mono text-[11px]">{q.sql}</pre>
          </li>
        ))}
      </ul>
    ) : <p className="mt-1 text-xs text-ink-soft">{t('restore.noQueries')}</p>;
  if ('onlyCertified' in p) return <p className="mt-1 text-xs">{t('restore.onlyCertified')} <b>{p.onlyCertified ? t('restore.isOn') : t('restore.isOff')}</b></p>;
  return (
    <dl className="mt-2 grid grid-cols-[max-content_1fr] gap-x-3 gap-y-0.5 text-xs">
      <dt className="text-ink-soft">{t('restore.service')}</dt><dd>{p.provider ?? '—'}</dd>
      <dt className="text-ink-soft">{t('restore.model')}</dt><dd>{p.model ?? '—'}</dd>
      <dt className="text-ink-soft">{t('restore.assistantOn')}</dt><dd>{p.on ? t('restore.yes') : t('restore.no')}</dd>
      <dt className="text-ink-soft">{t('restore.insightsSend')}</dt><dd>{p.insightsSendData ? t('restore.yes') : t('restore.no')}</dd>
      <dt className="text-ink-soft">{t('restore.askSends')}</dt><dd>{p.askSendsData ? t('restore.yes') : t('restore.no')}</dd>
      <dt className="text-ink-soft">{t('restore.key')}</dt><dd>{p.hasKey ? t('restore.keySaved') : t('restore.keyNone')}</dd>
    </dl>
  );
}
