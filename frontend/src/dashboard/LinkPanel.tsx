/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { ExternalLink, X } from 'lucide-react';
import { useConsoleModal } from '@studio/common/lib/consoleModal';
import { useCallback, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { IconButton } from '@studio/common/components/ui';
import type { ParamValue, WidgetLink } from '@studio/common/lib/types';
import { fileTitle, go, linkUrl } from './links';
import type { ParamState } from './params';
import { widgetsTexts as t } from '../i18n/widgets';

/**
 * Linked dashboards (CWBA-155): what a widget's click opens, and the side panel a link can open in. The panel shows
 * the target dashboard beside this one; "Open" moves to it in this tab, keeping the way back.
 */
export function useLinkOpener(title: string | undefined, params: ParamState) {
  const [panel, setPanel] = useState<{ title: string; url: string; full: string } | null>(null);
  const open = useCallback(
    (link: WidgetLink, value: ParamValue) => {
      const from = { href: window.location.href, title: title || t('link.previousDashboard') };
      const where = link.open ?? 'same';
      if (where === 'tab') window.open(linkUrl(link, value, params), '_blank', 'noopener');
      else if (where === 'panel') setPanel({ title: t('link.panelTitle', { file: fileTitle(link.path), value: value.c }), url: linkUrl(link, value, params), full: linkUrl({ ...link, open: 'same' }, value, params, from) });
      else go(linkUrl(link, value, params, from));
    },
    [title, params],
  );
  const element = <LinkPanel panel={panel} onClose={() => setPanel(null)} />;
  return { open, panel: element };
}

function LinkPanel({ panel, onClose }: { panel: { title: string; url: string; full: string } | null; onClose: () => void }) {
  // CWBA-829: the Helix console dims and blocks its chrome while this panel covers the page.
  useConsoleModal(panel !== null);
  useEffect(() => {
    if (!panel) return;
    const esc = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', esc);
    return () => window.removeEventListener('keydown', esc);
  }, [panel, onClose]);
  if (!panel) return null;
  return createPortal(
    <div className="fixed inset-0 z-40 flex justify-end bg-black/20" onClick={onClose}>
      <aside role="dialog" aria-label={panel.title} className="flex h-full w-[min(900px,90vw)] flex-col bg-surface shadow-xl" onClick={(e) => e.stopPropagation()}>
        <div className="flex h-10 shrink-0 items-center gap-1 border-b border-line px-3">
          <span className="min-w-0 flex-1 truncate text-sm font-semibold">{panel.title}</span>
          <IconButton label={t('link.openHere')} onClick={() => go(panel.full)}><ExternalLink size={15} /></IconButton>
          <IconButton label={t('close')} onClick={onClose}><X size={16} /></IconButton>
        </div>
        <iframe title={panel.title} src={panel.url} className="min-h-0 flex-1 border-0" />
      </aside>
    </div>,
    document.body,
  );
}
