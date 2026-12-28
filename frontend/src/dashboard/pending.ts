/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import type { DashboardSpec, ParamValue } from '@studio/common/lib/types';
import { sameValues } from './paramAdmin';
import type { ParamState } from './params';

/**
 * Filters applied with a button (CWBA-199). With `applyFilters: 'button'`, filter controls write to a pending set;
 * widgets keep the applied values until Apply. A pending value equal to the applied one isn't a change.
 */

export const appliesOnButton = (spec: DashboardSpec) => spec.applyFilters === 'button';

/** The pending set after a filter control chooses `v` for `name`. */
export function hold(pending: ParamState, applied: ParamState, name: string, v: ParamValue[]): ParamState {
  if (sameValues(v, applied[name] ?? [])) {
    if (!(name in pending)) return pending;
    const { [name]: _, ...rest } = pending;
    return rest;
  }
  return { ...pending, [name]: v };
}

/** The parameters whose pending value differs from the applied one. */
export const changed = (pending: ParamState, applied: ParamState) => Object.keys(pending).filter((k) => !sameValues(pending[k], applied[k] ?? []));

/** What filter controls show: the applied values with the pending ones over them. */
export const shown = (applied: ParamState, pending: ParamState): ParamState => (Object.keys(pending).length ? { ...applied, ...pending } : applied);

/** The pending set without some parameters (one applied at once by a click, a chip or a saved view). */
export function drop(pending: ParamState, names: string[]): ParamState {
  if (!names.some((n) => n in pending)) return pending;
  return Object.fromEntries(Object.entries(pending).filter(([k]) => !names.includes(k)));
}
