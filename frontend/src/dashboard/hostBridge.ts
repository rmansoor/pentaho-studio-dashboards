/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useRef, type MutableRefObject } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson, pluginApi } from '@studio/common/lib/api';
import type { ParamState } from './params';
import { PREFIX, encodeValue, readUrlParams } from './urlState';

/**
 * CWBA-156: the dashboard view talking to a page that embeds it (the studio-dashboard component).
 *
 * Messages are only read from the window that frames this one, and only when their origin is exactly one of the
 * server's embed-host-origins. The page starts with `helix:hello`; from then on the view answers that origin, and
 * only that origin: it never posts to "*", and it says nothing before the hello.
 *
 * From the page: `helix:hello`, `helix:setParameters` {parameters}, `helix:refresh`.
 * To the page: `helix:ready` {parameters}, `helix:parametersChanged` {parameters},
 * `helix:widgetClick` {widget, parameter, values}, `helix:resize` {height}.
 *
 * Parameter values are written as in the view's address (`f.<name>=<value>`): a member's unique name, `d:2004-01-01`,
 * `n:5`, … ; they are checked the same way, so a page can't send anything a shared link couldn't.
 */
export const MESSAGE = 'helix:';

export type HostParameters = Record<string, string[]>;

export interface BridgeOptions {
  /** The origins allowed to embed this server's dashboards. */
  origins: string[];
  /** This window and the one that frames it. */
  self: Window;
  host: Window;
  /** The dashboard's parameter names; others are ignored. */
  known: string[];
  setParameters(p: ParamState): void;
  refresh(): void;
  current(): ParamState;
}

export interface Bridge {
  /** The origin that said hello, once one has. */
  origin(): string | null;
  parametersChanged(p: ParamState): void;
  widgetClick(widget: string, parameter: string, values: ParamState[string]): void;
  resize(height: number): void;
  close(): void;
}

/** Parameters as the page sees them: each name with its values written as in the address. */
export function toHost(p: ParamState): HostParameters {
  return Object.fromEntries(Object.entries(p).map(([k, vs]) => [k, vs.map(encodeValue)]));
}

/** What a page sent, read like a shared link: unknown names, malformed values and non-strings are dropped. */
export function fromHost(raw: unknown, known: string[]): ParamState {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {};
  const hs = new URLSearchParams();
  for (const [k, vs] of Object.entries(raw as Record<string, unknown>)) {
    if (!known.includes(k) || !Array.isArray(vs)) continue;
    const strings = vs.filter((v): v is string => typeof v === 'string');
    if (!strings.length) hs.append(PREFIX + k, '');
    for (const v of strings) hs.append(PREFIX + k, v);
  }
  return readUrlParams(`#${hs.toString()}`, known);
}

/** How tall the view would be with nothing scrolling inside it. */
export function contentHeight(doc: Document): number {
  const page = doc.documentElement.scrollHeight;
  const area = doc.querySelector<HTMLElement>('[data-embed-scroll]');
  return area ? page - area.clientHeight + area.scrollHeight : page;
}

export function createBridge(o: BridgeOptions): Bridge {
  let origin: string | null = null;
  let height = -1;
  const post = (type: string, body: Record<string, unknown>) => {
    if (origin) o.host.postMessage({ type: MESSAGE + type, ...body }, origin);
  };
  const onMessage = (e: MessageEvent) => {
    if (e.source !== o.host || !o.origins.includes(e.origin)) return;
    const data = e.data as { type?: unknown; parameters?: unknown } | null;
    if (!data || typeof data !== 'object' || typeof data.type !== 'string' || !data.type.startsWith(MESSAGE)) return;
    const type = data.type.slice(MESSAGE.length);
    if (type === 'hello') {
      // the first listed page to say hello is the one the view talks to; it says hello until answered
      if (origin && origin !== e.origin) return;
      origin = e.origin;
      post('ready', { parameters: toHost(o.current()) });
      if (height >= 0) post('resize', { height });
      return;
    }
    // everything else only from the page that said hello
    if (e.origin !== origin) return;
    if (type === 'setParameters') {
      const p = fromHost(data.parameters, o.known);
      if (Object.keys(p).length) o.setParameters(p);
    } else if (type === 'refresh') {
      o.refresh();
    }
  };
  o.self.addEventListener('message', onMessage);
  return {
    origin: () => origin,
    parametersChanged: (p) => post('parametersChanged', { parameters: toHost(p) }),
    widgetClick: (widget, parameter, values) => post('widgetClick', { widget, parameter, values: values.map(encodeValue) }),
    resize: (h) => {
      const next = Math.ceil(h);
      if (next === height) return;
      height = next;
      post('resize', { height: next });
    },
    close: () => o.self.removeEventListener('message', onMessage),
  };
}

/** The server's embed-host-origins; empty while loading or when nothing is listed. */
export function useEmbedHostOrigins(enabled: boolean): string[] {
  const q = useQuery({
    queryKey: ['dashboards-system-status'],
    queryFn: () => getJson<{ embedHostOrigins?: string[] }>(`${pluginApi('dashboard')}/system/status`),
    staleTime: 10 * 60_000,
    retry: false,
    enabled,
  });
  return (q.data as { embedHostOrigins?: string[] } | undefined)?.embedHostOrigins ?? [];
}

/**
 * The bridge for a dashboard in view mode inside another page's frame; null otherwise (the console, a tab of its
 * own, edit mode, or nothing listed).
 */
export function useHostBridge(active: boolean, o: Omit<BridgeOptions, 'origins' | 'self' | 'host'>, bridge: MutableRefObject<Bridge | null>) {
  const framed = typeof window !== 'undefined' && window.parent !== window;
  const origins = useEmbedHostOrigins(active && framed);
  const latest = useRef(o);
  latest.current = o;
  const key = origins.join(' ');
  useEffect(() => {
    if (!active || !framed || !origins.length) return;
    const b = createBridge({
      origins,
      self: window,
      host: window.parent,
      known: latest.current.known,
      setParameters: (p) => latest.current.setParameters(p),
      refresh: () => latest.current.refresh(),
      current: () => latest.current.current(),
    });
    bridge.current = b;
    // the page's height if nothing scrolled inside it: the dashboard scrolls in its own area, so add what's hidden there
    const measure = () => b.resize(contentHeight(document));
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure);
    ro?.observe(document.body);
    const area = document.querySelector('[data-embed-scroll]');
    if (area) {
      ro?.observe(area);
      for (const c of Array.from(area.children)) ro?.observe(c);
    }
    return () => {
      ro?.disconnect();
      b.close();
      bridge.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, framed, key]);
}
