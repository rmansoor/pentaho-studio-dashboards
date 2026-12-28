/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { Button, Toggle, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';

/** CWBA-821: the sites per dashboard, as an administrator edits them. */
export interface DashboardSites {
  broken: boolean;
  /** The server's sites (embed-host-origins): the most any dashboard may allow. */
  server: string[];
  /** Sites that show only the dashboards that name them. */
  restricted: string[];
  dashboards: { fileId: string; path: string; exists: boolean; origins: string[] }[];
}

interface Row {
  fileId?: string;
  path: string;
  exists: boolean;
  origins: string[];
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/embed/dashboards`;

export const dashboardSitesApi = {
  get: () => getJson<DashboardSites>(url),
  save: async (restricted: string[], rows: Row[]): Promise<DashboardSites> => {
    const body = { restricted, dashboards: rows.map((r) => (r.fileId ? { fileId: r.fileId, origins: r.origins } : { path: r.path, origins: r.origins })) };
    const res = await send('PUT', url, { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } });
    const json = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error((json as { error?: string }).error ?? String(res.status));
    return json as DashboardSites;
  },
};

/**
 * For administrators: which of the server's sites may show which dashboard. It only narrows the server's list: a site
 * can be kept to the dashboards that name it, and a dashboard can list fewer sites. `path` is the dashboard open now,
 * offered for adding.
 */
export function EmbedSitesAdmin({ path }: { path: string | null }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['embed-dashboard-sites'], queryFn: dashboardSitesApi.get, retry: false });
  const [restricted, setRestricted] = useState<string[]>([]);
  const [rows, setRows] = useState<Row[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!q.data) return;
    setRestricted(q.data.restricted);
    setRows(q.data.dashboards.map((d) => ({ ...d })));
  }, [q.data]);

  if (q.isLoading) return <p className="text-sm text-ink-soft">{t('embedSites.admin.loading')}</p>;
  if (q.error || !q.data) return <p role="alert" className="text-sm text-danger">{t('embedSites.admin.loadFailed')}</p>;
  const data = q.data;

  const save = async (nextRestricted: string[], nextRows: Row[]) => {
    setBusy(true);
    setError(null);
    try {
      // a site the server no longer lists can't be kept: it is shown, but not saved
      const keep = (o: string) => data.server.includes(o);
      const saved = await dashboardSitesApi.save(nextRestricted.filter(keep), nextRows.map((r) => ({ ...r, origins: r.origins.filter(keep) })));
      qc.setQueryData(['embed-dashboard-sites'], saved);
      void qc.invalidateQueries({ queryKey: ['embed-status'] });
      toast(t('embedSites.admin.saved'));
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  if (data.broken) {
    return (
      <section aria-labelledby="embed-admin-title" className="mt-4 border-t border-line pt-3">
        <h3 id="embed-admin-title" className="mb-2 text-sm font-semibold text-ink">{t('embedSites.admin.title')}</h3>
        <p role="alert" className="mb-3 text-sm text-danger" data-testid="embed-sites-broken">{t('embedSites.admin.broken')}</p>
        <Button disabled={busy} onClick={() => void save([], [])}>{t('embedSites.admin.startOver')}</Button>
        {error && <p role="alert" className="mt-2 text-sm text-danger">{error}</p>}
      </section>
    );
  }

  const listed = path ? rows.some((r) => r.path === path) : true;
  const toggle = (list: string[], o: string, on: boolean) => (on ? [...list.filter((x) => x !== o), o] : list.filter((x) => x !== o));

  return (
    <section aria-labelledby="embed-admin-title" className="mt-4 border-t border-line pt-3" data-testid="embed-sites-admin">
      <h3 id="embed-admin-title" className="mb-1 text-sm font-semibold text-ink">{t('embedSites.admin.title')}</h3>
      <p className="mb-2 text-sm text-ink-soft">{t('embedSites.admin.hint')}</p>
      <ul className="mb-3">
        {data.server.map((o) => (
          <li key={o} className="flex items-center justify-between gap-2">
            <span className="font-mono text-xs">{o}</span>
            <Toggle checked={restricted.includes(o)} onChange={(on) => setRestricted(toggle(restricted, o, on))} label={t('embedSites.admin.onlyListed')} />
          </li>
        ))}
      </ul>
      {rows.length > 0 && (
        <table className="mb-3 w-full text-left text-xs">
          <thead>
            <tr><th className="py-1 font-medium">{t('embedSites.admin.dashboard')}</th><th className="py-1 font-medium">{t('embedSites.admin.sites')}</th><th /></tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={r.fileId ?? r.path} className="border-t border-line align-top">
                <td className="py-1 pr-2 font-mono">
                  {r.path}
                  {!r.exists && <span className="ml-1 font-sans text-danger">{t('embedSites.admin.deleted')}</span>}
                </td>
                <td className="py-1 pr-2">
                  {data.server.map((o) => (
                    <label key={o} className="flex items-center gap-1.5">
                      <input type="checkbox" checked={r.origins.includes(o)}
                        onChange={(e) => setRows(rows.map((x, j) => (j === i ? { ...x, origins: toggle(x.origins, o, e.target.checked) } : x)))} />
                      <span className="font-mono">{o}</span>
                    </label>
                  ))}
                  {r.origins.filter((o) => !data.server.includes(o)).map((o) => (
                    <p key={o} className="text-ink-soft"><span className="font-mono line-through">{o}</span> {t('embedSites.admin.notOnServer')}</p>
                  ))}
                  {r.origins.filter((o) => data.server.includes(o)).length === 0 && <p className="text-ink-soft">{t('embedSites.admin.none')}</p>}
                </td>
                <td className="py-1">
                  <Button size="sm" variant="ghost" onClick={() => setRows(rows.filter((_, j) => j !== i))}>{t('embedSites.admin.remove')}</Button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <div className="flex flex-wrap gap-2">
        {path && !listed && (
          <Button onClick={() => setRows([...rows, { path, exists: true, origins: [...data.server] }])}>{t('embedSites.admin.addThis')}</Button>
        )}
        <Button variant="primary" disabled={busy} onClick={() => void save(restricted, rows)}>{t('embedSites.admin.save')}</Button>
      </div>
      {error && <p role="alert" className="mt-2 text-sm text-danger">{error}</p>}
    </section>
  );
}
