import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button, toast } from '@studio/common/components/ui';
import { CONTEXT, getJson, postJson } from '@studio/common/lib/api';

const URL = `${CONTEXT}/plugin/studio-dashboards/api/system/settings-restore`;
const LABEL: Record<string, string> = {
  'load-time-queries.json': 'load-time queries',
  'widget-assistant.json': 'assistant settings',
  'dashboard-builder.json': 'dashboard builder settings',
};

/**
 * Administrators only (the endpoint refuses everyone else, and then nothing shows): settings saved in the repository
 * before they moved to the server's file system, waiting because nothing shows an administrator wrote them last.
 * Restoring keeps them as they are; saving new settings replaces them.
 */
export function SettingsRestoreBar() {
  const qc = useQueryClient();
  const pending = useQuery({ queryKey: ['settings-restore'], queryFn: () => getJson<{ pending: string[] }>(URL), retry: false, staleTime: 5 * 60_000 });
  const restore = useMutation({
    mutationFn: () => postJson<{ restored: string[] }>(URL, {}),
    onSuccess: (r) => {
      toast(`Restored the ${r.restored.map((n) => LABEL[n] ?? n).join(', ')}.`);
      void qc.invalidateQueries({ queryKey: ['settings-restore'] });
      void qc.invalidateQueries({ queryKey: ['assistant-status'] });
      void qc.invalidateQueries({ queryKey: ['builder-settings'] });
      void qc.invalidateQueries({ queryKey: ['load-queries'] });
    },
    onError: (e) => toast(e instanceof Error ? e.message : String(e), 'error'),
  });
  const names = pending.data?.pending ?? [];
  if (!names.length) return null;
  return (
    <div role="region" aria-label="Settings to restore" className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-accent-soft px-4 py-1.5 text-xs">
      <span>
        The {names.map((n) => LABEL[n] ?? n).join(', ')} saved before this update {names.length > 1 ? 'are' : 'is'} off until you restore {names.length > 1 ? 'them' : 'it'}. They moved
        to the server; the old copies could also be changed by authors, so check them after restoring.
      </span>
      <Button size="sm" variant="primary" className="ml-auto" disabled={restore.isPending} onClick={() => restore.mutate()}>Restore</Button>
    </div>
  );
}
