/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { AlertTriangle, BadgeCheck } from 'lucide-react';
import type { DashboardWidget } from '@studio/common/lib/types';
import { builderApi } from './builder';
import { widgetsTexts as t } from '../i18n/widgets';

/**
 * The trust of the dataset an inline widget was built from (CWBA-300/305): certified, or not, and a failed refresh.
 * Read from the dataset list as the viewer; nothing shows for a widget not built from a dataset.
 */
export function DatasetBadge({ widget, inline }: { widget: DashboardWidget; /** in a row of its own rather than over the corner */ inline?: boolean }) {
  const id = !widget.path ? widget.query?.dataset?.id : undefined;
  const list = useQuery({ queryKey: ['builder-datasets'], queryFn: builderApi.datasets, enabled: !!id, staleTime: 60_000 });
  const d = id ? list.data?.find((x) => x.id === id) : undefined;
  if (!d) return null;
  return (
    <span className={inline ? 'flex shrink-0 gap-1' : 'pointer-events-auto absolute bottom-1 right-1 z-10 flex gap-1'} data-dataset-badge>
      {d.certification ? (
        <span className="inline-flex items-center gap-0.5 rounded-full bg-ok/10 px-1.5 py-0.5 text-xs text-ok" title={d.certification.note ? t('dataset.certifiedByNote', { name: d.name, by: d.certification.by, note: d.certification.note }) : t('dataset.certifiedBy', { name: d.name, by: d.certification.by })}><BadgeCheck size={10} /> {t('dataset.certified')}</span>
      ) : (
        <span className="rounded-full border border-line bg-surface px-1.5 py-0.5 text-xs text-ink-soft" title={t('dataset.notCertifiedBy', { name: d.name })}>{t('dataset.notCertified')}</span>
      )}
      {d.warning && <span className="inline-flex items-center gap-0.5 rounded-full bg-danger/10 px-1.5 py-0.5 text-xs text-danger" title={d.warning.message ?? t('dataset.refreshFailedHint')}><AlertTriangle size={10} /> {t('dataset.refreshFailed')}</span>}
    </span>
  );
}
