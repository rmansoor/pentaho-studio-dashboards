/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useQuery } from '@tanstack/react-query';
import { ApiError, CONTEXT, getJson, send } from '@studio/common/lib/api';
import { buildScheduleRequest, type Repeat, type ScheduleForm } from '@studio/common/lib/schedule';
import type { DashboardWidget, ParamValue } from '@studio/common/lib/types';

/**
 * Smart alerts (CWBA-158). An alert is the reader's own schedule of the saved dashboard with one extra job parameter
 * naming a widget and how to judge it. The server runs the widget again as the reader, and sends only when its latest
 * period is unusual (or, for a KPI tile, crosses the number set), only to the reader's own address.
 */
export type Sensitivity = 'low' | 'medium' | 'high';
export type Direction = 'up' | 'down' | 'both';
export type KpiOp = 'GT' | 'GTE' | 'LT' | 'LTE';

export type AlertRule =
  | { kind: 'anomaly'; widget: string; sensitivity: Sensitivity; direction: Direction; skipCurrent: boolean }
  | { kind: 'kpi'; widget: string; op: KpiOp; value: number };

export interface AlertsMe {
  email: string;
  fromSignOn: boolean;
  address: string;
  alerts: number | null;
  maxAlerts: number;
  widgets?: string[];
}

export interface AlertFlag {
  series: string;
  period: string;
  value: number;
  expected: number;
  z?: number;
}

export interface AlertPreview {
  series: number;
  triggered: boolean;
  summary: string;
  flags: AlertFlag[];
  value?: number;
  period?: string;
}

/** Roles the reader may send group alerts to (CWBA-809): allowed ones they're in. */
export interface AlertGroups {
  roles: string[];
  maxMembers: number;
}

/** A group alert sent to the reader, and whether they stopped it. */
export interface GroupStop {
  job: string;
  creator: string;
  group: string;
  stopped: boolean;
}

export const GROUP_PARAM = 'studioAlertGroup';
export const ANOMALY_PARAM = 'studioAnomaly';
export const KPI_PARAM = 'studioKpiAlert';

const url = `${CONTEXT}/plugin/studio-dashboards/api/alerts`;

async function write<T>(method: 'POST' | 'PUT', to: string, body: unknown): Promise<T> {
  const res = await send(method, to, { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json', Accept: 'application/json' } });
  const out = (await res.json().catch(() => ({}))) as T & { error?: string };
  if (!res.ok) throw new ApiError(res.status, out.error ?? `${res.status}`);
  return out;
}

export const alertsApi = {
  me: (path?: string | null) => getJson<AlertsMe>(path ? `${url}/me?path=${encodeURIComponent(path)}` : `${url}/me`),
  setEmail: (email: string) => write<AlertsMe>('PUT', `${url}/me`, { email }),
  groups: () => getJson<AlertGroups>(`${url}/groups`),
  groupStop: (job: string) => getJson<GroupStop>(`${url}/group-stop?job=${encodeURIComponent(job)}`),
  setGroupStop: (job: string, stop: boolean) => write<GroupStop>('PUT', `${url}/group-stop`, { job, stop }),
  preview: (path: string, alert: AlertRule, params?: Record<string, ParamValue[]>) => write<AlertPreview>('POST', `${url}/preview`, { path, alert, ...(params ? { params } : {}) }),
};

/** The reader's alert address and their alerts on this dashboard. */
export function useAlertsMe(path: string | null | undefined, enabled = true) {
  return useQuery({ queryKey: ['alerts-me', path ?? ''], queryFn: () => alertsApi.me(path), enabled: enabled && !!path, staleTime: 60_000, retry: false });
}

/** Widgets an alert can watch: charts and KPI tiles on a cube (built here, or a saved analysis). */
export function alertable(w: DashboardWidget): 'anomaly' | 'both' | null {
  const onCube = w.query?.kind === 'analysis' || (!!w.path && /\.xview$/i.test(w.path));
  if (!onCube) return null;
  if (w.type === 'kpi') return 'both';
  return w.type === 'analysis' ? 'anomaly' : null;
}

/** The job parameter that makes a schedule an alert. */
export function alertJobParam(rule: AlertRule): { name: string; type: string; stringValue: string[] } {
  const { kind, ...rest } = rule;
  return { name: kind === 'anomaly' ? ANOMALY_PARAM : KPI_PARAM, type: 'string', stringValue: [JSON.stringify(rest)] };
}

export interface AlertScheduleForm {
  name: string;
  repeat: Extract<Repeat, 'daily' | 'weekly'>;
  time: string;
  weekday: number;
  folder: string;
}

/**
 * The scheduler request for an alert: the reader's own schedule of the dashboard, emailed to their own address (the
 * server sends to that address only, whatever the schedule says), with the dashboard's current filter values. A group
 * alert (CWBA-809) names the role instead and asks the scheduler for no email: the server writes to each member.
 */
export function buildAlertSchedule(f: AlertScheduleForm, path: string, owner: string, address: string, rule: AlertRule, params: Record<string, ParamValue[]>, today = new Date(), group?: string) {
  const iso = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
  const form: ScheduleForm = {
    name: f.name,
    repeat: f.repeat,
    startDate: iso,
    time: f.time,
    weekdays: [f.weekday],
    dayOfMonth: 1,
    outputFolder: f.folder,
    email: { enabled: !group && !!address, to: group ? '' : address, subject: '', message: '' },
  };
  const extra = [alertJobParam(rule)];
  if (group) extra.push({ name: GROUP_PARAM, type: 'string', stringValue: [group] });
  const values = Object.entries(params).filter(([, v]) => v.length);
  if (values.length) extra.push({ name: 'studioParams', type: 'string', stringValue: [JSON.stringify(Object.fromEntries(values.map(([k, v]) => [k, v.map((x) => ({ u: x.u, c: x.c }))])))] });
  return buildScheduleRequest(form, path, owner, `${f.name}.pdf`, extra);
}

/** A plain email address, one only (the server checks the same). */
export const validEmail = (s: string) => s.length <= 254 && /^[A-Za-z0-9._%+'-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$/.test(s);
