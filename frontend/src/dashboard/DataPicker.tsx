import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AlertTriangle, BadgeCheck, Box, Database, Search, Table2 } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { Button, Modal, Spinner, Toggle, cx, inputCls, toast } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import type { DashboardSpec, InlineQuery } from '@studio/common/lib/types';
import { builderApi, choiceKey, choiceName, pickerSections, startingQuery, useBuilderSettings, type DataChoice } from './builder';
import { useWidgetSources } from './FilterPicker';
import { currentLocale } from '@studio/common/lib/i18n';
import { buildersTexts as t } from '../i18n/builders';

/**
 * Step 1 of "Chart or table from data…" (CWBA-299): pick a dataset (certified first), or a model or cube under
 * "All data". Every list is what the signed-in user can read. Picking reads the model or cube as the user and starts
 * a widget whose definition stays in the dashboard; the builder (CWBA-300) then shapes it.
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
  const [tab, setTab] = useState<'datasets' | 'all'>('datasets');
  const [search, setSearch] = useState('');
  const [chosen, setChosen] = useState<DataChoice | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (open) {
      setChosen(null);
      setSearch('');
    }
  }, [open]);

  const settings = useBuilderSettings();
  const datasets = useQuery({ queryKey: ['builder-datasets'], queryFn: builderApi.datasets, enabled: open, staleTime: 30_000 });
  const models = useQuery({ queryKey: ['meta-models'], queryFn: metaApi.models, enabled: open, staleTime: 5 * 60_000, retry: false });
  const cubes = useQuery({ queryKey: ['olap-cubes'], queryFn: olapApi.cubes, enabled: open, staleTime: 5 * 60_000, retry: false });
  const { sources } = useWidgetSources(spec, open);
  const onlyCertified = !!settings.data?.onlyCertified;
  const sections = useMemo(
    () =>
      pickerSections({
        datasets: datasets.data ?? [],
        models: models.data ?? [],
        cubes: cubes.data ?? [],
        used: sources.map((s) => (s.kind === 'olap' ? { kind: 'olap' as const, catalog: s.catalog, cube: s.cube } : { kind: 'meta' as const, domain: s.domain, model: s.model })),
        onlyCertified,
        search,
      }),
    [datasets.data, models.data, cubes.data, sources, onlyCertified, search],
  );
  const loading = datasets.isLoading || models.isLoading || cubes.isLoading;

  const add = async () => {
    if (!chosen) return;
    setBusy(true);
    try {
      // read as the user: a model or cube they can't open stops here
      const model = chosen.kind === 'model' ? chosen.model : chosen.kind === 'dataset' ? chosen.model : undefined;
      const cube = chosen.kind === 'cube' ? chosen.cube : chosen.kind === 'dataset' && !chosen.model ? chosen.cube : undefined;
      const read = model ? { model: await metaApi.model(model.domain, model.model) } : cube ? { cube: await olapApi.cube(cube.catalog, cube.cube) } : {};
      onPick(startingQuery(chosen, read), choiceName(chosen));
      onClose();
    } catch (e) {
      toast(e instanceof Error ? e.message : String(e), 'error');
    } finally {
      setBusy(false);
    }
  };

  const row = (c: DataChoice) => {
    const key = choiceKey(c);
    const sel = chosen && choiceKey(chosen) === key;
    const d = c.kind === 'dataset' ? c.dataset : null;
    return (
      <li key={key} role="none">
        <button
          type="button"
          role="radio"
          aria-checked={!!sel}
          onClick={() => setChosen(c)}
          onDoubleClick={() => { setChosen(c); void add(); }}
          className={cx('flex w-full items-start gap-2 rounded-md px-2 py-1.5 text-left text-sm hover:bg-sunken', sel && 'bg-accent-soft')}
        >
          {c.kind === 'cube' || (d && !(c.kind === 'dataset' && c.model)) ? <Box size={15} className="mt-0.5 shrink-0 text-ink-soft" /> : c.kind === 'model' ? <Table2 size={15} className="mt-0.5 shrink-0 text-ink-soft" /> : <Database size={15} className="mt-0.5 shrink-0 text-ink-soft" />}
          <span className="min-w-0 flex-1">
            <span className="block truncate font-medium">{choiceName(c)}</span>
            <span className="block truncate text-xs text-ink-soft">
              {d ? [t('picker.kindDataset'), d.owner, d.description].filter(Boolean).join(' · ') : c.kind === 'model' ? [t('picker.kindModel'), c.model.description].filter(Boolean).join(' · ') : c.kind === 'cube' ? t('picker.kindCube', { catalog: c.cube.catalog }) : ''}
            </span>
          </span>
          {d?.certification && <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-ok/10 px-2 py-0.5 text-[11px] text-ok" title={d.certification.note ? t('picker.certifiedByNote', { by: d.certification.by, note: d.certification.note }) : t('picker.certifiedBy', { by: d.certification.by })}><BadgeCheck size={12} /> {t('picker.certified')}</span>}
          {d && !d.certification && <span className="shrink-0 rounded-full border border-line px-2 py-0.5 text-[11px] text-ink-soft">{t('picker.notCertified')}</span>}
          {d?.warning && <span className="inline-flex shrink-0 items-center gap-1 rounded-full bg-danger/10 px-2 py-0.5 text-[11px] text-danger" title={d.warning.message ?? ''}><AlertTriangle size={12} /> {t('picker.refreshFailed')}</span>}
        </button>
      </li>
    );
  };
  const group = (title: string, items: DataChoice[]) =>
    items.length > 0 && (
      <section key={title}>
        <h3 className="mb-1 mt-3 px-2 text-[11px] font-semibold uppercase tracking-wide text-ink-soft first:mt-0">{title}</h3>
        <ul role="radiogroup" aria-label={title} className="space-y-0.5">{items.map(row)}</ul>
      </section>
    );

  const datasetsEmpty = !sections.certified.length && !sections.others.length && !sections.unpublished.length;
  return (
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title={pickOnly ? t('picker.titlePick') : editing ? t('picker.titleChange') : t('picker.titleAdd')}
      width={860}
      footer={
        <>
          {settings.data?.admin && <AdminSwitch value={onlyCertified} />}
          <span className="flex-1" />
          <Button onClick={onClose}>{t('common.cancel')}</Button>
          <Button variant="primary" disabled={!chosen || busy} onClick={() => void add()}>{busy ? t('picker.reading') : editing || pickOnly ? t('picker.useData') : t('common.add')}</Button>
        </>
      }
    >
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <label className="relative min-w-0 flex-1">
          <Search size={14} className="pointer-events-none absolute left-2.5 top-2.5 text-ink-soft" />
          <input className={cx(inputCls, 'pl-8')} placeholder={t('picker.search')} aria-label={t('picker.searchLabel')} value={search} onChange={(e) => setSearch(e.target.value)} autoFocus />
        </label>
        <div role="tablist" className="inline-flex rounded-md border border-line p-0.5 text-sm">
          {(['datasets', 'all'] as const).map((v) => (
            <button key={v} role="tab" aria-selected={tab === v} className={cx('rounded px-3 py-1', tab === v ? 'bg-accent-soft font-medium' : 'text-ink-soft')} onClick={() => setTab(v)}>
              {v === 'datasets' ? t('picker.datasets') : t('picker.allData')}
            </button>
          ))}
        </div>
      </div>
      <div className="grid min-h-[360px] grid-cols-1 gap-4 md:grid-cols-[minmax(0,1fr)_300px]">
        <div className="max-h-[52vh] min-w-0 overflow-auto pr-1">
          {loading && <Spinner label={t('picker.readingList')} />}
          {!loading && tab === 'datasets' && (
            <>
              {group(t('picker.used'), sections.used)}
              {group(t('picker.certified'), sections.certified)}
              {group(onlyCertified ? t('picker.others') : t('picker.notCertified'), sections.others)}
              {sections.unpublished.length > 0 && (
                <section>
                  <h3 className="mb-1 mt-3 px-2 text-[11px] font-semibold uppercase tracking-wide text-ink-soft">{t('picker.notPublished')}</h3>
                  <ul className="space-y-0.5">
                    {sections.unpublished.map((d) => (
                      <li key={d.id} className="flex items-center gap-2 px-2 py-1.5 text-sm text-ink-faint" title={t('picker.publishFirst')}>
                        <Database size={15} className="shrink-0" /> <span className="truncate">{d.name}</span>
                      </li>
                    ))}
                  </ul>
                </section>
              )}
              {onlyCertified && <p className="mt-3 px-2 text-xs text-ink-soft">{t('picker.onlyCertifiedNote')}</p>}
              {datasetsEmpty && <p className="px-2 text-sm text-ink-soft">{search ? t('picker.noDatasetsMatch') : t('picker.noDatasets')}</p>}
            </>
          )}
          {!loading && tab === 'all' && (
            <>
              {group(t('picker.used'), sections.used)}
              {group(t('picker.models'), sections.models)}
              {group(t('picker.cubes'), sections.cubes)}
              {!sections.models.length && !sections.cubes.length && <p className="px-2 text-sm text-ink-soft">{search ? t('picker.nothingMatches') : t('picker.noOtherData')}</p>}
            </>
          )}
        </div>
        <Preview choice={chosen} />
      </div>
    </Modal>
  );
}

/** The selected data's columns: a dataset's profile (its first 1,000 rows), a model's columns, or a cube's fields. */
function Preview({ choice }: { choice: DataChoice | null }) {
  const datasetId = choice?.kind === 'dataset' ? choice.dataset.id : null;
  const model = choice?.kind === 'model' ? choice.model : null;
  const cube = choice?.kind === 'cube' ? choice.cube : choice?.kind === 'dataset' && !choice.model ? choice.cube ?? null : null;
  const profile = useQuery({ queryKey: ['dataset-profile', datasetId], queryFn: () => builderApi.profile(datasetId!), enabled: !!datasetId, staleTime: 5 * 60_000, retry: false });
  const modelQ = useQuery({ queryKey: ['metaModel', model?.domain, model?.model], queryFn: () => metaApi.model(model!.domain, model!.model), enabled: !!model, staleTime: 10 * 60_000, retry: false });
  const cubeQ = useQuery({ queryKey: ['cube', cube?.catalog, cube?.cube], queryFn: () => olapApi.cube(cube!.catalog, cube!.cube), enabled: !!cube && !datasetId, staleTime: 10 * 60_000, retry: false });
  if (!choice) return <aside className="rounded-md border border-dashed border-line p-3 text-sm text-ink-soft">{t('picker.pickToSee')}</aside>;
  const d = choice.kind === 'dataset' ? choice.dataset : null;
  const cols: { name: string; type: string; note?: string }[] = profile.data
    ? profile.data.columns.map((c) => ({ name: c.name, type: c.type.toLowerCase(), note: c.distinct != null ? (c.empty ? t('picker.distinctEmpty', { distinct: c.distinct, empty: c.empty }) : t('picker.distinct', { distinct: c.distinct })) : undefined }))
    : modelQ.data
      ? modelQ.data.categories.flatMap((c) => c.columns.map((col) => ({ name: col.name, type: col.dataType.toLowerCase(), note: c.name })))
      : cubeQ.data
        ? [...cubeQ.data.measures.map((m) => ({ name: m.caption, type: t('picker.measure') })), ...cubeQ.data.dimensions.flatMap((dim) => dim.hierarchies.flatMap((h) => h.levels.map((l) => ({ name: l.caption, type: t('picker.level'), note: dim.caption }))))]
        : [];
  const pending = profile.isLoading || modelQ.isLoading || cubeQ.isLoading;
  const error = profile.error ?? modelQ.error ?? cubeQ.error;
  return (
    <aside className="flex min-w-0 flex-col rounded-md border border-line p-3 text-sm" aria-label={t('common.preview')}>
      <p className="font-medium">{choiceName(choice)}</p>
      {d?.certification && <p className="text-xs text-ok">{d.certification.note ? t('picker.certifiedByNote', { by: d.certification.by, note: d.certification.note }) : t('picker.certifiedBy', { by: d.certification.by })}</p>}
      {d?.warning && <p className="text-xs text-danger">{d.warning.at ? t('picker.lastRefreshFailedAt', { at: new Date(d.warning.at).toLocaleString(currentLocale()) }) : t('picker.lastRefreshFailed')}</p>}
      {profile.data && <p className="text-xs text-ink-soft">{profile.data.truncated ? t('picker.firstRows', { count: profile.data.rows }) : t('picker.rows', { count: profile.data.rows })}</p>}
      <div className="mt-2 min-h-0 flex-1 overflow-auto">
        {pending && <Spinner label={t('picker.readingColumns')} />}
        {error && !pending && <p className="text-xs text-ink-soft">{t(d ? 'picker.columnsFailedPreview' : 'picker.columnsFailed', { error: error instanceof Error ? error.message : '' })}</p>}
        <ul className="space-y-1">
          {cols.slice(0, 60).map((c, i) => (
            <li key={i} className="flex items-baseline gap-2">
              <span className="min-w-0 flex-1 truncate">{c.name}</span>
              <span className="shrink-0 font-mono text-[11px] text-ink-soft">{c.type}</span>
              {c.note && <span className="hidden max-w-[40%] shrink-0 truncate text-[11px] text-ink-faint sm:inline">{c.note}</span>}
            </li>
          ))}
        </ul>
        {cols.length > 60 && <p className="mt-1 text-xs text-ink-faint">{t('picker.andMore', { count: cols.length - 60 })}</p>}
      </div>
    </aside>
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
