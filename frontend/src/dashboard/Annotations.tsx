/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Plus, Trash2 } from 'lucide-react';
import { useId } from 'react';
import { Button, Modal, inputCls } from '@studio/common/components/ui';
import type { DashboardWidget, WidgetAnnotation } from '@studio/common/lib/types';
import { dashboardTexts as t } from '../i18n/dashboard';

/*
 * Annotations (CWBA-167): arrows, highlights and notes drawn over a widget for storytelling. They are stored in the
 * widget's spec in fractions of its body, so they stay put when the widget is resized, and the PDF draws them too.
 */

export const ANNOTATION_COLOR = '#d97706';
const KINDS = ['arrow', 'highlight', 'callout'] as const;
const pct = (v: number | undefined, otherwise = 0) => `${Math.round((v ?? otherwise) * 1000) / 10}%`;
const clamp = (v: number) => Math.max(0, Math.min(1, v));

/** A new mark of a kind, placed near the middle so it is seen at once. */
export function newAnnotation(kind: WidgetAnnotation['kind'], taken: WidgetAnnotation[]): WidgetAnnotation {
  const id = `a${Date.now().toString(36)}${taken.length}`;
  if (kind === 'arrow') return { id, kind, x: 0.2, y: 0.2, x2: 0.5, y2: 0.5 };
  if (kind === 'highlight') return { id, kind, x: 0.35, y: 0.3, w: 0.3, h: 0.4 };
  return { id, kind, x: 0.55, y: 0.1, text: '' };
}

/** The marks drawn over a widget's body: shapes in an SVG, notes as text a screen reader reads. */
export function AnnotationLayer({ marks }: { marks: WidgetAnnotation[] | undefined }) {
  const markerId = useId().replace(/:/g, '');
  if (!marks?.length) return null;
  const colors = [...new Set(marks.map((m) => m.color ?? ANNOTATION_COLOR))];
  const marker = (c: string) => `${markerId}-${colors.indexOf(c)}`;
  return (
    <div className="pointer-events-none absolute inset-0 z-[5]" data-annotations>
      <svg className="absolute inset-0 h-full w-full overflow-visible" aria-hidden>
        <defs>
          {colors.map((c) => (
            <marker key={c} id={marker(c)} viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
              <path d="M0 0 L10 5 L0 10 z" fill={c} />
            </marker>
          ))}
        </defs>
        {marks.map((m) => {
          const c = m.color ?? ANNOTATION_COLOR;
          if (m.kind === 'highlight')
            return <rect key={m.id} x={pct(m.x)} y={pct(m.y)} width={pct(Math.min(m.w ?? 0.2, 1 - m.x))} height={pct(Math.min(m.h ?? 0.2, 1 - m.y))} rx="6" fill={c} fillOpacity="0.16" stroke={c} strokeWidth="2" />;
          if (m.x2 === undefined || m.y2 === undefined) return null;
          return <line key={m.id} x1={pct(m.x)} y1={pct(m.y)} x2={pct(m.x2)} y2={pct(m.y2)} stroke={c} strokeWidth="2.5" markerEnd={`url(#${marker(c)})`} />;
        })}
      </svg>
      {marks
        .filter((m) => m.kind === 'callout' && m.text)
        .map((m) => (
          <p
            key={m.id}
            className="absolute max-w-[45%] rounded-md border-2 bg-surface px-2 py-1 text-xs font-medium text-ink shadow-sm"
            style={{ left: pct(m.x), top: pct(m.y), borderColor: m.color ?? ANNOTATION_COLOR }}
            data-callout
          >
            {m.text}
          </p>
        ))}
    </div>
  );
}

/** Edits a widget's annotations with fields only, so it works with the keyboard alone; the widget shows them live. */
export function AnnotationsDialog({ widget, onClose, onChange }: { widget: DashboardWidget | null; onClose: () => void; onChange: (marks: WidgetAnnotation[]) => void }) {
  const marks = widget?.annotations ?? [];
  const put = (id: string, patch: Partial<WidgetAnnotation>) => onChange(marks.map((m) => (m.id === id ? { ...m, ...patch } : m)));
  const num = (m: WidgetAnnotation, key: 'x' | 'y' | 'x2' | 'y2' | 'w' | 'h') => (
    <label key={key} className="block text-xs">
      {t(`annotate.${key}`)}
      <input
        type="number"
        min={0}
        max={100}
        step={1}
        className={inputCls}
        value={Math.round((m[key] ?? 0) * 100)}
        onChange={(e) => put(m.id, { [key]: clamp(Number(e.target.value) / 100) })}
      />
    </label>
  );
  return (
    <Modal
      open={!!widget}
      onOpenChange={(o) => !o && onClose()}
      title={t('annotate.title', { title: widget?.title ?? '' })}
      description={t('annotate.description')}
      width={600}
      footer={<Button variant="primary" onClick={onClose}>{t('annotate.done')}</Button>}
    >
      <div className="flex flex-wrap items-center gap-2">
        {KINDS.map((k) => (
          <Button key={k} size="sm" onClick={() => onChange([...marks, newAnnotation(k, marks)])}>
            <Plus size={14} /> {t(`annotate.${k}`)}
          </Button>
        ))}
      </div>
      {!marks.length && <p className="mt-3 text-sm text-ink-soft">{t('annotate.none')}</p>}
      <ol className="mt-3 space-y-3">
        {marks.map((m, i) => (
          <li key={m.id} className="rounded-lg border border-line p-2" data-annotation-id={m.id}>
            <fieldset>
              <legend className="mb-1 flex w-full items-center text-sm font-semibold">
                {t('annotate.item', { kind: t(`annotate.${m.kind}`), n: i + 1 })}
              </legend>
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                {num(m, 'x')}
                {num(m, 'y')}
                {m.kind === 'highlight' && [num(m, 'w'), num(m, 'h')]}
                {m.kind === 'arrow' && [num(m, 'x2'), num(m, 'y2')]}
                {m.kind === 'callout' && m.x2 !== undefined && [num(m, 'x2'), num(m, 'y2')]}
                <label className="block text-xs">
                  {t('annotate.color')}
                  <input type="color" className="block h-8 w-full rounded border border-line" value={m.color ?? ANNOTATION_COLOR} onChange={(e) => put(m.id, { color: e.target.value })} />
                </label>
              </div>
              {m.kind === 'callout' && (
                <>
                  <label className="mt-2 block text-xs">
                    {t('annotate.text')}
                    <textarea className={inputCls} rows={2} maxLength={280} value={m.text ?? ''} onChange={(e) => put(m.id, { text: e.target.value })} />
                  </label>
                  <label className="mt-1 flex items-center gap-2 text-xs">
                    <input
                      type="checkbox"
                      checked={m.x2 !== undefined}
                      onChange={(e) => put(m.id, e.target.checked ? { x2: clamp(m.x - 0.2), y2: clamp(m.y + 0.3) } : { x2: undefined, y2: undefined })}
                    />
                    {t('annotate.pointer')}
                  </label>
                </>
              )}
              <div className="mt-2 text-right">
                <Button size="sm" variant="ghost" onClick={() => onChange(marks.filter((x) => x.id !== m.id))}>
                  <Trash2 size={14} /> {t('annotate.remove')}
                </Button>
              </div>
            </fieldset>
          </li>
        ))}
      </ol>
    </Modal>
  );
}
