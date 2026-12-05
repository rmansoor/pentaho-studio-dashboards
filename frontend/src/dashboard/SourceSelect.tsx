import { useQuery } from '@tanstack/react-query';
import { inputCls } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';

/**
 * A cube or reporting model, as "olap|catalog|cube" or "meta|domain|model" (the assistant, CWBA-151, and starter
 * dashboards, CWBA-152).
 */
export function SourceSelect({ value, onChange, enabled = true }: { value: string; onChange: (v: string) => void; enabled?: boolean }) {
  const cubes = useQuery({ queryKey: ['cubes'], queryFn: olapApi.cubes, enabled });
  const models = useQuery({ queryKey: ['metaModels'], queryFn: metaApi.models, enabled });
  return (
    <select className={inputCls} value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">Choose a cube or reporting model…</option>
      <optgroup label="Cubes (analyses and charts)">
        {cubes.data?.map((c) => <option key={`${c.catalog}|${c.cube}`} value={`olap|${c.catalog}|${c.cube}`}>{c.catalog} · {c.cube}</option>)}
      </optgroup>
      <optgroup label="Reporting models (tables)">
        {models.data?.map((m) => <option key={`${m.domain}|${m.model}`} value={`meta|${m.domain}|${m.model}`}>{m.name}</option>)}
      </optgroup>
    </select>
  );
}
