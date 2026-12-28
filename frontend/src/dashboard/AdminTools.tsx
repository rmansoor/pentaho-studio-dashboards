/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery, useQueryClient } from '@tanstack/react-query';
import { BarChart2, Eye, EyeOff, UserCog } from 'lucide-react';
import { useState } from 'react';
import { Button, Empty, ErrorBox, Field, IconButton, Modal, Select, Spinner } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';
import { previewState, setPreview, usePreview } from './preview';
import { usageApi, type UsageDashboard } from './usage';

/**
 * The administrators' dashboard tools (CWBA-164): preview as role and the usage report. Shown only to
 * administrators; the server refuses both to anyone else.
 */
export function AdminTools({ path, admin }: { path: string | null; admin: boolean }) {
  const [previewOpen, setPreviewOpen] = useState(false);
  const [usageOpen, setUsageOpen] = useState(false);
  const preview = usePreview();
  const switchTo = usePreviewSwitch();
  if (!admin) return null;
  return (
    <>
      <IconButton label={preview ? t('preview.stop') : t('preview.button')} active={!!preview} onClick={() => (preview ? switchTo(null, null) : setPreviewOpen(true))}>
        <UserCog size={16} />
      </IconButton>
      <IconButton label={t('usage.button')} onClick={() => setUsageOpen(true)}>
        <BarChart2 size={16} />
      </IconButton>
      {previewOpen && <PreviewDialog path={path} onClose={() => setPreviewOpen(false)} />}
      {usageOpen && <UsageDialog onClose={() => setUsageOpen(false)} />}
    </>
  );
}

/** Starts or stops a preview and drops every result loaded before, so nothing shown mixes the two. */
export function usePreviewSwitch() {
  const qc = useQueryClient();
  return (role: string | null, path: string | null) => {
    if (!role && !previewState()) return;
    setPreview(role ? { role, path } : null);
    void qc.cancelQueries();
    void qc.resetQueries();
  };
}

function PreviewDialog({ path, onClose }: { path: string | null; onClose: () => void }) {
  const roles = useQuery({ queryKey: ['preview-roles'], queryFn: usageApi.roles, staleTime: 5 * 60_000, retry: false });
  const [role, setRole] = useState('');
  const start = usePreviewSwitch();
  const list = roles.data?.roles ?? [];
  const chosen = role || list[0] || '';
  return (
    <Modal
      open
      onOpenChange={(o) => !o && onClose()}
      title={t('preview.title')}
      description={t('preview.description')}
      footer={
        <Button
          variant="primary"
          disabled={!chosen}
          onClick={() => {
            start(chosen, path);
            onClose();
          }}
        >
          <Eye size={14} /> {t('preview.start')}
        </Button>
      }
    >
      {roles.isLoading ? (
        <Spinner />
      ) : roles.error ? (
        <ErrorBox error={roles.error} />
      ) : list.length === 0 ? (
        <p className="text-sm text-ink-soft">{t('preview.noRoles')}</p>
      ) : (
        <Field label={t('preview.role')}>
          <Select value={chosen} onChange={setRole} options={list.map((r) => ({ value: r, label: r }))} />
        </Field>
      )}
    </Modal>
  );
}

/** The bar shown while previewing as a role, with the way out. */
export function PreviewBanner() {
  const preview = usePreview();
  const switchTo = usePreviewSwitch();
  if (!preview) return null;
  return (
    <div role="status" className="flex items-center justify-between gap-2 border-b border-line bg-[var(--color-accent)]/10 px-4 py-1.5 text-sm text-ink" data-preview-role={preview.role}>
      <span>{t('preview.banner', { role: preview.role })}</span>
      <Button size="sm" onClick={() => switchTo(null, null)}>
        <EyeOff size={14} /> {t('preview.stop')}
      </Button>
    </div>
  );
}

const DAY_CHOICES = [1, 7, 30, 90];

const ms = (n: number | null) => (n == null ? '–' : t('usage.ms', { n: String(n) }));

function UsageDialog({ onClose }: { onClose: () => void }) {
  const [days, setDays] = useState('7');
  const q = useQuery({ queryKey: ['usage-report', days], queryFn: () => usageApi.report(Number(days)), staleTime: 60_000, retry: false });
  return (
    <Modal open onOpenChange={(o) => !o && onClose()} title={t('usage.title')} width={760}>
      <div className="mb-3 w-48">
        <Select value={days} onChange={setDays} options={DAY_CHOICES.map((d) => ({ value: String(d), label: t('usage.days', { count: d }) }))} />
      </div>
      {q.isLoading ? (
        <Spinner />
      ) : q.error ? (
        <ErrorBox error={new Error(t('usage.failed', { error: (q.error as Error).message }))} />
      ) : !q.data?.dashboards.length ? (
        <Empty title={t('usage.none')} />
      ) : (
        <div className="max-h-[60vh] space-y-3 overflow-auto">
          {q.data.dashboards.map((d) => (
            <UsageCard key={d.path} d={d} />
          ))}
          {q.data.previews.length > 0 && (
            <section>
              <h3 className="mb-1 text-xs font-medium uppercase tracking-wide text-ink-soft">{t('usage.previews')}</h3>
              <ul className="text-xs text-ink-soft">
                {q.data.previews.map((p, i) => (
                  <li key={i}>
                    {new Date(p.at).toLocaleString()} · {t('usage.previewLine', { admin: p.admin, role: p.role, path: p.path })}
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      )}
    </Modal>
  );
}

function UsageCard({ d }: { d: UsageDashboard }) {
  const filters = Object.entries(d.filters);
  return (
    <section className="rounded-md border border-line p-3" data-usage-path={d.path}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h3 className="text-sm font-medium text-ink">{d.title || d.path.split('/').pop()}</h3>
        <span className="text-xs text-ink-soft">{d.path}</span>
      </div>
      <p className="text-xs text-ink-soft">
        {t('usage.views', { views: String(d.views), viewers: String(d.viewers) })} · {t('usage.load', { median: ms(d.medianMs), p95: ms(d.p95Ms) })}
        {d.unused > 0 && <> · {t('usage.unused', { count: d.unused })}</>}
      </p>
      {d.missing && <p className="text-xs text-ink-soft">{t('usage.missing')}</p>}
      {filters.length > 0 && (
        <p className="mt-1 text-xs text-ink-soft">
          {t('usage.filters')}: {filters.map(([name, n]) => `${name} (${n})`).join(', ')}
        </p>
      )}
      {d.widgets.length > 0 && (
        <table className="mt-2 w-full text-xs">
          <caption className="sr-only">{t('usage.widgets')}</caption>
          <tbody>
            {d.widgets.map((w) => (
              <tr key={w.id} className="border-t border-line" data-widget={w.id}>
                <td className="py-0.5 pr-2 text-ink">{w.title || w.id}</td>
                <td className="pr-2 text-ink-soft">{w.loads}</td>
                <td className="pr-2 text-ink-soft">{ms(w.medianMs)} / {ms(w.p95Ms)}</td>
                <td className="text-ink-soft">{w.removed ? t('usage.removed') : w.neverShown ? t('usage.neverShown') : w.neverUsed ? t('usage.neverUsed') : ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
