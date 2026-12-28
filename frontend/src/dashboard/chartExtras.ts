/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { ChartExtras } from '@studio/common/lib/chartExtras';
import type { DashboardSpec, DashboardWidget } from '@studio/common/lib/types';
import type { ParamState } from './params';

/*
 * A chart widget's extras (CWBA-168) as the chart draws them: its forecast, its reference lines with a parameter's
 * value where one is named (a target the viewer can change), and the dashboard's events unless the widget hides them.
 */

/** A parameter's value as a number: a number parameter's, or a what-if scenario's; null when it isn't one. */
export function paramNumber(params: ParamState, name: string): number | null {
  const v = params[name]?.[0];
  if (!v) return null;
  const n = Number(v.u === '' ? v.c : v.u);
  return Number.isFinite(n) ? n : Number.isFinite(Number(v.c)) ? Number(v.c) : null;
}

export function chartExtrasFor(widget: Pick<DashboardWidget, 'chartExtras'>, spec: Pick<DashboardSpec, 'events'> | undefined, params: ParamState): ChartExtras | undefined {
  const x = widget.chartExtras;
  const events = x?.events === false ? [] : spec?.events ?? [];
  const references = (x?.references ?? []).flatMap((r) => {
    const value = r.parameter ? paramNumber(params, r.parameter) : r.value ?? null;
    return value === null ? [] : [{ label: r.label, value, to: r.to, color: r.color }];
  });
  const forecast = x?.forecast && x.forecast.periods > 0 ? x.forecast : undefined;
  if (!forecast && !references.length && !events.length) return undefined;
  return { forecast, references, events: events.map((e) => ({ at: e.at, label: e.label })) };
}
