/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import type { DashboardWidget } from '@studio/common/lib/types';
import { GROUP_PARAM, alertJobParam, alertable, buildAlertSchedule, validEmail } from './alerts';
import { alertStopJob } from './AlertDialog';

/* CWBA-158: what an alert schedule carries. */
describe('smart alerts', () => {
  const w = (x: Partial<DashboardWidget>) => ({ id: 'w', title: 'T', showTitle: true, ...x }) as DashboardWidget;

  it('offers alerts on cube charts and KPI tiles only', () => {
    expect(alertable(w({ type: 'analysis', query: { kind: 'analysis' } as DashboardWidget['query'] }))).toBe('anomaly');
    expect(alertable(w({ type: 'kpi', path: '/home/a/Sales.xview' }))).toBe('both');
    expect(alertable(w({ type: 'report', query: { kind: 'report' } as DashboardWidget['query'] }))).toBeNull();
    expect(alertable(w({ type: 'text' }))).toBeNull();
  });

  it('puts the rule in its own job parameter, without the kind', () => {
    expect(alertJobParam({ kind: 'anomaly', widget: 'w', sensitivity: 'low', direction: 'up', skipCurrent: true })).toEqual({
      name: 'studioAnomaly', type: 'string', stringValue: ['{"widget":"w","sensitivity":"low","direction":"up","skipCurrent":true}'],
    });
    expect(alertJobParam({ kind: 'kpi', widget: 'k', op: 'LT', value: 5 }).name).toBe('studioKpiAlert');
  });

  it("builds the reader's own schedule, emailed to their address, with the dashboard's filters", () => {
    const body = buildAlertSchedule({ name: 'Alert: Sales', repeat: 'weekly', time: '08:30', weekday: 2, folder: '/home/pat' }, '/home/pat/W.xboard', 'pat', 'pat@example.com',
      { kind: 'anomaly', widget: 'w', sensitivity: 'medium', direction: 'both', skipCurrent: true }, { region: [{ u: '[Markets].[EMEA]', c: 'EMEA' }], empty: [] }, new Date(2026, 11, 23));
    const p = Object.fromEntries(body.jobParameters.map((x) => [x.name, x.stringValue[0]]));
    expect(body.inputFile).toBe('/home/pat/W.xboard');
    expect(body.outputFile).toBe('/home/pat');
    expect(p._SCH_EMAIL_TO).toBe('pat@example.com');
    expect(p['ActionAdapterQuartzJob-ActionUser']).toBe('pat');
    expect(JSON.parse(p.studioParams)).toEqual({ region: [{ u: '[Markets].[EMEA]', c: 'EMEA' }] });
    expect(body).toMatchObject({ cronJobTrigger: { cronString: '0 30 8 ? * 2 *', startYear: 126, startMonth: 11, startDay: 23 } });
    const noEmail = buildAlertSchedule({ name: 'A', repeat: 'daily', time: '07:00', weekday: 2, folder: '/home/pat' }, '/x.xboard', 'pat', '', { kind: 'kpi', widget: 'k', op: 'GT', value: 1 }, {});
    expect(noEmail.jobParameters.some((x) => x.name === '_SCH_EMAIL_TO')).toBe(false);
    expect(noEmail.jobParameters.some((x) => x.name === 'studioParams')).toBe(false);
  });

  it('a group alert names its role and asks the scheduler for no email (CWBA-809)', () => {
    const body = buildAlertSchedule({ name: 'A', repeat: 'daily', time: '07:00', weekday: 2, folder: '/home/pat' }, '/x.xboard', 'pat', 'pat@example.com',
      { kind: 'kpi', widget: 'k', op: 'GT', value: 1 }, {}, new Date(2026, 11, 23), 'Sales');
    const p = Object.fromEntries(body.jobParameters.map((x) => [x.name, x.stringValue[0]]));
    expect(p[GROUP_PARAM]).toBe('Sales');
    expect(p._SCH_EMAIL_TO ?? '').toBe('');
    expect(alertStopJob('?alertStop=L1')).toBe('L1');
    expect(alertStopJob('?x=1')).toBeNull();
    expect(alertStopJob(`?alertStop=${'x'.repeat(201)}`)).toBeNull();
  });

  it('takes one plain address', () => {
    expect(validEmail('pat@example.com')).toBe(true);
    expect(validEmail('a@example.com, b@example.com')).toBe(false);
    expect(validEmail('<script>@x')).toBe(false);
    expect(validEmail(`${'a'.repeat(250)}@x.io`)).toBe(false);
  });
});
