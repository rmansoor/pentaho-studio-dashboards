/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Button, Modal, inputCls } from '@studio/common/components/ui';
import type { DashboardWidget } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/*
 * A table widget's trend column and data bars (CWBA-793): a sparkline of each row across the columns, and data bars
 * behind every measure's numbers, whatever the analysis file itself says.
 */
type TableExtras = NonNullable<DashboardWidget['tableExtras']>;

export function TableExtrasDialog({ widget, onClose, onChange }: { widget: DashboardWidget | null; onClose: () => void; onChange: (x: TableExtras | undefined) => void }) {
  const x = widget?.tableExtras ?? {};
  const put = (patch: Partial<TableExtras>) => {
    const next = { ...x, ...patch };
    if (!next.trend) delete next.trend;
    if (!next.bars) delete next.bars;
    onChange(Object.keys(next).length ? next : undefined);
  };
  return (
    <Modal
      open={!!widget}
      onOpenChange={(o) => !o && onClose()}
      title={t('tableExtras.title', { title: widget?.title ?? '' })}
      description={t('tableExtras.description')}
      footer={<Button variant="primary" onClick={onClose}>{t('tableExtras.done')}</Button>}
    >
      <div className="grid grid-cols-2 gap-3">
        <label className="block text-xs">
          {t('tableExtras.trend')}
          <select className={inputCls} value={x.trend ?? ''} onChange={(e) => put({ trend: (e.target.value || undefined) as TableExtras['trend'] })}>
            <option value="">{t('tableExtras.none')}</option>
            <option value="line">{t('tableExtras.line')}</option>
            <option value="bar">{t('tableExtras.bar')}</option>
          </select>
        </label>
        <label className="block text-xs">
          {t('tableExtras.bars')}
          <select className={inputCls} value={x.bars ?? ''} onChange={(e) => put({ bars: (e.target.value || undefined) as TableExtras['bars'] })}>
            <option value="">{t('tableExtras.none')}</option>
            <option value="bar-red">{t('tableExtras.red')}</option>
            <option value="bar-green">{t('tableExtras.green')}</option>
            <option value="bar-blue">{t('tableExtras.blue')}</option>
          </select>
        </label>
      </div>
      <p className="mt-2 text-xs text-ink-soft">{t('tableExtras.viewHint')}</p>
    </Modal>
  );
}
