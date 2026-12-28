/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { addMeasure, placeLevel, toLevelField, toMeasureField, type DragItem, type Zone } from '@studio/common/analyzer/fields';
import type { AnalysisSpec } from '@studio/common/lib/types';
import { buildersTexts as t } from '../i18n/builders';

/**
 * A field dropped on the chart builder's layout (CWBA-303), as Analytics Studio's editor takes it: levels go on rows
 * or columns, measures in Measures (once each), and a field already on the layout moves. Filters on the chart come
 * from the dashboard's own filters (Settings), so a level dropped on Filters is answered with that hint.
 */
export function applyDrop(spec: AnalysisSpec, item: DragItem, zone: Zone, index?: number): { spec: AnalysisSpec; message?: string } {
  if (zone === 'filters') return { spec, message: t('errors.dropFilters') };
  if (item.from === 'list') {
    if (item.kind === 'level') {
      if (zone === 'measures') return { spec, message: t('errors.dropLevel') };
      return { spec: placeLevel(spec, toLevelField(item.level, item.hierarchy), zone, index) };
    }
    if (zone !== 'measures') return { spec, message: t('errors.dropMeasure') };
    if (spec.measures.some((m) => m.kind === 'base' && m.base === item.measure.uniqueName)) return { spec };
    return { spec: addMeasure(spec, toMeasureField(item.measure), index) };
  }
  if (item.kind === 'level' && (item.from === 'rows' || item.from === 'columns')) {
    const lf = spec[item.from][item.index];
    if (!lf || zone === 'measures') return { spec };
    return { spec: placeLevel(spec, lf, zone, index) };
  }
  if (item.kind === 'measure' && zone === 'measures') {
    const list = [...spec.measures];
    const [m] = list.splice(item.index, 1);
    if (!m) return { spec };
    list.splice(index === undefined ? list.length : index > item.index ? index - 1 : index, 0, m);
    return { spec: { ...spec, measures: list } };
  }
  return { spec };
}
