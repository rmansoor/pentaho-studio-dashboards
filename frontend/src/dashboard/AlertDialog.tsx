/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { currentUser, homeFolder } from '@studio/common/lib/repo';
import { createSchedule } from '@studio/common/lib/schedule';
import { Button, Field, Modal, Select, Toggle, inputCls, toast } from '@studio/common/components/ui';
import type { DashboardWidget, ParamValue } from '@studio/common/lib/types';
import { alertable, alertsApi, buildAlertSchedule, useAlertsMe, validEmail, type AlertPreview, type AlertRule, type Direction, type KpiOp, type Sensitivity } from './alerts';
import { widgetsTexts as t } from '../i18n/widgets';

const DAYS = ['2', '3', '4', '5', '6', '7', '1'] as const;
type Day = (typeof DAYS)[number];

/**
 * "Alert me…" on a widget (CWBA-158): the reader's own alert on a saved dashboard. Unusual changes need no numbers:
 * the server learns what's usual from the widget's own history. A KPI tile can also alert when it crosses a number.
 * Test runs it now, as the reader, and shows what it finds. Everything shown is plain text.
 */
export function AlertDialog({
  open,
  onClose,
  path,
  dashboardTitle,
  widget,
  params,
}: {
  open: boolean;
  onClose: () => void;
  path: string | null;
  dashboardTitle: string;
  widget: DashboardWidget | null;
  params: Record<string, ParamValue[]>;
}) {
  const qc = useQueryClient();
  const me = useAlertsMe(path, open);
  const [kind, setKind] = useState<'anomaly' | 'kpi'>('anomaly');
  const [sensitivity, setSensitivity] = useState<Sensitivity>('medium');
  const [direction, setDirection] = useState<Direction>('both');
  const [skipCurrent, setSkipCurrent] = useState(true);
  const [op, setOp] = useState<KpiOp>('LT');
  const [value, setValue] = useState('');
  const [repeat, setRepeat] = useState<'daily' | 'weekly'>('daily');
  const [time, setTime] = useState('07:00');
  const [weekday, setWeekday] = useState<Day>('2');
  const [email, setEmail] = useState('');
  const [preview, setPreview] = useState<AlertPreview | null>(null);
  const [busy, setBusy] = useState<'test' | 'create' | null>(null);
  // group alerts (CWBA-809): only roles the reader may use are offered; none, and the choice isn't shown
  const groups = useQuery({ queryKey: ['alert-groups'], queryFn: alertsApi.groups, enabled: open, staleTime: 60_000, retry: false });
  const [to, setTo] = useState('');

  useEffect(() => {
    if (!open) return;
    setKind('anomaly');
    setPreview(null);
    setValue('');
    setTo('');
  }, [open, widget?.id]);
  useEffect(() => {
    if (me.data) setEmail(me.data.email);
  }, [me.data]);

  if (!widget) return null;
  const kinds = alertable(widget);
  const rule = (): AlertRule | null => {
    if (kind === 'anomaly') return { kind, widget: widget.id, sensitivity, direction, skipCurrent };
    const n = Number(value);
    return value.trim() !== '' && Number.isFinite(n) ? { kind, widget: widget.id, op, value: n } : null;
  };
  const address = email.trim() || (me.data?.fromSignOn ? me.data.address : '');
  const atLimit = me.data?.alerts != null && me.data.alerts >= me.data.maxAlerts;
  const group = to && groups.data?.roles.includes(to) ? to : '';
  const problem = !path
    ? t('alerts.saveFirst')
    : !rule()
      ? t('alerts.needValue')
      : !group && email.trim() && !validEmail(email.trim())
        ? t('alerts.badEmail')
        : atLimit
          ? t('alerts.atLimit', { max: String(me.data!.maxAlerts) })
          : null;

  const test = async () => {
    const r = rule();
    if (!path || !r) return;
    setBusy('test');
    try {
      setPreview(await alertsApi.preview(path, r, params));
    } catch (e) {
      toast(e instanceof Error ? e.message : String(e), 'error');
    } finally {
      setBusy(null);
    }
  };

  const create = async () => {
    const r = rule();
    if (problem || !path || !r) return;
    setBusy('create');
    try {
      if (!group && (me.data?.email ?? '') !== email.trim()) await alertsApi.setEmail(email.trim());
      const [owner, folder] = await Promise.all([currentUser(), homeFolder()]);
      const name = `${t('alerts.namePrefix')} ${widget.title || dashboardTitle}`.replace(/[\\/:*?"<>|]/g, ' ').slice(0, 120).trim();
      await createSchedule(buildAlertSchedule({ name, repeat, time, weekday: Number(weekday), folder }, path, owner, address, r, params, new Date(), group || undefined));
      toast(group ? t('alerts.createdGroup', { group }) : address ? t('alerts.created', { email: address }) : t('alerts.createdNoEmail', { folder }));
      void qc.invalidateQueries({ queryKey: ['alerts-me'] });
      onClose();
    } catch (e) {
      toast(e instanceof Error ? e.message : String(e), 'error');
    } finally {
      setBusy(null);
    }
  };

  return (
    <Modal
      open={open}
      onOpenChange={(o) => !o && onClose()}
      title={t('alerts.title', { widget: widget.title })}
      description={t('alerts.description')}
      footer={
        <>
          <Button variant="ghost" onClick={onClose}>{t('alerts.cancel')}</Button>
          <Button onClick={test} disabled={!path || !rule() || busy !== null}>{busy === 'test' ? t('alerts.testing') : t('alerts.test')}</Button>
          <Button variant="primary" onClick={create} disabled={!!problem || busy !== null}>{t('alerts.create')}</Button>
        </>
      }
    >
      {kinds === 'both' && (
        <Field label={t('alerts.kind')}>
          <Select value={kind} onChange={(k) => { setKind(k); setPreview(null); }} options={[{ value: 'anomaly', label: t('alerts.kindAnomaly') }, { value: 'kpi', label: t('alerts.kindKpi') }]} />
        </Field>
      )}
      {kind === 'anomaly' ? (
        <>
          <Field label={t('alerts.sensitivity')} hint={t('alerts.sensitivityHint')}>
            <Select value={sensitivity} onChange={setSensitivity} options={[{ value: 'low', label: t('alerts.low') }, { value: 'medium', label: t('alerts.medium') }, { value: 'high', label: t('alerts.high') }]} />
          </Field>
          <Field label={t('alerts.direction')}>
            <Select value={direction} onChange={setDirection} options={[{ value: 'both', label: t('alerts.both') }, { value: 'up', label: t('alerts.up') }, { value: 'down', label: t('alerts.down') }]} />
          </Field>
          <Toggle checked={skipCurrent} onChange={setSkipCurrent} label={t('alerts.skipCurrent')} />
        </>
      ) : (
        <div className="flex gap-2">
          <Field label={t('alerts.when')}>
            <Select value={op} onChange={setOp} options={[{ value: 'LT', label: t('alerts.below') }, { value: 'LTE', label: t('alerts.atOrBelow') }, { value: 'GT', label: t('alerts.above') }, { value: 'GTE', label: t('alerts.atOrAbove') }]} />
          </Field>
          <Field label={t('alerts.value')}>
            <input aria-label={t('alerts.value')} className={inputCls} inputMode="decimal" value={value} onChange={(e) => setValue(e.target.value)} />
          </Field>
        </div>
      )}
      <div className="flex gap-2">
        <Field label={t('alerts.check')}>
          <Select value={repeat} onChange={setRepeat} options={[{ value: 'daily', label: t('alerts.daily') }, { value: 'weekly', label: t('alerts.weekly') }]} />
        </Field>
        {repeat === 'weekly' && (
          <Field label={t('alerts.day')}>
            <Select value={weekday} onChange={setWeekday} options={DAYS.map((d) => ({ value: d, label: t(`alerts.days.d${d}`) }))} />
          </Field>
        )}
        <Field label={t('alerts.time')}>
          <input aria-label={t('alerts.time')} type="time" className={inputCls} value={time} onChange={(e) => setTime(e.target.value)} />
        </Field>
      </div>
      {!!groups.data?.roles.length && (
        <Field label={t('alerts.sendTo')}>
          <Select value={to} onChange={setTo} options={[{ value: '', label: t('alerts.sendToMe') }, ...groups.data.roles.map((r) => ({ value: r, label: t('alerts.sendToGroup', { group: r }) }))]} />
        </Field>
      )}
      {group ? (
        <p className="text-sm text-ink-soft" data-group-note>{t('alerts.groupNote', { max: String(groups.data?.maxMembers ?? 50) })}</p>
      ) : (
      <Field label={t('alerts.email')} hint={me.data?.fromSignOn && !email.trim() ? t('alerts.emailFromSignOn', { email: me.data.address }) : t('alerts.emailHint')}>
        <input aria-label={t('alerts.email')} className={inputCls} type="email" maxLength={254} value={email} placeholder={me.data?.fromSignOn ? me.data.address : 'name@example.com'} onChange={(e) => setEmail(e.target.value)} />
      </Field>
      )}
      {problem && path && <p role="alert" className="text-sm text-bad">{problem}</p>}
      {!path && <p className="text-sm text-ink-soft">{t('alerts.saveFirst')}</p>}
      {preview && (
        <div role="status" className="mt-2 rounded-md border border-line bg-sunken p-3 text-sm text-ink">
          {preview.triggered ? (
            <p className="whitespace-pre-line">{preview.summary}</p>
          ) : (
            <p>{kind === 'anomaly' ? t('alerts.nothingUnusual', { series: String(preview.series) }) : t('alerts.notCrossed', { value: preview.value == null ? '–' : String(preview.value) })}</p>
          )}
        </div>
      )}
    </Modal>
  );
}

/** The job id from a group alert's "Stop these alerts" link (CWBA-809): `…/xboard.view?alertStop=<job>`. */
export const alertStopJob = (search: string) => {
  const v = new URLSearchParams(search).get('alertStop');
  return v && v.length <= 200 ? v : null;
};

/**
 * Shown when a member follows a group alert's stop link: who sends it and to which group, and a button. The server
 * stops it for the signed-in user only, and answers nothing to anyone who isn't a member.
 */
export function GroupStopBanner({ job }: { job: string }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['alert-group-stop', job], queryFn: () => alertsApi.groupStop(job), retry: false, staleTime: Infinity });
  const [busy, setBusy] = useState(false);
  if (!q.data) return null;
  const d = q.data;
  const flip = async () => {
    setBusy(true);
    try {
      const next = await alertsApi.setGroupStop(job, !d.stopped);
      qc.setQueryData(['alert-group-stop', job], next);
      toast(next.stopped ? t('alerts.stopDone') : t('alerts.startDone'));
    } catch (e) {
      toast(e instanceof Error ? e.message : String(e), 'error');
    } finally {
      setBusy(false);
    }
  };
  return (
    <div role="status" className="no-print flex flex-wrap items-center gap-2 border-b border-line bg-accent-soft px-4 py-2 text-sm text-ink" data-group-stop>
      <span className="min-w-0 flex-1">{d.stopped ? t('alerts.stopBannerStopped', { creator: d.creator, group: d.group }) : t('alerts.stopBanner', { creator: d.creator, group: d.group })}</span>
      <Button size="sm" variant={d.stopped ? undefined : 'primary'} disabled={busy} onClick={() => void flip()}>{d.stopped ? t('alerts.startIt') : t('alerts.stopIt')}</Button>
    </div>
  );
}
