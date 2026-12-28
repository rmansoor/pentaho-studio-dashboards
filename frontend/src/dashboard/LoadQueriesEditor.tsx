/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Plus, Trash2 } from 'lucide-react';
import { useState } from 'react';
import { Button, Field, Modal, inputCls } from '@studio/common/components/ui';
import { parseLoadTime } from './freshness';
import { currentLocale } from '@studio/common/lib/i18n';
import { widgetsTexts as t } from '../i18n/widgets';
import { loadQueriesApi, queryId, type LoadQuery, type LoadQueryList } from './loadQueries';

type Row = LoadQuery & { key: number; result?: { ok: boolean; text: string } };

/**
 * Administrators' load-time queries (CWBA-189): name, database connection and SQL, each testable before saving. Saved
 * on the server for every dashboard to name; the SQL itself never goes into a dashboard.
 */
export function LoadQueriesEditor({ queries, onClose, onSaved }: { queries: LoadQuery[]; onClose: () => void; onSaved: (list: LoadQueryList) => void }) {
  const [rows, setRows] = useState<Row[]>(() => queries.map((q, i) => ({ ...q, sql: q.sql ?? '', key: i })));
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const patch = (key: number, p: Partial<Row>) => setRows((rs) => rs.map((r) => (r.key === key ? { ...r, ...p } : r)));
  /** An edit: the last test result no longer applies. */
  const edit = (key: number, p: Partial<Row>) => patch(key, { ...p, result: undefined });

  const test = async (r: Row) => {
    patch(r.key, { result: { ok: true, text: t('loadQueries.running') } });
    try {
      const { loadedAt } = await loadQueriesApi.test(r.connection, r.sql ?? '');
      const at = parseLoadTime(loadedAt);
      patch(r.key, { result: at ? { ok: true, text: t('loadQueries.loaded', { time: new Date(at).toLocaleString(currentLocale()) }) } : { ok: false, text: t('loadQueries.noTime') } });
    } catch (e) {
      patch(r.key, { result: { ok: false, text: (e as Error).message } });
    }
  };

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const taken: string[] = [];
      const list = rows.map((r) => {
        const id = r.id || queryId(r.name, [...taken, ...rows.map((x) => x.id).filter(Boolean)]);
        taken.push(id);
        return { id, name: r.name.trim(), connection: r.connection.trim(), sql: r.sql ?? '' };
      });
      onSaved(await loadQueriesApi.save(list));
      onClose();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setSaving(false);
    }
  };

  return (
    <Modal
      open
      onOpenChange={(o) => !o && onClose()}
      width={720}
      title={t('loadQueries.title')}
      description={t('loadQueries.description')}
      footer={
        <>
          <Button variant="ghost" onClick={onClose}>{t('cancel')}</Button>
          <Button variant="primary" onClick={() => void save()} disabled={saving}>{saving ? t('loadQueries.saving') : t('loadQueries.save')}</Button>
        </>
      }
    >
      <div className="space-y-4">
        {rows.length === 0 && <p className="text-sm text-ink-soft">{t('loadQueries.none')}</p>}
        {rows.map((r) => (
          <div key={r.key} className="space-y-2 rounded-lg border border-line p-3" aria-label={r.name ? t('loadQueries.query', { name: r.name }) : t('loadQueries.queryNew')}>
            <div className="grid grid-cols-2 gap-2">
              <Field label={t('loadQueries.name')}><input className={inputCls} value={r.name} placeholder={t('loadQueries.namePlaceholder')} onChange={(e) => edit(r.key, { name: e.target.value })} /></Field>
              <Field label={t('loadQueries.connection')}><input className={inputCls} value={r.connection} placeholder="SampleData" onChange={(e) => edit(r.key, { connection: e.target.value })} /></Field>
            </div>
            <Field label="SQL">
              <textarea className={`${inputCls} h-20 font-mono text-xs`} value={r.sql} placeholder="SELECT MAX(LOAD_TS) FROM ETL_AUDIT" onChange={(e) => edit(r.key, { sql: e.target.value })} />
            </Field>
            <div className="flex items-center gap-2">
              <Button variant="ghost" onClick={() => void test(r)} disabled={!r.connection.trim() || !r.sql?.trim()}>{t('loadQueries.test')}</Button>
              {r.result && <span role="status" className={`text-xs ${r.result.ok ? 'text-ink-soft' : 'text-danger'}`}>{r.result.text}</span>}
              <span className="flex-1" />
              <Button variant="ghost" aria-label={r.name ? t('removeItem', { name: r.name }) : t('loadQueries.removeQuery')} onClick={() => setRows((rs) => rs.filter((x) => x.key !== r.key))}><Trash2 size={14} /></Button>
            </div>
          </div>
        ))}
        <Button variant="ghost" onClick={() => setRows((rs) => [...rs, { id: '', name: '', connection: '', sql: '', key: Math.max(-1, ...rs.map((x) => x.key)) + 1 }])}>
          <Plus size={14} /> {t('loadQueries.add')}
        </Button>
        {error && <p role="alert" className="text-sm text-danger">{error}</p>}
      </div>
    </Modal>
  );
}
