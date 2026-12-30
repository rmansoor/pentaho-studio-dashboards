/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useState } from 'react';
import { Plus, Trash2, TriangleAlert } from 'lucide-react';
import { Button, Field, IconButton, Modal, Select, Toggle, cx, inputCls, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';
import { COLOR_KEYS, FONTS, accentInk, contrast, readLogo, themeId, themeStyle, themesApi, type BrandTheme, type ColorKey } from './themes';

/**
 * Brand themes, for administrators (CWBA-166): a list of themes, each a name, colours on the Helix tokens, a font and
 * a logo, with a sample of how a dashboard looks in it. Saved as one list; the server checks every theme again.
 */
export function BrandThemesDialog({ open, onClose, themes, onSaved }: { open: boolean; onClose: () => void; themes: BrandTheme[]; onSaved: (themes: BrandTheme[]) => void }) {
  const [draft, setDraft] = useState<BrandTheme[]>(themes);
  const [chosen, setChosen] = useState(0);
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    if (open) {
      setDraft(themes);
      setChosen(0);
    }
  }, [open, themes]);
  const theme = draft[chosen] as BrandTheme | undefined;
  const update = (patch: Partial<BrandTheme>) => setDraft((d) => d.map((x, i) => (i === chosen ? { ...x, ...patch } : x)));
  const setColor = (k: ColorKey, v: string | undefined) => theme && update({ colors: { ...theme.colors, [k]: v } as BrandTheme['colors'] });
  const add = () => {
    const name = t('brand.newName', { n: draft.length + 1 });
    setDraft((d) => [...d, { id: themeId(name, d.map((x) => x.id)), name, colors: { accent: '#3451d1' } }]);
    setChosen(draft.length);
  };
  const remove = () => {
    setDraft((d) => d.filter((_, i) => i !== chosen));
    setChosen(0);
  };
  const save = async () => {
    setSaving(true);
    try {
      const saved = await themesApi.save(draft);
      onSaved(saved.themes);
      toast(t('brand.saved'));
      onClose();
    } catch (e) {
      toast(e instanceof Error ? e.message : String(e), 'error');
    } finally {
      setSaving(false);
    }
  };
  // CWBA-1390: text on the accent takes the better of white and the dark ink
  const lowContrast = theme && contrast(theme.colors.accent, accentInk(theme.colors.accent)) < 4.5;

  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('brand.title')} description={t('brand.description')} width={820}
      footer={<><Button onClick={onClose}>{t('brand.cancel')}</Button><Button variant="primary" disabled={saving} onClick={save}>{t('brand.save')}</Button></>}>
      <div className="flex min-h-[380px] gap-4 max-sm:flex-col">
        <div className="w-48 shrink-0">
          <ul aria-label={t('brand.list')} className="space-y-0.5">
            {draft.map((th, i) => (
              <li key={th.id}>
                <button aria-current={i === chosen ? 'true' : undefined} onClick={() => setChosen(i)}
                  className={cx('flex w-full items-center gap-2 rounded-md px-2 py-1.5 text-left text-sm', i === chosen ? 'bg-accent-soft text-ink' : 'text-ink-soft hover:bg-sunken')}>
                  <span aria-hidden className="h-3 w-3 shrink-0 rounded-full border border-line" style={{ background: th.colors.accent }} />
                  <span className="truncate">{th.name}</span>
                </button>
              </li>
            ))}
          </ul>
          <Button size="sm" className="mt-2" onClick={add}><Plus size={14} /> {t('brand.add')}</Button>
        </div>
        {theme ? (
          <div className="grid min-w-0 flex-1 grid-cols-2 gap-x-4 max-sm:grid-cols-1">
            <div>
              <Field label={t('brand.name')}>
                <input className={inputCls} value={theme.name} maxLength={60} onChange={(e) => update({ name: e.target.value })} />
              </Field>
              <Field label={t('brand.font')}>
                <Select value={theme.font ?? 'Plus Jakarta Sans'} onChange={(font) => update({ font })} options={FONTS.map((f) => ({ value: f, label: f }))} />
              </Field>
              <Toggle checked={!!theme.dark} onChange={(dark) => update({ dark })} label={t('brand.dark')} />
              <Field label={t('brand.logo')} hint={t('brand.logoHint')}>
                <div className="flex items-center gap-2">
                  {theme.logo && <img src={theme.logo} alt={t('brand.logoAlt', { name: theme.name })} className="h-8 max-w-[120px] object-contain" />}
                  <input type="file" accept="image/png,image/jpeg" aria-label={t('brand.logo')} className="min-w-0 text-xs"
                    onChange={(e) => {
                      const f = e.target.files?.[0];
                      if (!f) return;
                      readLogo(f).then((logo) => update({ logo })).catch((err: Error) => toast(err.message === 'size' ? t('brand.logoSize') : t('brand.logoType'), 'error'));
                    }} />
                  {theme.logo && <IconButton label={t('brand.logoRemove')} onClick={() => update({ logo: undefined })}><Trash2 size={14} /></IconButton>}
                </div>
              </Field>
            </div>
            <div>
              <fieldset>
                <legend className="mb-1 block text-xs font-medium uppercase tracking-wide text-ink-soft">{t('brand.colors')}</legend>
                {COLOR_KEYS.map((k) => (
                  <div key={k} className="mb-1 flex items-center gap-2 text-sm">
                    <input type="color" aria-label={t(`brand.color.${k}`)} value={theme.colors[k] ?? '#ffffff'} onChange={(e) => setColor(k, e.target.value)}
                      className={cx('h-7 w-9 cursor-pointer rounded border border-line bg-surface', !theme.colors[k] && 'opacity-40')} />
                    <span className="flex-1">{t(`brand.color.${k}`)}</span>
                    {k !== 'accent' && theme.colors[k] && <button className="text-xs text-accent hover:underline" onClick={() => setColor(k, undefined)}>{t('brand.useDefault')}</button>}
                    {k !== 'accent' && !theme.colors[k] && <span className="text-xs text-ink-faint">{t('brand.default')}</span>}
                  </div>
                ))}
              </fieldset>
              {lowContrast && <p className="mt-1 flex items-center gap-1 text-xs text-danger"><TriangleAlert size={13} /> {t('brand.lowContrast')}</p>}
            </div>
            <div className="col-span-2 max-sm:col-span-1">
              <span className="mb-1 block text-xs font-medium uppercase tracking-wide text-ink-soft">{t('brand.sample')}</span>
              <div data-testid="brand-sample" className={cx('rounded-lg border border-line p-3', theme.dark && 'theme-dark')} style={{ ...themeStyle(theme), background: 'var(--color-canvas)', color: 'var(--color-ink)' }}>
                <div className="flex items-center gap-3">
                  {theme.logo && <img src={theme.logo} alt="" className="h-6 max-w-[100px] object-contain" />}
                  <span className="font-semibold">{theme.name}</span>
                </div>
                <div className="mt-2 flex gap-2">
                  <div className="flex-1 rounded-md border border-line bg-surface p-2"><div className="text-xs text-ink-soft">{t('brand.sampleKpi')}</div><div className="text-xl font-semibold">1,234,567</div></div>
                  <div className="flex flex-1 items-end gap-1 rounded-md border border-line bg-surface p-2">
                    {[40, 70, 55, 90].map((h, i) => <div key={i} className="w-4 rounded-t bg-accent" style={{ height: h / 3 }} />)}
                  </div>
                  <button className="self-center rounded-md bg-accent px-3 py-1 text-sm text-accent-ink" tabIndex={-1}>{t('brand.sampleButton')}</button>
                </div>
              </div>
              <Button size="sm" variant="danger" className="mt-3" onClick={remove}><Trash2 size={14} /> {t('brand.remove')}</Button>
            </div>
          </div>
        ) : (
          <p className="flex-1 text-sm text-ink-soft">{t('brand.none')}</p>
        )}
      </div>
    </Modal>
  );
}
