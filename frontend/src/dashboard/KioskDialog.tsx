/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useState } from 'react';
import { Copy, Tv } from 'lucide-react';
import { Button, Field, Modal, inputCls, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';
import { KIOSK_DEFAULTS, MIN_CYCLE, MIN_REFRESH, kioskUrl, type KioskOptions } from './kiosk';

/** Kiosk mode (CWBA-166): how long each page shows and how often the data refreshes, then open or copy the address. */
export function KioskDialog({ open, onClose, path, pages, refreshSeconds }: { open: boolean; onClose: () => void; path: string; pages: number; refreshSeconds?: number }) {
  const [cycle, setCycle] = useState(KIOSK_DEFAULTS.cycle);
  const [minutes, setMinutes] = useState(Math.max(1, Math.round((refreshSeconds || KIOSK_DEFAULTS.refresh) / 60)));
  const options: KioskOptions = { cycle: pages > 1 ? Math.max(MIN_CYCLE, cycle || 0) : 0, refresh: Math.max(MIN_REFRESH, (minutes || 0) * 60) };
  const url = kioskUrl(path, options);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(url);
      toast(t('kiosk.copied'));
    } catch {
      window.prompt(t('copyPrompt'), url);
    }
  };
  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('kiosk.title')} description={t('kiosk.description')} width={480}
      footer={<><Button onClick={copy}><Copy size={14} /> {t('kiosk.copy')}</Button><Button variant="primary" onClick={() => window.open(url, '_blank', 'noopener')}><Tv size={14} /> {t('kiosk.open')}</Button></>}>
      {pages > 1 ? (
        <Field label={t('kiosk.cycle')} hint={t('kiosk.cycleHint', { pages })}>
          <input type="number" min={MIN_CYCLE} className={inputCls} value={cycle} onChange={(e) => setCycle(Number(e.target.value))} />
        </Field>
      ) : (
        <p className="mb-3 text-sm text-ink-soft">{t('kiosk.onePage')}</p>
      )}
      <Field label={t('kiosk.refresh')}>
        <input type="number" min={1} className={inputCls} value={minutes} onChange={(e) => setMinutes(Number(e.target.value))} />
      </Field>
      <p className="break-all rounded-md bg-sunken px-2 py-1 font-mono text-xs text-ink-soft" data-testid="kiosk-url">{url}</p>
    </Modal>
  );
}
