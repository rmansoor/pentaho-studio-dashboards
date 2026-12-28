/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Globe } from 'lucide-react';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { Button, Modal, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';
import { EmbedSitesAdmin } from './EmbedSitesAdmin';
import { EmbedGrantsAdmin } from './EmbedGrantsAdmin';
import { EmbedPersonGrants } from './EmbedPersonGrants';

/** CWBA-715: whether sites on other domains may show this server's dashboards, as the signed-in user sees it. */
export interface EmbedStatus {
  enabled: boolean;
  origins: string[];
  hours: number;
  /** Whether the user may change the sites per dashboard (CWBA-821). */
  admin?: boolean;
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/embed`;

export const embedSitesApi = {
  /** With a dashboard's path: the sites that may show that dashboard (CWBA-821). */
  status: (path?: string | null) => getJson<EmbedStatus>(`${url}/status${path ? `?path=${encodeURIComponent(path)}` : ''}`),
  /** Stops every site that shows one of the user's dashboards; they must ask the user again. */
  revokeAll: async () => {
    const res = await send('POST', `${url}/revoke`, { body: '{}', headers: { 'Content-Type': 'application/json' } });
    if (!res.ok) throw new Error(String(res.status));
  },
};

export function useEmbedStatus(path?: string | null) {
  return useQuery({ queryKey: ['embed-status', path ?? ''], queryFn: () => embedSitesApi.status(path), staleTime: 5 * 60_000, retry: false });
}

/** Which other sites may show dashboards, and a button that stops every one showing the user's. */
export function EmbedSitesDialog({ open, onClose, status, path = null }: { open: boolean; onClose: () => void; status: EmbedStatus; path?: string | null }) {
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
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('embedSites.title')} description={t('embedSites.description', { hours: status.hours })} width={status.admin ? 640 : 480}
      footer={<Button variant="primary" disabled={busy} onClick={stop}>{t('embedSites.stop')}</Button>}>
      <p className="mb-2 text-sm text-ink-soft">{path ? t('embedSites.sitesForThis') : t('embedSites.sites')}</p>
      {status.origins.length > 0 ? (
        <ul className="mb-3 list-disc pl-5 font-mono text-xs" data-testid="embed-sites">
          {status.origins.map((o) => <li key={o}>{o}</li>)}
        </ul>
      ) : (
        <p className="mb-3 text-sm text-ink-soft" data-testid="embed-sites-none">{t('embedSites.noneForThis')}</p>
      )}
      <p className="text-sm text-ink-soft">{t('embedSites.stopHint')}</p>
      {open && <EmbedPersonGrants />}
      {status.admin && open && <EmbedSitesAdmin path={path} />}
      {status.admin && open && <EmbedGrantsAdmin path={path} />}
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
