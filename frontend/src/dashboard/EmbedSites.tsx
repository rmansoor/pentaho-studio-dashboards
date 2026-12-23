import { useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Globe } from 'lucide-react';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { Button, Modal, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';

/** CWBA-715: whether sites on other domains may show this server's dashboards, as the signed-in user sees it. */
export interface EmbedStatus {
  enabled: boolean;
  origins: string[];
  hours: number;
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/embed`;

export const embedSitesApi = {
  status: () => getJson<EmbedStatus>(`${url}/status`),
  /** Stops every site that shows one of the user's dashboards; they must ask the user again. */
  revokeAll: async () => {
    const res = await send('POST', `${url}/revoke`, { body: '{}', headers: { 'Content-Type': 'application/json' } });
    if (!res.ok) throw new Error(String(res.status));
  },
};

export function useEmbedStatus() {
  return useQuery({ queryKey: ['embed-status'], queryFn: embedSitesApi.status, staleTime: 5 * 60_000, retry: false });
}

/** Which other sites may show dashboards, and a button that stops every one showing the user's. */
export function EmbedSitesDialog({ open, onClose, status }: { open: boolean; onClose: () => void; status: EmbedStatus }) {
  const [busy, setBusy] = useState(false);
  const stop = async () => {
    setBusy(true);
    try {
      await embedSitesApi.revokeAll();
      toast(t('embedSites.stopped'));
      onClose();
    } catch {
      toast(t('embedSites.failed'));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('embedSites.title')} description={t('embedSites.description', { hours: status.hours })} width={480}
      footer={<Button variant="primary" disabled={busy} onClick={stop}>{t('embedSites.stop')}</Button>}>
      <p className="mb-2 text-sm text-ink-soft">{t('embedSites.sites')}</p>
      <ul className="mb-3 list-disc pl-5 font-mono text-xs" data-testid="embed-sites">
        {status.origins.map((o) => <li key={o}>{o}</li>)}
      </ul>
      <p className="text-sm text-ink-soft">{t('embedSites.stopHint')}</p>
    </Modal>
  );
}

/** The header button: shown only when other sites may show dashboards. */
export function EmbedSitesButton({ render }: { render: (open: () => void) => ReactNode }) {
  const status = useEmbedStatus();
  const [open, setOpen] = useState(false);
  if (!status.data?.enabled) return null;
  return (
    <>
      {render(() => setOpen(true))}
      <EmbedSitesDialog open={open} onClose={() => setOpen(false)} status={status.data} />
    </>
  );
}

export { Globe as EmbedSitesIcon };
