/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Bookmark, BookmarkCheck, Check, Copy, Pencil, Star, StarOff, Trash2 } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Button, Field, IconButton, Menu, Modal, inputCls, toast, type MenuItem } from '@studio/common/components/ui';
import type { DashboardSpec } from '@studio/common/lib/types';
import type { ParamState } from './params';
import { addView, currentView, deleteView, filtersOf, hasUrlFilters, paramsOf, renameView, setDefault, viewLink, viewsApi, type SavedView, type ViewStore } from './views';
import { dashboardTexts as t } from '../i18n/dashboard';

/**
 * Saved views (CWBA-154): the header's views menu. Save the current filters (and page) under a name, apply a view,
 * rename or delete it, make it your default, or copy its link. Views live in the user's own settings, so each user
 * has their own list and default. Opening the dashboard applies the default unless the address already carries
 * filters (a shared link wins).
 */
export function ViewsMenu({ path, spec, params, setAll, pageId, setPage }: {
  path: string;
  spec: DashboardSpec;
  params: ParamState;
  setAll: (p: ParamState) => void;
  pageId: string;
  setPage: (id: string) => void;
}) {
  const qc = useQueryClient();
  const key = ['saved-views', path];
  const q = useQuery({ queryKey: key, queryFn: () => viewsApi.load(path), staleTime: 60_000, retry: false });
  const store = q.data;
  const firstPage = spec.pages[0]?.id;
  const page = pageId === firstPage ? undefined : pageId;
  const filters = filtersOf(params, spec);
  const now = store ? currentView(store, filters, page) : undefined;
  const [naming, setNaming] = useState<{ view?: SavedView } | null>(null);

  // the user's default view, once, when the address names no filters of its own
  const applied = useRef(false);
  const urlHadFilters = useRef(hasUrlFilters(window.location.hash));
  useEffect(() => {
    if (applied.current || !store) return;
    applied.current = true;
    const def = store.views.find((v) => v.id === store.defaultId);
    if (!def || urlHadFilters.current) return;
    setAll(paramsOf(def, spec));
    if (def.page && spec.pages.some((p) => p.id === def.page)) setPage(def.page);
  }, [store, spec, setAll, setPage]);

  const save = async (next: ViewStore, done?: string) => {
    const prev = store;
    qc.setQueryData(key, next);
    try {
      await viewsApi.save(next);
      if (done) toast(done);
    } catch (e) {
      qc.setQueryData(key, prev);
      toast(e instanceof Error ? e.message : String(e), 'error');
    }
  };
  const apply = (v: SavedView) => {
    setAll(paramsOf(v, spec));
    setPage(v.page && spec.pages.some((p) => p.id === v.page) ? v.page : firstPage);
  };
  const copy = async (v: SavedView) => {
    const link = viewLink(v, window.location.href, firstPage);
    try {
      await navigator.clipboard.writeText(link);
      toast(t('views.linkCopied', { name: v.name }));
    } catch {
      window.prompt(t('copyPrompt'), link);
    }
  };

  const items: MenuItem[] = [
    { label: t('views.saveCurrent'), icon: <Bookmark size={14} />, disabled: !store, onSelect: () => setNaming({}) },
    ...(store && store.views.length ? [{ separator: true } as MenuItem] : []),
    ...(store?.views ?? []).map((v): MenuItem => {
      const isDefault = store!.defaultId === v.id;
      return {
        label: isDefault ? t('views.withDefault', { name: v.name }) : v.name,
        // a row with a submenu shows its icon, not `checked`: mark the view showing now with the check itself
        icon: now?.id === v.id ? <Check size={14} aria-label={t('views.showingNow')} /> : undefined,
        children: [
          { label: t('views.show'), icon: <Check size={14} />, onSelect: () => apply(v) },
          isDefault
            ? { label: t('views.stopDefault'), icon: <StarOff size={14} />, onSelect: () => save(setDefault(store!, null), t('views.ownFilters')) }
            : { label: t('views.makeDefault'), icon: <Star size={14} />, onSelect: () => save(setDefault(store!, v.id), t('views.isDefault', { name: v.name })) },
          { label: t('views.copyLink'), icon: <Copy size={14} />, onSelect: () => copy(v) },
          { label: t('views.rename'), icon: <Pencil size={14} />, onSelect: () => setNaming({ view: v }) },
          { separator: true },
          { label: t('views.delete'), icon: <Trash2 size={14} />, danger: true, onSelect: () => save(deleteView(store!, v.id), t('views.deleted', { name: v.name })) },
        ],
      };
    }),
    ...(q.isError ? [{ label: t('views.unreadable'), disabled: true } as MenuItem] : []),
  ];

  return (
    <>
      <Menu
        align="end"
        items={items}
        trigger={<IconButton label={now ? t('views.current', { name: now.name }) : t('views.saved')}>{now ? <BookmarkCheck size={16} /> : <Bookmark size={16} />}</IconButton>}
      />
      <NameDialog
        open={!!naming}
        initial={naming?.view?.name ?? ''}
        title={naming?.view ? t('views.renameTitle') : t('views.saveTitle')}
        onClose={() => setNaming(null)}
        onSave={(name) => {
          if (!store) return;
          if (naming?.view) void save(renameView(store, naming.view.id, name));
          else void save(addView(store, name, filters, page).store, t('views.savedToast', { name: name.trim() }));
          setNaming(null);
        }}
      />
    </>
  );
}

function NameDialog({ open, initial, title, onClose, onSave }: { open: boolean; initial: string; title: string; onClose: () => void; onSave: (name: string) => void }) {
  const [name, setName] = useState(initial);
  useEffect(() => setName(initial), [initial, open]);
  const ok = name.trim().length > 0;
  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={title} width={420}
      footer={<><Button onClick={onClose}>{t('views.cancel')}</Button><Button variant="primary" disabled={!ok} onClick={() => onSave(name)}>{t('views.save')}</Button></>}>
      <Field label={t('views.name')} hint={t('views.nameHint')}>
        <input className={inputCls} autoFocus value={name} maxLength={80} onChange={(e) => setName(e.target.value)}
          onKeyDown={(e) => { if (e.key === 'Enter' && ok) onSave(name); }} />
      </Field>
    </Modal>
  );
}
