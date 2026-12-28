/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { Sparkles } from 'lucide-react';
import { useMemo } from 'react';
import { isAdditive } from '@studio/common/lib/totals';
import type { AnalysisSpec, CellSetJson, CubeMeta, DashboardWidget } from '@studio/common/lib/types';
import { assistantApi } from './assistant';
import { widgetsTexts as t } from '../i18n/widgets';
import { columnsAddUp, insightFacts, numbersOutside, phrase, rowsUnit, tableFromCellSet } from './insights';

/**
 * A widget's narrative caption (CWBA-153): the computed facts in a fixed template, or worded by the assistant when the
 * widget asks for that and it's on. The assistant's caption is checked here too: one with a number the facts don't
 * have is dropped for the template. It follows the widget's filters, since it reads the widget's own result.
 */
export function InsightCaption({ widget, spec, meta, cellSet }: { widget: DashboardWidget; spec: AnalysisSpec; meta: CubeMeta | undefined; cellSet: CellSetJson | null }) {
  const unit = rowsUnit(spec, meta);
  const measure = spec.measures[0]?.caption ?? '';
  const facts = useMemo(() => {
    if (!cellSet) return [];
    const caption = (u: string) => spec.measures.find((m) => m.base === u)?.caption ?? meta?.measures.find((m) => m.uniqueName === u)?.caption ?? '';
    return insightFacts({ table: tableFromCellSet(cellSet, caption), measure, unit, sum: columnsAddUp(cellSet), adds: !cellSet.truncated && !!spec.measures[0] && isAdditive(spec.measures[0], meta) });
  }, [cellSet, spec.measures, meta, measure, unit]);
  const template = useMemo(() => phrase(facts, measure, unit), [facts, measure, unit]);
  const wantAssistant = widget.insight?.style === 'assistant' && facts.length > 0;
  const status = useQuery({ queryKey: ['assistant-status'], queryFn: assistantApi.status, enabled: wantAssistant, staleTime: 60_000 });
  const worded = useQuery({
    queryKey: ['insight', measure, unit, facts],
    queryFn: () => assistantApi.insight({ measure, unit, facts }),
    enabled: wantAssistant && !!status.data?.insights,
    staleTime: 10 * 60_000,
    retry: false,
  });
  if (!facts.length) return null;
  const text = worded.data?.worded && !numbersOutside(worded.data.text, facts, measure).length ? worded.data.text : template;
  const byAssistant = text !== template;
  return (
    <p className="shrink-0 px-1 pt-1 text-xs leading-snug text-ink-soft" data-insight={byAssistant ? 'assistant' : 'facts'} title={byAssistant ? t('insight.byAssistant') : undefined}>
      {byAssistant && <Sparkles size={11} className="mr-1 inline align-[-1px] text-accent" />}
      {text}
    </p>
  );
}
