import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Button, Field, Modal, Select } from '@studio/common/components/ui';
import { metaApi } from '@studio/common/lib/api';
import type { DashboardSpec, SourceLoadRef } from '@studio/common/lib/types';
import { sourceLoadReady } from './freshness';
import { LoadQueriesEditor } from './LoadQueriesEditor';
import { loadQueriesApi } from './loadQueries';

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
        title="Source load time"
        description="Show when the data source was last loaded next to each widget’s fetch time, e.g. “as of 14:03 · loaded 06:00”."
        footer={
          <>
            <Button variant="ghost" onClick={onClose}>Cancel</Button>
            <Button variant="primary" onClick={save} disabled={!!src && !sourceLoadReady(src)}>Save</Button>
          </>
        }
      >
        <div className="space-y-3">
          <Field label="Read the load time from">
            <Select<Kind>
              value={kind}
              onChange={(k) => setSrc(k === 'none' ? undefined : k === 'model' ? { domain: '', model: '', column: '' } : { kind: 'sql', query: '' })}
              options={[
                { value: 'none', label: 'Nowhere: show only the fetch time' },
                { value: 'model', label: 'A date column of a report model' },
                { value: 'sql', label: 'A load-time query set up by an administrator' },
              ]}
            />
          </Field>

          {modelSrc && (
            <>
              <Field label="Report model">
                <Select
                  value={modelSrc.domain ? `${modelSrc.domain}|${modelSrc.model}` : ''}
                  onChange={(v) => {
                    const [domain, m] = v.split('|');
                    setSrc({ domain: domain ?? '', model: m ?? '', column: '' });
                  }}
                  options={[{ value: '', label: 'Choose a model' }, ...(models.data ?? []).map((m) => ({ value: `${m.domain}|${m.model}`, label: m.name || m.model }))]}
                />
              </Field>
              {modelSrc.domain && (
                <Field label="Load time column" hint={model.isFetching ? 'Reading the model…' : dates.length ? 'Its latest value is used, e.g. an ETL audit table’s load timestamp.' : 'This model has no date columns.'}>
                  <Select
                    value={modelSrc.column}
                    onChange={(column) => setSrc({ ...modelSrc, column, caption: dates.find((d) => d.id === column)?.name })}
                    options={[{ value: '', label: 'Choose a date column' }, ...dates.map((d) => ({ value: d.id, label: `${d.categoryName} › ${d.name}` }))]}
                  />
                </Field>
              )}
            </>
          )}

          {src?.kind === 'sql' && (
            <Field
              label="Load-time query"
              hint={queries.isFetching ? 'Reading the queries…' : queries.data?.queries.length ? undefined : admin ? 'There are no load-time queries yet: add one with “Manage load-time queries”.' : 'There are no load-time queries yet. Ask an administrator to add one.'}
            >
              <Select
                value={src.query}
                onChange={(query) => setSrc({ kind: 'sql', query, caption: queries.data?.queries.find((q) => q.id === query)?.name })}
                options={[{ value: '', label: 'Choose a query' }, ...(queries.data?.queries ?? []).map((q) => ({ value: q.id, label: `${q.name} (${q.connection})` }))]}
              />
            </Field>
          )}
          {admin && kind === 'sql' && (
            <Button variant="ghost" onClick={() => setManaging(true)}>Manage load-time queries…</Button>
          )}

          {sourceLoadReady(src) && (
            <Field label="Stale warning measures" hint={freshness?.staleAfterMinutes ? undefined : 'Set a threshold under “Warn when data is older than” for the warning to show.'}>
              <Select
                value={staleFrom}
                onChange={setStaleFrom}
                options={[
                  { value: 'fetched', label: 'When each widget’s data was fetched' },
                  { value: 'loaded', label: 'When the source was loaded' },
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
