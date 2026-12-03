import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { Button, Field, Modal, Select } from '@studio/common/components/ui';
import { metaApi } from '@studio/common/lib/api';
import type { DashboardSpec, SourceLoadRef } from '@studio/common/lib/types';

type Freshness = NonNullable<DashboardSpec['freshness']>;

/**
 * "Source load time" (CWBA-189): pick a report model's date column whose latest value is when the source was last
 * loaded (e.g. an ETL audit table's load timestamp), and whether the stale warning measures it.
 */
export function SourceLoadDialog({ open, onClose, freshness, onSave }: {
  open: boolean;
  onClose: () => void;
  freshness: DashboardSpec['freshness'];
  onSave: (f: Freshness | undefined) => void;
}) {
  const [src, setSrc] = useState<SourceLoadRef | undefined>(freshness?.sourceLoad);
  const [staleFrom, setStaleFrom] = useState<'fetched' | 'loaded'>(freshness?.staleFrom ?? 'fetched');
  useEffect(() => {
    if (open) {
      setSrc(freshness?.sourceLoad);
      setStaleFrom(freshness?.staleFrom ?? 'fetched');
    }
  }, [open, freshness]);

  const models = useQuery({ queryKey: ['metaModels'], queryFn: metaApi.models, enabled: open });
  const model = useQuery({
    queryKey: ['metaModel', src?.domain, src?.model],
    queryFn: () => metaApi.model(src!.domain, src!.model),
    enabled: open && !!src?.domain,
  });
  const dates = (model.data?.categories ?? []).flatMap((c) => c.columns.filter((col) => col.dataType === 'DATE').map((col) => ({ ...col, categoryName: c.name })));
  const modelKey = src ? `${src.domain}|${src.model}` : '';

  const save = () => {
    const next: Freshness = { ...freshness };
    if (src?.column) {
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
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title="Source load time"
      description="Show when the data source was last loaded next to each widget’s fetch time, e.g. “as of 14:03 · loaded 06:00”. Studio reads the latest value of a date column, such as an ETL audit table’s load timestamp."
      footer={
        <>
          <Button variant="ghost" onClick={onClose}>Cancel</Button>
          <Button variant="primary" onClick={save} disabled={!!src && !src.column}>Save</Button>
        </>
      }
    >
      <div className="space-y-3">
        <Field label="Report model">
          <Select
            value={modelKey}
            onChange={(v) => {
              if (!v) return setSrc(undefined);
              const [domain, m] = v.split('|');
              setSrc({ domain, model: m, column: '' });
            }}
            options={[{ value: '', label: 'None: show only the fetch time' }, ...(models.data ?? []).map((m) => ({ value: `${m.domain}|${m.model}`, label: m.name || m.model }))]}
          />
        </Field>
        {src && (
          <Field label="Load time column" hint={model.isFetching ? 'Reading the model…' : dates.length ? undefined : 'This model has no date columns.'}>
            <Select
              value={src.column}
              onChange={(column) => setSrc({ ...src, column, caption: dates.find((d) => d.id === column)?.name })}
              options={[{ value: '', label: 'Choose a date column' }, ...dates.map((d) => ({ value: d.id, label: `${d.categoryName} › ${d.name}` }))]}
            />
          </Field>
        )}
        {src?.column && (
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
  );
}
