/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useSyncExternalStore } from 'react';

/**
 * Preview as role (CWBA-164): an administrator sees the open dashboard's data as a member of one role sees it.
 *
 * While a role is set, every widget query (the batched query endpoint and the builder's tables and charts) carries
 * `previewRole`, and the server runs it as a stand-in user with only that role. Queries never fall back to the
 * direct, per-query endpoints in a preview, since those would run as the administrator; widgets whose content can't
 * be run as a role (embedded pages) show a note instead. The server refuses the preview to anyone but an
 * administrator, so this state only decides what the page asks for.
 */
export interface PreviewState {
  role: string;
  /** The dashboard previewed, for the server's audit log. */
  path: string | null;
}

let state: PreviewState | null = null;
const listeners = new Set<() => void>();

export function previewState(): PreviewState | null {
  return state;
}

export function setPreview(next: PreviewState | null) {
  if (next && !next.role) next = null;
  if (state?.role === next?.role && state?.path === next?.path) return;
  state = next;
  listeners.forEach((l) => l());
}

export function subscribePreview(l: () => void) {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
}

/** The request fields of the current preview, or none. */
export function previewFields(): { previewRole?: string; previewPath?: string } {
  return state ? { previewRole: state.role, ...(state.path ? { previewPath: state.path } : {}) } : {};
}

/** Adds the preview's fields to a builder request body. */
export function withPreview<T extends object>(body: T): T {
  return state ? { ...body, ...previewFields() } : body;
}

export function usePreview(): PreviewState | null {
  return useSyncExternalStore(subscribePreview, previewState, previewState);
}
