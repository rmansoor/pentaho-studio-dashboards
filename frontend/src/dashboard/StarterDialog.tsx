import { useQueryClient } from '@tanstack/react-query';
import { LayoutTemplate } from 'lucide-react';
import { useState } from 'react';
import { Button, Field, Modal } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { exists, homeFolder, saveFile } from '@studio/common/lib/repo';
import { fileStem } from './assistant';
import { SourceSelect } from './SourceSelect';
import { COUNT_CAP, cubeStarter, levelCounts, levelsToCount, modelStarter, textCardinality, textColumns, type StarterPlan } from './starter';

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
      setStep('Reading the source');
      let plan: StarterPlan;
      if (kind === 'olap') {
        const meta = await qc.fetchQuery({ queryKey: ['cube', a, b], queryFn: () => olapApi.cube(a, b), staleTime: 600_000 });
        setStep('Looking at its levels');
        plan = cubeStarter(meta, await levelCounts(levelsToCount(meta), async (level) => (await olapApi.members(a, b, level, undefined, COUNT_CAP)).members));
      } else {
        const model = await qc.fetchQuery({ queryKey: ['metaModel', a, b], queryFn: () => metaApi.model(a, b), staleTime: 600_000 });
        setStep('Looking at its values');
        plan = modelStarter(model, await textCardinality(model, textColumns(model), (body) => metaApi.query(body), (done, of) => setStep(`Looking at its values (${done} of ${of})`)));
      }
      setStep('Saving');
      const dir = folder ?? (await homeFolder());
      const paths: Record<string, string> = {};
      for (const d of plan.docs) {
        const stem = fileStem(d.spec.title);
        let path = `${dir}/${stem}.${d.ext}`;
        for (let n = 2; await exists(path); n++) path = `${dir}/${stem} (${n}).${d.ext}`;
        await saveFile(path, JSON.stringify(d.spec, null, 2));
        paths[d.key] = path;
      }
      onCreated(plan, paths);
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setStep(null);
    }
  };

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title="Start from a cube or model" width={520}
      footer={<><Button onClick={onClose}>Cancel</Button><Button variant="primary" disabled={!source || !!step} onClick={build}><LayoutTemplate size={14} /> {step ? `${step}…` : 'Create dashboard'}</Button></>}>
      <Field label="From">
        <SourceSelect value={source} onChange={setSource} enabled={open} />
      </Field>
      <p className="text-xs text-ink-soft">
        A cube gives KPI tiles, a trend over time, breakdowns and filters. A reporting model gives summary, top-10 and detail tables with filters.
        The analyses and reports are saved {folder ? 'beside the dashboard' : 'in your home folder'}; a dashboard that already has widgets gets the starter on a new page.
      </p>
      {error && <p role="alert" className="mt-2 rounded-md bg-danger/10 px-2 py-1.5 text-sm text-danger">{error}</p>}
    </Modal>
  );
}
