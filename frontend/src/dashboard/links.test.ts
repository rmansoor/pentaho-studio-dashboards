import { describe, expect, it } from 'vitest';
import { vi } from 'vitest';
import { backLink, dashboardUrl, fileTitle, go, linkLabel, linkUrl } from './links';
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
});
