/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useMemo } from 'react';
import { Toggle, toast } from '@studio/common/components/ui';
import { DataPicker as SharedDataPicker } from '@studio/common/components/DataPicker';
import { metaApi, olapApi } from '@studio/common/lib/api';
import type { DataRef } from '@studio/common/lib/dataPicker';
import type { DashboardSpec, InlineQuery } from '@studio/common/lib/types';
import { builderApi, choiceName, startingQuery, useBuilderSettings, type DataChoice } from './builder';
import { useWidgetSources } from './FilterPicker';
import { buildersTexts as t } from '../i18n/builders';

/**
 * Step 1 of "Chart or table from data…" (CWBA-299): pick a dataset (certified first), or a model or cube under
 * "All data". The picker is the one every Studio tool shares (CWBA-830); this adds the dashboard's own sources at the
 * top and the administrator's "only certified" switch. Picking reads the model or cube as the user and starts a widget
 * whose definition stays in the dashboard; the builder (CWBA-300) then shapes it.
 */
export function DataPicker({ open, onClose, spec, editing, pickOnly, onPick }: {
  open: boolean;
  onClose: () => void;
  spec: DashboardSpec;
  /** Changing the data of an existing widget rather than adding one. */
  editing?: boolean;
  /** Choosing data for the Fields panel (CWBA-306) rather than adding a widget. */
  pickOnly?: boolean;
  onPick: (query: InlineQuery, title: string) => void;
}) {
  const settings = useBuilderSettings();
  const { sources } = useWidgetSources(spec, open);
  const used = useMemo(
    () =>
      sources.flatMap((s): DataRef[] =>
        s.kind === 'olap' ? (s.catalog && s.cube ? [{ kind: 'olap', catalog: s.catalog, cube: s.cube }] : []) : s.domain && s.model ? [{ kind: 'meta', domain: s.domain, model: s.model }] : [],
      ),
    [sources],
  );
  const pick = async (chosen: DataChoice) => {
    // read as the user: a model or cube they can't open stops here
    const model = chosen.kind === 'model' ? chosen.model : chosen.kind === 'dataset' ? chosen.model : undefined;
    const cube = chosen.kind === 'cube' ? chosen.cube : chosen.kind === 'dataset' && !chosen.model ? chosen.cube : undefined;
    const read = model ? { model: await metaApi.model(model.domain, model.model) } : cube ? { cube: await olapApi.cube(cube.catalog, cube.cube) } : {};
    onPick(startingQuery(chosen, read), choiceName(chosen));
  };
  return (
    <SharedDataPicker
      open={open}
      onClose={onClose}
      kinds={['dataset', 'model', 'cube']}
      used={used}
      usedLabel={t('picker.used')}
      onlyCertified={!!settings.data?.onlyCertified}
      title={pickOnly ? t('picker.titlePick') : editing ? t('picker.titleChange') : t('picker.titleAdd')}
      confirmLabel={editing || pickOnly ? t('picker.useData') : t('common.add')}
      footerStart={settings.data?.admin ? <AdminSwitch value={!!settings.data?.onlyCertified} /> : undefined}
      onPick={pick}
    />
  );
}

/** Administrators: show only certified datasets to everyone building a dashboard. */
function AdminSwitch({ value }: { value: boolean }) {
  const qc = useQueryClient();
  const save = useMutation({
    mutationFn: builderApi.saveSettings,
    onSuccess: (s) => qc.setQueryData(['builder-settings'], s),
    onError: (e) => toast(e instanceof Error ? e.message : String(e), 'error'),
  });
  return <Toggle checked={value} onChange={(v) => save.mutate(v)} label={t('picker.onlyCertifiedSwitch')} />;
}
