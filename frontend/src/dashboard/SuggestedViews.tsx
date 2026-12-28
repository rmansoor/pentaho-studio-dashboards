/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Sparkles } from 'lucide-react';
import { cx } from '@studio/common/components/ui';
import { CHART_TYPES } from '@studio/common/lib/chart';
import type { ChartType } from '@studio/common/lib/types';
import { suggestViews, type ChartShape } from './fieldStart';
import { widgetsTexts as t } from '../i18n/widgets';

/** Chart types that fit the chosen fields (CWBA-306), as chips; the current one is marked. */
export function SuggestedViews({ shape, current, onPick }: { shape: ChartShape; current: ChartType; onPick: (v: ChartType) => void }) {
  const views = suggestViews(shape);
  if (!views.length) return null;
  const label = (v: ChartType) => CHART_TYPES.find((c) => c.id === v)?.label ?? v;
  return (
    <div className="flex flex-wrap items-center gap-1" aria-label={t('suggested.label')}>
      <Sparkles size={12} className="text-accent" />
      <span className="text-xs text-ink-soft">{t('suggested.title')}</span>
      {views.map((v) => (
        <button
          key={v}
          type="button"
          aria-pressed={v === current}
          onClick={() => onPick(v)}
          className={cx('rounded-full border px-2 py-0.5 text-xs', v === current ? 'border-accent bg-accent-soft text-ink' : 'border-line text-ink-soft hover:border-accent')}
        >
          {label(v)}
        </button>
      ))}
    </div>
  );
}
