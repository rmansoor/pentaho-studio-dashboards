/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQueryClient } from '@tanstack/react-query';
import { LayoutTemplate } from 'lucide-react';
import { useState } from 'react';
import { Button, Field, Modal } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { SourceSelect } from './SourceSelect';
import { COUNT_CAP, cubeStarter, levelCounts, levelsToCount, modelStarter, textCardinality, textColumns, type StarterPlan } from './starter';
import { dashboardTexts as t } from '../i18n/dashboard';

const LAST_SOURCE = 'studio-dashboards.starter.source';

/**
 * "Start from a cube or model" (CWBA-152): one click gives a first dashboard (KPI tiles, a trend, breakdowns and
 * filters for a cube; summary, top-10 and detail tables with filters for a reporting model). Its analyses and reports
 * are saved beside the dashboard, so each can be opened and changed like any other.
 */
export function StarterDialog({ open, onClose, folder, onCreated }: {
  open: boolean;
  onClose: () => void;
  /** Where the documents are saved: the dashboard's folder, else the user's home. */
  folder: string | null;
  onCreated: (plan: StarterPlan, paths: Record<string, string>) => void;
}) {
  const qc = useQueryClient();
  const [source, setSource] = useState(() => localStorage.getItem(LAST_SOURCE) ?? '');
  const [step, setStep] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const build = async () => {
    const [kind, a, b] = source.split('|');
    if (!kind) return;
    setError(null);
    localStorage.setItem(LAST_SOURCE, source);
    try {
      setStep(t('starter.reading'));
      let plan: StarterPlan;
      if (kind === 'olap') {
        const meta = await qc.fetchQuery({ queryKey: ['cube', a, b], queryFn: () => olapApi.cube(a, b), staleTime: 600_000 });
        setStep(t('starter.levels'));
        plan = cubeStarter(meta, await levelCounts(levelsToCount(meta), async (level) => (await olapApi.members(a, b, level, undefined, COUNT_CAP)).members));
      } else {
        const model = await qc.fetchQuery({ queryKey: ['metaModel', a, b], queryFn: () => metaApi.model(a, b), staleTime: 600_000 });
        setStep(t('starter.values'));
        plan = modelStarter(model, await textCardinality(model, textColumns(model), (body) => metaApi.query(body), (done, of) => setStep(t('starter.valuesOf', { done, of }))));
      }
      // the widgets keep their definitions in the dashboard (CWBA-308); "Save as file" shares one when wanted
      onCreated(plan, {});
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setStep(null);
    }
  };

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('starter.title')} width={520}
      footer={<><Button onClick={onClose}>{t('starter.cancel')}</Button><Button variant="primary" disabled={!source || !!step} onClick={build}><LayoutTemplate size={14} /> {step ? t('starter.running', { step }) : t('starter.create')}</Button></>}>
      <Field label={t('starter.from')}>
        <SourceSelect value={source} onChange={setSource} enabled={open} />
      </Field>
      <p className="text-xs text-ink-soft">
        {t('starter.intro')} {folder ? t('starter.besideDashboard') : t('starter.inHome')}
      </p>
      {error && <p role="alert" className="mt-2 rounded-md bg-danger/10 px-2 py-1.5 text-sm text-danger">{error}</p>}
    </Modal>
  );
}
