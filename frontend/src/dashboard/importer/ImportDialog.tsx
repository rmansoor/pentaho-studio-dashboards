import { useState } from 'react';
import { Button, Modal } from '@studio/common/components/ui';
import { FileDialog } from '@studio/common/components/FileDialog';
import { metaApi } from '@studio/common/lib/api';
import { homeFolder, readFile, saveFile } from '@studio/common/lib/repo';
import type { ModelRef } from '@studio/common/lib/types';
import { convertXdash } from './xdash';

/**
 * "Import Dashboard Designer file" (CWBA-144): pick an .xdash, convert it, write the dashboard and the analyses and
 * reports it needs to a new folder in the user's home, and show the import report.
 */
export function ImportDialog({ open, onClose, onOpenDashboard }: { open: boolean; onClose: () => void; onOpenDashboard: (path: string) => void }) {
  const [state, setState] = useState<{ kind: 'idle' } | { kind: 'running'; source: string } | { kind: 'done'; path: string; notes: string[]; files: number } | { kind: 'failed'; error: string }>({ kind: 'idle' });

  async function run(source: string) {
    setState({ kind: 'running', source });
    try {
      let models: ModelRef[] | null = null;
      const base = source.split('/').pop()!.replace(/\.xdash$/i, '');
      const folder = `${await homeFolder()}/${base.replace(/[\\/:*?"<>|]+/g, ' ').trim()} (imported)`;
      const result = await convertXdash(await readFile(source), {
        folder,
        readFile,
        async domainFor(domain, model) {
          models ??= await metaApi.models();
          const same = (d: string) => d === domain || d.replace(/\.xmi$/i, '') === domain.replace(/\.xmi$/i, '');
          return models.find((m) => m.model === model && same(m.domain))?.domain ?? null;
        },
      });
      for (const f of result.files) await saveFile(f.path, f.content);
      const path = `${folder}/${base}.xboard`;
      await saveFile(path, JSON.stringify(result.dashboard, null, 2));
      setState({ kind: 'done', path, notes: result.notes, files: result.files.length });
    } catch (e) {
      setState({ kind: 'failed', error: (e as Error).message });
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
      {state.kind === 'failed' && <p role="alert" className="text-sm text-danger">The import failed: {state.error}</p>}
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
