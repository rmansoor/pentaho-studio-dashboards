import { Check, ListFilter, Pencil, Plus, Trash2, X } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Button, IconButton, Modal, cx, inputCls } from '@studio/common/components/ui';
import type { DashboardParamType, DashboardSpec } from '@studio/common/lib/types';
import { addParam, isUnused, nameProblem, paramUsage, removeParams, renameParam, renameProblem, sameValues, setParamDefaults, setParamLabel, unusedParams, usageText } from './paramAdmin';
import { valueText, type ParamState } from './params';
import { addFilterFor, bindToExisting } from './filterFor';
import { FilterPicker } from './FilterPicker';

const TYPE: Record<DashboardParamType, string> = {
  members: 'List',
  date: 'Date',
  dateRange: 'Date range',
  number: 'Number range',
  text: 'Text',
  scenario: 'What-if',
};

/**
 * The editor's Parameters dialog (CWBA-198): every parameter the dashboard has, where it is used, its label (what
 * filter chips, the Filters sheet and schedules show) and the value viewers start with. Parameters can be renamed
 * (everywhere the dashboard names them), added, and removed when nothing uses them. Changes apply together.
 */
export function ParametersDialog({ open, onClose, spec, params, onApply, pageId }: {
  open: boolean;
  onClose: () => void;
  spec: DashboardSpec;
  /** The filters as the editor has them now: "Use current value" makes one of them the default. */
  params: ParamState;
  /** The edited dashboard, and the parameters renamed (old name → new name). */
  onApply: (next: DashboardSpec, renamed: Record<string, string>) => void;
  /** The page a new filter control goes on (CWBA-203). */
  pageId?: string;
}) {
  const [draft, setDraft] = useState(spec);
  // original name → current name, for parameters renamed in this dialog
  const [renamed, setRenamed] = useState<Record<string, string>>({});
  const [renaming, setRenaming] = useState<{ name: string; to: string } | null>(null);
  const [adding, setAdding] = useState<string | null>(null);
  // "Add a filter for…" (CWBA-203): pick from the dashboard's data instead of typing a name
  const [picking, setPicking] = useState(false);
  useEffect(() => {
    if (!open) return;
    setDraft(spec);
    setRenamed({});
    setRenaming(null);
    setAdding(null);
    setPicking(false);
  }, [open, spec]);

  // the editor's current value of a parameter, under the name it had when the dialog opened
  const original = (name: string) => Object.entries(renamed).find(([, now]) => now === name)?.[0] ?? name;
  const current = (name: string) => params[original(name)] ?? [];

  const commitRename = () => {
    if (!renaming) return;
    const { name, to } = renaming;
    if (to === name) return setRenaming(null);
    if (renameProblem(draft, name, to)) return;
    setDraft(renameParam(draft, name, to));
    const from = original(name);
    setRenamed((r) => ({ ...r, [from]: to }));
    setRenaming(null);
  };
  const commitAdd = () => {
    if (adding === null || nameProblem(draft, adding)) return;
    setDraft(addParam(draft, adding));
    setAdding(null);
  };
  const unused = unusedParams(draft);
  const apply = () => {
    const effective = Object.fromEntries(Object.entries(renamed).filter(([from, to]) => from !== to));
    onApply(draft, effective);
    onClose();
  };

  return (
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title="Parameters"
      description="The values filters set and widgets listen to. Labels show in the filter chips and schedules; viewers start with the default."
      width={760}
      footer={
        picking ? (
          // choosing a filter (CWBA-204): one way out, back to the list; Apply returns there
          <Button onClick={() => setPicking(false)}>Back to parameters</Button>
        ) : (
        <>
          <div className="mr-auto flex items-center gap-2">
            {!picking && <Button size="sm" onClick={() => setPicking(true)}><ListFilter size={14} /> Add a filter for…</Button>}
            {adding === null ? (
              !picking && <Button size="sm" variant="ghost" title="A parameter with no filter control: set by clicks, or used in text" onClick={() => setAdding('')}><Plus size={14} /> Empty parameter</Button>
            ) : (
              <NameInput value={adding} label="New parameter name" problem={adding ? nameProblem(draft, adding) : null} onChange={setAdding} onCommit={commitAdd} onCancel={() => setAdding(null)} />
            )}
            {unused.length > 0 && (
              <Button size="sm" variant="ghost" onClick={() => setDraft(removeParams(draft, unused))}>
                <Trash2 size={14} /> Remove {unused.length} unused
              </Button>
            )}
          </div>
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" onClick={apply}>Apply</Button>
        </>
        )
      }
    >
      {!picking && (
      <label className="mb-3 flex flex-wrap items-center gap-2 text-sm">
        <span className="font-medium">Filters apply</span>
        <select
          className={cx(inputCls, 'h-8 w-auto')}
          value={draft.applyFilters ?? 'auto'}
          onChange={(e) => {
            const { applyFilters: _, ...rest } = draft;
            setDraft(e.target.value === 'button' ? { ...rest, applyFilters: 'button' } : rest);
          }}
        >
          <option value="auto">As viewers choose them</option>
          <option value="button">When viewers press Apply</option>
        </select>
        <span className="text-xs text-ink-soft">Apply suits heavy dashboards: change several filters, then run the widgets once.</span>
      </label>
      )}
      {picking ? (
        <FilterPicker
          spec={draft}
          onAdd={(c, binds, reuse) => {
            setDraft(reuse ? bindToExisting(draft, reuse, binds) : addFilterFor(draft, c, binds, pageId ?? draft.pages[0]?.id).spec);
            setPicking(false);
          }}
        />
      ) : draft.parameters.length === 0 ? (
        <p className="text-sm text-ink-soft">No parameters yet. Choose <b>Add a filter for…</b> to filter by a level or column of this dashboard’s data.</p>
      ) : (
        <ul className="divide-y divide-line" aria-label="Parameters">
          {draft.parameters.map((p) => {
            const u = paramUsage(draft, p.name);
            const now = current(p.name);
            const isDefault = sameValues(now, p.defaults);
            const editing = renaming?.name === p.name;
            return (
              <li key={p.name} className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 gap-y-1 py-2.5" data-param={p.name}>
                <div className="flex min-w-0 items-center gap-2">
                  <input
                    className={cx(inputCls, 'h-8 max-w-[14rem]')}
                    aria-label={`Label for ${p.name}`}
                    value={p.label}
                    maxLength={80}
                    onChange={(e) => setDraft(setParamLabelRaw(draft, p.name, e.target.value))}
                    onBlur={(e) => setDraft(setParamLabel(draft, p.name, e.target.value))}
                  />
                  {editing ? (
                    <NameInput
                      value={renaming.to}
                      label={`New name for ${p.name}`}
                      problem={renaming.to !== p.name ? renameProblem(draft, p.name, renaming.to) : null}
                      onChange={(to) => setRenaming({ name: p.name, to })}
                      onCommit={commitRename}
                      onCancel={() => setRenaming(null)}
                    />
                  ) : (
                    <span className="inline-flex items-center gap-1 text-xs text-ink-soft">
                      <code className="rounded bg-sunken px-1 py-0.5">{p.name}</code>
                      {p.type !== 'scenario' && (
                        <IconButton label={`Rename ${p.name}`} onClick={() => setRenaming({ name: p.name, to: p.name })}><Pencil size={13} /></IconButton>
                      )}
                    </span>
                  )}
                  <span className="rounded-full border border-line px-2 py-0.5 text-xs text-ink-soft">{TYPE[p.type] ?? p.type}</span>
                </div>
                <div className="flex items-center justify-end">
                  <IconButton label={isUnused(u) ? `Remove ${p.name}` : `${p.name} is in use`} disabled={!isUnused(u)} onClick={() => setDraft(removeParams(draft, [p.name]))}>
                    <Trash2 size={14} />
                  </IconButton>
                </div>
                <div className="col-span-2 flex flex-wrap items-center gap-2 text-xs">
                  <span className="text-ink-soft">Default:</span>
                  <span className="font-medium" data-default>{p.defaults.length ? valueText(p.defaults) : 'All'}</span>
                  {!isDefault && (
                    <Button size="sm" variant="ghost" onClick={() => setDraft(setParamDefaults(draft, p.name, now))}>
                      Use current value ({now.length ? valueText(now) : 'All'})
                    </Button>
                  )}
                  {p.defaults.length > 0 && (
                    <Button size="sm" variant="ghost" onClick={() => setDraft(setParamDefaults(draft, p.name, []))}>Clear (All)</Button>
                  )}
                </div>
                <div className={cx('col-span-2 text-xs', isUnused(u) ? 'italic text-ink-soft' : 'text-ink-faint')}>{usageText(u)}</div>
              </li>
            );
          })}
        </ul>
      )}
      {Object.keys(renamed).length > 0 && (
        <p className="mt-3 text-xs text-ink-soft">Links and saved views that name a renamed parameter lose that filter.</p>
      )}
    </Modal>
  );
}

// while typing, keep the label as typed (spaces included); it is tidied when the field loses focus
const setParamLabelRaw = (spec: DashboardSpec, name: string, label: string): DashboardSpec => ({
  ...spec,
  parameters: spec.parameters.map((p) => (p.name === name ? { ...p, label } : p)),
});

function NameInput({ value, label, problem, onChange, onCommit, onCancel }: {
  value: string;
  label: string;
  problem: string | null;
  onChange: (v: string) => void;
  onCommit: () => void;
  onCancel: () => void;
}) {
  return (
    <span className="inline-flex items-center gap-1">
      <input
        autoFocus
        className={cx(inputCls, 'h-7 w-40 font-mono text-xs', problem && 'border-danger')}
        aria-label={label}
        aria-invalid={!!problem}
        title={problem ?? undefined}
        value={value}
        onChange={(e) => onChange(e.target.value.trim())}
        onKeyDown={(e) => {
          if (e.key === 'Enter') { e.preventDefault(); onCommit(); }
          if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); onCancel(); }
        }}
      />
      <IconButton label="Done" disabled={!value || !!problem} onClick={onCommit}><Check size={13} /></IconButton>
      <IconButton label="Cancel" onClick={onCancel}><X size={13} /></IconButton>
      {problem && <span role="alert" className="text-xs text-danger">{problem}</span>}
    </span>
  );
}
