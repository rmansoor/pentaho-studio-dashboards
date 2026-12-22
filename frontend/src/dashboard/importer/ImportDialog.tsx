import { useState } from 'react';
import { Button, Modal } from '@studio/common/components/ui';
import { FileDialog } from '@studio/common/components/FileDialog';
import { metaApi } from '@studio/common/lib/api';
import { exists, homeFolder, readFile, saveFile } from '@studio/common/lib/repo';
import type { ModelRef } from '@studio/common/lib/types';
import { convertXdash } from './xdash';
import { createPrptReport, quickReportsArePrpt } from '../prptReports';

/**
 * "Import Dashboard Designer file" (CWBA-144): pick an .xdash, convert it, write the dashboard and the analyses and
 * reports it needs to a new folder in the user's home, and show the import report.
 */
export function ImportDialog({ open, onClose, onOpenDashboard }: { open: boolean; onClose: () => void; onOpenDashboard: (path: string) => void }) {
  const [state, setState] = useState<{ kind: 'idle' } | { kind: 'running'; source: string } | { kind: 'done'; path: string; notes: string[]; files: number } | { kind: 'failed'; error: string; written: string[] }>({ kind: 'idle' });

  async function run(source: string) {
    setState({ kind: 'running', source });
    const written: string[] = [];
    try {
      let models: ModelRef[] | null = null;
      const base = source.split('/').pop()!.replace(/\.xdash$/i, '');
      // a new folder each time: importing the same file again never overwrites an earlier import or edits made since
      const stem = `${await homeFolder()}/${base.replace(/[\\/:*?"<>|]+/g, ' ').trim()} (imported`;
      let folder = `${stem})`;
      for (let n = 2; await exists(folder); n++) folder = `${stem} ${n})`;
      const result = await convertXdash(await readFile(source), {
        folder,
        prptReports: await quickReportsArePrpt(),
        readFile,
        async domainFor(domain, model) {
          models ??= await metaApi.models();
          const same = (d: string) => d === domain || d.replace(/\.xmi$/i, '') === domain.replace(/\.xmi$/i, '');
          return models.find((m) => m.model === model && same(m.domain))?.domain ?? null;
        },
      });
      for (const f of result.files) {
        // a report as a .prpt is made by Studio Reporting from its Quick settings (CWBA-706)
        if (/\.prpt$/i.test(f.path)) await createPrptReport(f.path, JSON.parse(f.content));
        else await saveFile(f.path, f.content);
        written.push(f.path);
      }
      const path = `${folder}/${base}.xboard`;
      await saveFile(path, JSON.stringify(result.dashboard, null, 2));
      setState({ kind: 'done', path, notes: result.notes, files: result.files.length });
    } catch (e) {
      setState({ kind: 'failed', error: (e as Error).message, written });
    }
  }

  const close = () => {
    setState({ kind: 'idle' });
    onClose();
  };

  if (state.kind === 'idle') {
    return <FileDialog open={open} onOpenChange={(o) => !o && close()} mode="open" extensions={['xdash']} title="Import a Dashboard Designer file" onChoose={(p) => void run(p)} />;
  }
  return (
    <Modal open={open} onOpenChange={(o) => !o && close()} title="Import Dashboard Designer file" footer={
      state.kind === 'done' ? (
        <>
          <Button variant="ghost" onClick={close}>Close</Button>
          <Button variant="primary" onClick={() => onOpenDashboard(state.path)}>Open dashboard</Button>
        </>
      ) : state.kind === 'failed' ? <Button onClick={close}>Close</Button> : null
    }>
      {state.kind === 'running' && <p className="text-sm text-ink-soft">Converting {state.source}…</p>}
      {state.kind === 'failed' && (
        <div className="text-sm">
          <p role="alert" className="text-danger">The import failed: {state.error}</p>
          {state.written.length > 0 && (
            <>
              <p className="mt-2">These files were saved before it stopped; delete them if you don’t need them:</p>
              <ul className="mt-1 max-h-48 list-disc overflow-auto pl-5 text-ink-soft" aria-label="Files saved before the failure">
                {state.written.map((f) => <li key={f}>{f}</li>)}
              </ul>
            </>
          )}
        </div>
      )}
      {state.kind === 'done' && (
        <div className="text-sm">
          <p className="mb-2">Saved <span className="font-medium">{state.path}</span>{state.files ? `, with ${state.files} converted ${state.files === 1 ? 'file' : 'files'} next to it` : ''}.</p>
          {state.notes.length ? (
            <>
              <p className="mb-1 font-medium">What changed in the import</p>
              <ul className="max-h-72 list-disc space-y-1 overflow-auto pl-5 text-ink-soft" aria-label="Import report">
                {state.notes.map((n) => <li key={n}>{n}</li>)}
              </ul>
            </>
          ) : <p className="text-ink-soft">Everything carried over.</p>}
        </div>
      )}
    </Modal>
  );
}
