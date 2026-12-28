/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { describe, expect, it } from 'vitest';
import { vi } from 'vitest';
import { backLink, dashboardUrl, fileTitle, go, isReport, linkLabel, linkUrl, reportValue, isAnalysis } from './links';
import { readUrlParams } from './urlState';

const EMEA = { u: '[Markets].[EMEA]', c: 'EMEA' };
const Y2004 = { u: '[Time].[2004]', c: '2004' };
const DEV = { origin: 'http://localhost:5179', pathname: '/' };
const PUC = { origin: 'http://h', pathname: '/pentaho/api/repos/:public:Summary.xboard/xboard.view' };

describe('linked dashboards (CWBA-155)', () => {
  it('addresses the target the way this page is served', () => {
    expect(dashboardUrl('/public/Detail.xboard', '#f.t=x', PUC)).toMatch(/^http:\/\/h\/.*\/api\/repos\/:public:Detail\.xboard\/xboard\.view#f\.t=x$/);
    expect(dashboardUrl('/public/Detail.xboard', '', DEV)).toBe('http://localhost:5179/#type=dashboard&mode=view&path=%2Fpublic%2FDetail.xboard');
    expect(dashboardUrl('/public/Detail.xboard', '#f.t=x', DEV)).toBe('http://localhost:5179/#type=dashboard&mode=view&path=%2Fpublic%2FDetail.xboard&f.t=x');
  });

  it('opens the target with the clicked value and the carried filters, and a way back in this tab', () => {
    const link = { path: '/public/Detail.xboard', parameter: 'territory', carry: ['years', 'empty', 'territory'] };
    const params = { territory: [{ u: '[Markets].[APAC]', c: 'APAC' }], years: [Y2004], empty: [] };
    const from = { href: `${window.location.origin}/pentaho/x#f.years=[Time].[2004]`, title: 'Sales summary' };
    const url = linkUrl(link, EMEA, params, from);
    const hash = new URL(url).hash;
    expect(readUrlParams(hash, ['territory', 'years', 'empty'])).toEqual({ territory: [EMEA], years: [Y2004] });
    expect(backLink(hash)).toEqual(from);
    // a new tab or a panel has no way back
    expect(backLink(new URL(linkUrl({ ...link, open: 'tab' }, EMEA, params, from)).hash)).toBeNull();
    expect(backLink(new URL(linkUrl({ ...link, open: 'panel' }, EMEA, params, from)).hash)).toBeNull();
  });

  it('only goes back to this server', () => {
    expect(backLink('#back=https%3A%2F%2Fevil.example%2Fx&backTitle=Hi')).toBeNull();
    expect(backLink('#back=javascript%3Aalert(1)')).toBeNull();
    expect(backLink('#back=not%20a%20url')).toBeNull();
    expect(backLink('#f.x=1')).toBeNull();
    expect(backLink(`#back=${encodeURIComponent(`${window.location.origin}/a`)}`)?.title).toBe('the previous dashboard');
  });

  it('names the link in the click menu', () => {
    expect(fileTitle('/public/Territory detail.xboard')).toBe('Territory detail');
    expect(linkLabel({ path: '/public/Territory detail.xboard', parameter: 't' }, 'EMEA')).toBe('Open Territory detail for EMEA');
  });

  it('reloads when the target differs only in its hash', () => {
    const loc = { pathname: '/', search: '', assign: vi.fn(), reload: vi.fn() };
    go(`${window.location.origin}/#type=dashboard&path=x`, loc);
    expect(loc.assign).toHaveBeenCalled();
    expect(loc.reload).toHaveBeenCalledTimes(1);
    go(`${window.location.origin}/pentaho/api/repos/:x.xboard/xboard.view#f.a=1`, loc);
    expect(loc.reload).toHaveBeenCalledTimes(1);
  });

  it('opens a Studio report with plain prompt values (CWBA-201)', () => {
    expect(isReport('/public/Orders.xtable')).toBe(true);
    expect(isReport('/public/Detail.xboard')).toBe(false);
    expect(dashboardUrl('/public/Orders.xtable', '#f.f1=EMEA', PUC)).toMatch(/\/api\/repos\/:public:Orders\.xtable\/xtable\.view#f\.f1=EMEA$/);
    expect(dashboardUrl('/public/Orders.xtable', '', DEV)).toBe('http://localhost:5179/#type=report&mode=view&path=%2Fpublic%2FOrders.xtable');
    // member names become their key or caption; typed values drop their prefix; a relative period has no plain value
    expect(reportValue(EMEA)).toBe('EMEA');
    expect(reportValue({ u: '[Customers].[Euro+ Shopping]', c: 'Euro+ Shopping', key: '141' })).toBe('141');
    expect(reportValue({ u: 'd:2004-03-01', c: 'Mar 1, 2004' })).toBe('2004-03-01');
    expect(reportValue({ u: 'n:12', c: '12' })).toBe('12');
    expect(reportValue({ u: 'rel:3:month:1', c: 'Last 3 months' })).toBeNull();
    expect(reportValue({ u: 'Classic Cars', c: 'Classic Cars' })).toBe('Classic Cars');
    const link = { path: '/public/Orders.xtable', parameter: 'f1', carry: ['years'] };
    const from = { href: `${window.location.origin}/pentaho/x.xboard`, title: 'Sales summary' };
    const url = new URL(linkUrl(link, EMEA, { years: [Y2004, { u: 'rel:1:year:0', c: 'This year' }] }, from));
    const hs = new URLSearchParams(url.hash.slice(1));
    expect(hs.getAll('f.f1')).toEqual(['EMEA']);
    expect(hs.getAll('f.years')).toEqual(['2004']);
    // the report shows the way back too
    expect(backLink(url.hash)).toEqual(from);
  });

  it('opens an analysis in its own app with the value for its prompt (CWBA-202)', () => {
    expect(isAnalysis('/public/Sales.xview')).toBe(true);
    expect(dashboardUrl('/public/Sales.xview', '#f.territory=x', DEV)).toBe('http://localhost:5179/pentaho/api/repos/:public:Sales.xview/xview.view#f.territory=x');
    const url = linkUrl({ path: '/public/Sales.xview', parameter: 'territory', carry: ['years'] }, EMEA, { years: [Y2004] });
    expect(new URL(url).pathname).toMatch(/\/api\/repos\/:public:Sales\.xview\/xview\.view$/);
    // member unique names, in the dashboards' form, which the analysis reads and checks
    expect(decodeURIComponent(new URL(url).hash)).toBe('#f.years=[Time].[2004]&f.territory=[Markets].[EMEA]');
  });
});
