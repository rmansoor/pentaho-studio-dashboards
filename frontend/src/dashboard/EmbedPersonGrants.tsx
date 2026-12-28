/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { Button, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';
import { dashboardUrl } from './links';

/** CWBA-836: a grant an administrator asked for the signed-in user, as they see it. */
export interface MyGrant {
  id: string;
  standing: 'requested' | 'approved' | 'declined' | 'ended';
  requestedBy: string;
  requested: number;
  lapses: number | null;
  approved: number | null;
  ended: number | null;
  endedReason: string | null;
  sites: { origin: string; host: string; ascii: string | null }[];
  /** A dashboard the user can't open any more has no path. */
  dashboards: { path: string | null; title: string | null }[];
  maxHours: number;
  expires: number;
  ips: string[];
  endsSoon: boolean;
  lastUsed: number | null;
  lastIp: string | null;
  /** What the server listed, sent back with an approval so a grant changed since can't be approved by mistake. */
  seen: string;
}

/** The person's grants, and how approving signs in again: their password, or a fresh single sign-on sign-in. */
export interface MyGrants {
  grants: MyGrant[];
  signIn?: 'password' | 'sso';
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/embed/mine`;

/** A refusal; for single sign-on, with the address of a fresh sign-in that comes back to this page. */
export class Refused extends Error {
  constructor(message: string, readonly signInAgain: string | null) {
    super(message);
  }
}

async function post(to: string, body?: unknown): Promise<MyGrants> {
  const res = await send('POST', to, body === undefined ? {} : { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) {
    const j = json as { error?: string; signInAgain?: string };
    throw new Refused(j.error ?? String(res.status), typeof j.signInAgain === 'string' && j.signInAgain.startsWith('/') ? j.signInAgain : null);
  }
  return json as MyGrants;
}

/** This page, to come back to after a fresh sign-in. */
const here = () => `${window.location.pathname}${window.location.search}`;

export const myGrantsApi = {
  list: () => getJson<MyGrants>(url),
  /** The password goes in this request's body only, and is checked in it. A single sign-on user sends none. */
  approve: (g: MyGrant, password: string) =>
    post(`${url}/${encodeURIComponent(g.id)}/approve`, password ? { seen: g.seen, password, page: here() } : { seen: g.seen, page: here() }),
  decline: (g: MyGrant) => post(`${url}/${encodeURIComponent(g.id)}/decline`),
  end: (g: MyGrant) => post(`${url}/${encodeURIComponent(g.id)}/end`),
};

const DAY = 24 * 3600 * 1000;
const day = (ms: number) => new Date(ms).toLocaleDateString();

/** A site's origin with its host in bold, and the host's xn-- form when it isn't plain ASCII, so a look-alike shows. */
function Site({ site }: { site: MyGrant['sites'][number] }) {
  let before = '';
  let after = '';
  let host = site.host;
  try {
    const u = new URL(site.origin);
    before = `${u.protocol}//`;
    after = u.port ? `:${u.port}` : '';
  } catch {
    host = site.origin;
  }
  return (
    <li className="font-mono text-xs">
      {before}<strong>{host}</strong>{after}
      {site.ascii && <span className="ml-2 text-ink-soft">({site.ascii})</span>}
    </li>
  );
}

function Card({ grant, sso, onDone }: { grant: MyGrant; sso: boolean; onDone: (g: MyGrants) => void }) {
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [signInAgain, setSignInAgain] = useState<string | null>(null);
  const run = async (work: () => Promise<MyGrants>, done: string) => {
    setBusy(true);
    setError(null);
    setSignInAgain(null);
    try {
      onDone(await work());
      toast(done);
    } catch (e) {
      setError((e as Error).message);
      if (e instanceof Refused) setSignInAgain(e.signInAgain);
    } finally {
      setPassword('');
      setBusy(false);
    }
  };
  const waiting = grant.standing === 'requested';
  const days = Math.max(1, Math.ceil((grant.expires - Date.now()) / DAY));
  const state = {
    requested: t('embedSites.person.waiting', { date: day(grant.lapses ?? grant.requested) }),
    approved: t('embedSites.person.approved', { date: day(grant.approved ?? grant.requested) }),
    declined: t('embedSites.person.declined', { date: day(grant.ended ?? grant.requested) }),
    ended: t('embedSites.person.ended', { date: day(grant.ended ?? grant.requested), reason: grant.endedReason ?? '' }),
  }[grant.standing];
  return (
    <li className="mb-3 rounded border border-line p-3 text-sm" data-testid="my-grant">
      <p className="font-medium">{t('embedSites.person.askedBy', { admin: grant.requestedBy, date: day(grant.requested) })}</p>
      <p data-testid="my-grant-state" className="text-ink-soft">{state}</p>
      {grant.standing === 'approved' && grant.endsSoon && (
        <p className="font-medium" data-testid="my-grant-ends-soon">{t('embedSites.person.endsSoon', { date: day(grant.expires) })}</p>
      )}
      <p className="mt-2">{t('embedSites.person.sites')}</p>
      <ul className="list-disc pl-5">{grant.sites.map((s) => <Site key={s.origin} site={s} />)}</ul>
      <p className="mt-2">{t('embedSites.person.dashboards')}</p>
      <ul className="list-disc pl-5">
        {grant.dashboards.map((d, i) => (
          <li key={d.path ?? `gone-${i}`}>
            {d.path
              ? <a className="text-accent hover:underline" href={dashboardUrl(d.path, '')} target="_blank" rel="noopener noreferrer">{d.title} <span className="text-ink-soft">({d.path})</span></a>
              : <span className="text-danger">{t('embedSites.person.cantOpen')}</span>}
          </li>
        ))}
      </ul>
      {(waiting || grant.standing === 'approved') && (
        <>
          <p className="mt-2">{t('embedSites.person.meaning', { days })}</p>
          <p className="mt-1">{t('embedSites.person.mayChange')}</p>
        </>
      )}
      <p className="mt-2 text-xs text-ink-soft">
        {t('embedSites.person.details', { hours: grant.maxHours, date: day(grant.expires), ips: grant.ips.join(', ') })}
      </p>
      {grant.lastUsed !== null && (
        <p className="text-xs text-ink-soft">{t('embedSites.person.lastUsed', { date: new Date(grant.lastUsed).toLocaleString(), ip: grant.lastIp ?? '' })}</p>
      )}
      {error && <p role="alert" className="mt-2 text-danger">{error}</p>}
      {signInAgain && (
        <p className="mt-1"><a className="font-medium text-accent hover:underline" href={signInAgain}>{t('embedSites.person.signInAgain')}</a></p>
      )}
      {waiting && (
        <form className="mt-2 flex flex-wrap items-end gap-2"
          onSubmit={(e) => { e.preventDefault(); void run(() => myGrantsApi.approve(grant, password), t('embedSites.person.approvedToast')); }}>
          {!sso && (
            <label className="text-sm">{t('embedSites.person.password')}
              <input type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)}
                className="mt-1 block rounded border border-line bg-surface px-2 py-1 text-sm" />
            </label>
          )}
          <Button type="submit" variant="primary" disabled={busy}>{t('embedSites.person.approve')}</Button>
          <Button type="button" disabled={busy}
            onClick={() => void run(() => myGrantsApi.decline(grant), t('embedSites.person.declinedToast'))}>{t('embedSites.person.decline')}</Button>
        </form>
      )}
      {grant.standing === 'approved' && (
        <div className="mt-2">
          <Button disabled={busy} onClick={() => void run(() => myGrantsApi.end(grant), t('embedSites.person.endedToast'))}>{t('embedSites.person.end')}</Button>
        </div>
      )}
    </li>
  );
}

/** "Requests to show your dashboards as you": shown only when an administrator asked the signed-in user for one. */
export function EmbedPersonGrants() {
  const client = useQueryClient();
  const q = useQuery({ queryKey: ['embed-mine'], queryFn: myGrantsApi.list, retry: false });
  const grants = q.data?.grants ?? [];
  const sso = q.data?.signIn === 'sso';
  if (grants.length === 0) return null;
  return (
    <section className="mt-4 border-t border-line pt-3" aria-labelledby="my-grants-title">
      <h3 id="my-grants-title" className="mb-2 font-medium">{t('embedSites.person.title')}</h3>
      <ul>{grants.map((g) => <Card key={g.id} grant={g} sso={sso} onDone={(d) => client.setQueryData(['embed-mine'], d)} />)}</ul>
    </section>
  );
}
