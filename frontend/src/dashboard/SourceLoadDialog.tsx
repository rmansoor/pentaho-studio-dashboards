/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Button, Field, Modal, Select } from '@studio/common/components/ui';
import { metaApi } from '@studio/common/lib/api';
import type { DashboardSpec, SourceLoadRef } from '@studio/common/lib/types';
import { sourceLoadReady } from './freshness';
import { LoadQueriesEditor } from './LoadQueriesEditor';
import { LOAD_QUERIES, SettingsRestoreBar } from './SettingsRestoreBar';
import { loadQueriesApi } from './loadQueries';
import { dashboardTexts as t } from '../i18n/dashboard';

type Freshness = NonNullable<DashboardSpec['freshness']>;
type Kind = 'none' | 'model' | 'sql';

/**
 * "Source load time" (CWBA-189): where the dashboard reads when its source was last loaded (a report model's date
 * column, or an administrator's SQL load-time query) and whether the stale warning measures it.
 */
export function SourceLoadDialog({ open, onClose, freshness, onSave }: {
  open: boolean;
  onClose: () => void;
  freshness: DashboardSpec['freshness'];
  onSave: (f: Freshness | undefined) => void;
}) {
  const [src, setSrc] = useState<SourceLoadRef | undefined>(freshness?.sourceLoad);
  const [staleFrom, setStaleFrom] = useState<'fetched' | 'loaded'>(freshness?.staleFrom ?? 'fetched');
  const [managing, setManaging] = useState(false);
  useEffect(() => {
    if (open) {
      setSrc(freshness?.sourceLoad);
      setStaleFrom(freshness?.staleFrom ?? 'fetched');
    }
  }, [open, freshness]);
  const kind: Kind = !src ? 'none' : src.kind === 'sql' ? 'sql' : 'model';
  const modelSrc = src && src.kind !== 'sql' ? src : undefined;

  const models = useQuery({ queryKey: ['metaModels'], queryFn: metaApi.models, enabled: open && kind === 'model' });
  const model = useQuery({
    queryKey: ['metaModel', modelSrc?.domain, modelSrc?.model],
    queryFn: () => metaApi.model(modelSrc!.domain, modelSrc!.model),
    enabled: open && !!modelSrc?.domain,
  });
  const queries = useQuery({ queryKey: ['loadQueries'], queryFn: loadQueriesApi.list, enabled: open });
  const client = useQueryClient();
  const dates = (model.data?.categories ?? []).flatMap((c) => c.columns.filter((col) => col.dataType === 'DATE').map((col) => ({ ...col, categoryName: c.name })));
  const admin = !!queries.data?.admin;

  const save = () => {
    const next: Freshness = { ...freshness };
    if (sourceLoadReady(src)) {
      next.sourceLoad = src;
      if (staleFrom === 'loaded') next.staleFrom = 'loaded';
      else delete next.staleFrom;
    } else {
      delete next.sourceLoad;
      delete next.staleFrom;
    }
    onSave(Object.keys(next).length ? next : undefined);
    onClose();
  };

  return (
    <>
      <Modal
        open={open && !managing}
        onOpenChange={(o) => !o && onClose()}
        title={t('sourceLoad.title')}
        description={t('sourceLoad.description')}
        footer={
          <>
            <Button variant="ghost" onClick={onClose}>{t('sourceLoad.cancel')}</Button>
            <Button variant="primary" onClick={save} disabled={!!src && !sourceLoadReady(src)}>{t('sourceLoad.save')}</Button>
          </>
        }
      >
        <div className="space-y-3">
          <Field label={t('sourceLoad.readFrom')}>
            <Select<Kind>
              value={kind}
              onChange={(k) => setSrc(k === 'none' ? undefined : k === 'model' ? { domain: '', model: '', column: '' } : { kind: 'sql', query: '' })}
              options={[
                { value: 'none', label: t('sourceLoad.none') },
                { value: 'model', label: t('sourceLoad.model') },
                { value: 'sql', label: t('sourceLoad.sql') },
              ]}
            />
          </Field>

          {modelSrc && (
            <>
              <Field label={t('sourceLoad.reportModel')}>
                <Select
                  value={modelSrc.domain ? `${modelSrc.domain}|${modelSrc.model}` : ''}
                  onChange={(v) => {
                    const [domain, m] = v.split('|');
                    setSrc({ domain: domain ?? '', model: m ?? '', column: '' });
                  }}
                  options={[{ value: '', label: t('sourceLoad.chooseModel') }, ...(models.data ?? []).map((m) => ({ value: `${m.domain}|${m.model}`, label: m.name || m.model }))]}
                />
              </Field>
              {modelSrc.domain && (
                <Field label={t('sourceLoad.column')} hint={model.isFetching ? t('sourceLoad.readingModel') : dates.length ? t('sourceLoad.columnHint') : t('sourceLoad.noDates')}>
                  <Select
                    value={modelSrc.column}
                    onChange={(column) => setSrc({ ...modelSrc, column, caption: dates.find((d) => d.id === column)?.name })}
                    options={[{ value: '', label: t('sourceLoad.chooseColumn') }, ...dates.map((d) => ({ value: d.id, label: t('sourceLoad.columnOption', { category: d.categoryName, column: d.name }) }))]}
                  />
                </Field>
              )}
            </>
          )}

          {src?.kind === 'sql' && (
            <Field
              label={t('sourceLoad.query')}
              hint={queries.isFetching ? t('sourceLoad.readingQueries') : queries.data?.queries.length ? undefined : admin ? t('sourceLoad.noQueriesAdmin') : t('sourceLoad.noQueries')}
            >
              <Select
                value={src.query}
                onChange={(query) => setSrc({ kind: 'sql', query, caption: queries.data?.queries.find((q) => q.id === query)?.name })}
                options={[{ value: '', label: t('sourceLoad.chooseQuery') }, ...(queries.data?.queries ?? []).map((q) => ({ value: q.id, label: t('sourceLoad.queryOption', { name: q.name, connection: q.connection }) }))]}
              />
            </Field>
          )}
          {admin && kind === 'sql' && (
            <Button variant="ghost" onClick={() => setManaging(true)}>{t('sourceLoad.manage')}</Button>
          )}
          {/* Queries saved before the update wait here for an administrator, where they are chosen (CWBA-1025). */}
          {admin && kind === 'sql' && <SettingsRestoreBar shows={(name) => name === LOAD_QUERIES} />}

          {sourceLoadReady(src) && (
            <Field label={t('sourceLoad.measures')} hint={freshness?.staleAfterMinutes ? undefined : t('sourceLoad.thresholdHint')}>
              <Select
                value={staleFrom}
                onChange={setStaleFrom}
                options={[
                  { value: 'fetched', label: t('sourceLoad.fetched') },
                  { value: 'loaded', label: t('sourceLoad.loaded') },
                ]}
              />
            </Field>
          )}
        </div>
      </Modal>
      {managing && (
        <LoadQueriesEditor
          queries={queries.data?.queries ?? []}
          onClose={() => setManaging(false)}
          onSaved={(list) => client.setQueryData(['loadQueries'], list)}
        />
      )}
    </>
  );
}
