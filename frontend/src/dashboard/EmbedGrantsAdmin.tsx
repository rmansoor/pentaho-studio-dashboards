/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { CONTEXT, getJson, send } from '@studio/common/lib/api';
import { Button, toast } from '@studio/common/components/ui';
import { dashboardTexts as t } from '../i18n/dashboard';

/** CWBA-819: embed grants for service identities, as an administrator sees them. Never a key, only its id. */
export interface GrantKey {
  id: string;
  created: number;
  expires: number;
  retireAt: number | null;
  live: boolean;
  lastUsed: number | null;
  lastIp: string | null;
}

/** CWBA-836: where a grant for a named person stands. */
export interface PersonStanding {
  standing: 'requested' | 'approved' | 'declined' | 'ended' | 'lapsed';
  requested: number;
  /** When a waiting request lapses; null unless it waits. */
  lapses: number | null;
  approved: number | null;
  ended: number | null;
  endedReason: string | null;
  /** Approved, and ending within 10 days. */
  endsSoon?: boolean;
}

export interface Grant {
  id: string;
  /** 'person' (CWBA-836): for a named person, who approves it; 'service' (CWBA-819): for a service identity. */
  kind: 'service' | 'person';
  person?: PersonStanding;
  identity: string;
  /** Why the identity can't be used now (not a service identity any more, or privileged); null when it can. */
  identityProblem: string | null;
  dashboards: { fileId: string; path: string; exists: boolean }[];
  origins: string[];
  maxHours: number;
  expires: number;
  expired: boolean;
  ips: string[];
  createdBy: string;
  keys: GrantKey[];
}

export interface Grants {
  broken: boolean;
  pepperMissing: boolean;
  server: string[];
  maxHours: number;
  grants: Grant[];
}

export interface GrantInput {
  kind?: 'person';
  identity: string;
  dashboards: string[];
  origins: string[];
  maxHours: number;
  days: number;
  ips: string[];
}

const url = `${CONTEXT}/plugin/studio-dashboards/api/embed/grants`;

async function call<T>(method: 'POST' | 'PUT' | 'DELETE', to: string, body?: unknown): Promise<T> {
  const res = await send(method, to, body === undefined ? {} : { body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' } });
  const json = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error((json as { error?: string }).error ?? String(res.status));
  return json as T;
}

export const embedGrantsApi = {
  list: () => getJson<Grants>(url),
  create: (g: GrantInput) => call<Grants>('POST', url, g),
  change: (id: string, g: GrantInput) => call<Grants>('PUT', `${url}/${encodeURIComponent(id)}`, g),
  remove: (id: string) => call<Grants>('DELETE', `${url}/${encodeURIComponent(id)}`),
  newKey: (id: string, days: number, replaces?: string, overlapDays?: number) =>
    call<{ key: string; keyId: string }>('POST', `${url}/${encodeURIComponent(id)}/keys`, replaces ? { days, replaces, overlapDays } : { days }),
  revokeKey: (id: string, keyId: string) => call<Grants>('DELETE', `${url}/${encodeURIComponent(id)}/keys/${encodeURIComponent(keyId)}`),
};

const day = (ms: number | null) => (ms ? new Date(ms).toLocaleDateString() : '—');
const DAY = 24 * 3600 * 1000;
/** A request nobody answers lapses after this many days (the server's EmbedGrants.REQUEST_DAYS). */
const REQUEST_DAYS = 14;
/** Whole days a grant has left, so a change that keeps them ends no later than approved. */
const daysLeft = (expires: number) => Math.max(1, Math.floor((expires - Date.now()) / DAY));
const lines = (s: string) => s.split(/[\n,]/).map((x) => x.trim()).filter(Boolean);

/** The form that makes or changes a grant. */
function GrantForm({ data, initial, person, path, onSave, onCancel }: {
  data: Grants; initial?: Grant; person: boolean; path: string | null; onSave: (g: GrantInput) => Promise<void>; onCancel: () => void;
}) {
  const [identity, setIdentity] = useState(initial?.identity ?? '');
  const [dashboards, setDashboards] = useState(initial ? initial.dashboards.map((d) => d.path).join('\n') : path ?? '');
  const [origins, setOrigins] = useState<string[]>(initial?.origins ?? []);
  const [maxHours, setMaxHours] = useState(initial?.maxHours ?? Math.min(4, data.maxHours));
  // a person grant changed keeps its end, so a change that adds nothing keeps the person's approval
  const [days, setDays] = useState(person && initial ? daysLeft(initial.expires) : 90);
  const [ips, setIps] = useState(initial?.ips.join('\n') ?? '');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const submit = async () => {
    setBusy(true);
    setError(null);
    try {
      const g = { identity: identity.trim(), dashboards: lines(dashboards), origins, maxHours, days, ips: lines(ips) };
      await onSave(person ? { kind: 'person', ...g } : g);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };
  const field = 'mt-1 w-full rounded border border-line bg-surface px-2 py-1 text-sm';
  return (
    <form className="mb-3 rounded border border-line p-3"
      aria-label={initial ? t('embedGrants.changeTitle') : t(person ? 'embedGrants.person.newTitle' : 'embedGrants.newTitle')}
      onSubmit={(e) => { e.preventDefault(); void submit(); }}>
      <label className="mb-2 block text-sm">{t(person ? 'embedGrants.person.identity' : 'embedGrants.identity')}
        <input className={field} value={identity} onChange={(e) => setIdentity(e.target.value)} required maxLength={255} />
        <span className="text-xs text-ink-soft">{t(person ? 'embedGrants.person.identityHint' : 'embedGrants.identityHint')}</span>
      </label>
      <label className="mb-2 block text-sm">{t('embedGrants.dashboards')}
        <textarea className={`${field} font-mono`} rows={3} value={dashboards} onChange={(e) => setDashboards(e.target.value)} required />
      </label>
      <fieldset className="mb-2 text-sm">
        <legend>{t('embedGrants.sites')}</legend>
        {data.server.map((o) => (
          <label key={o} className="flex items-center gap-1.5">
            <input type="checkbox" checked={origins.includes(o)}
              onChange={(e) => setOrigins(e.target.checked ? [...origins, o] : origins.filter((x) => x !== o))} />
            <span className="font-mono text-xs">{o}</span>
          </label>
        ))}
      </fieldset>
      <div className="mb-2 flex gap-3">
        <label className="text-sm">{t('embedGrants.maxHours')}
          <input className={field} type="number" min={1} max={data.maxHours} value={maxHours} onChange={(e) => setMaxHours(Number(e.target.value))} />
        </label>
        <label className="text-sm">{t('embedGrants.days')}
          <input className={field} type="number" min={1} max={365} value={days} onChange={(e) => setDays(Number(e.target.value))} />
        </label>
      </div>
      <label className="mb-2 block text-sm">{t(person ? 'embedGrants.person.ips' : 'embedGrants.ips')}
        <textarea className={`${field} font-mono`} rows={2} value={ips} onChange={(e) => setIps(e.target.value)} placeholder="203.0.113.0/24"
          required={person} />
        <span className="text-xs text-ink-soft">{t(person ? 'embedGrants.person.ipsHint' : 'embedGrants.ipsHint')}</span>
      </label>
      <p className="mb-2 text-xs text-ink-soft">{t(person ? 'embedGrants.person.sameForEveryone' : 'embedGrants.sameForEveryone')}</p>
      <div className="flex gap-2">
        <Button type="submit" variant="primary" disabled={busy || origins.length === 0}>
          {t(person && !initial ? 'embedGrants.person.send' : 'embedGrants.save')}
        </Button>
        <Button type="button" variant="ghost" onClick={onCancel}>{t('embedGrants.cancel')}</Button>
      </div>
      {error && <p role="alert" className="mt-2 text-sm text-danger">{error}</p>}
    </form>
  );
}

/** The form state for a new person grant (a grant id is never this). */
const PERSON = 'person';
/** Keys belong to a service grant, or to a person grant the person approved. */
const usable = (g: Grant) => g.kind !== 'person' || g.person?.standing === 'approved';
/** Declined, ended and lapsed person grants stay as they are: a new request is needed. */
const changeable = (g: Grant) => g.kind !== 'person' || g.person?.standing === 'requested' || g.person?.standing === 'approved';

/** Where a person grant stands, as the administrator sees it (CWBA-836). */
function PersonState({ grant }: { grant: Grant }) {
  const p = grant.person!;
  const text = {
    requested: t('embedGrants.person.waiting', { person: grant.identity, date: day(p.lapses) }),
    approved: t('embedGrants.person.approved', { date: day(p.approved) }),
    declined: t('embedGrants.person.declined', { date: day(p.ended) }),
    ended: t('embedGrants.person.ended', { date: day(p.ended), reason: p.endedReason ?? '' }),
    lapsed: t('embedGrants.person.lapsed', { date: day(p.requested + REQUEST_DAYS * DAY) }),
  }[p.standing];
  return (
    <>
      <p data-testid="person-state" className={p.standing === 'approved' ? 'font-medium' : 'font-medium text-ink-soft'}>{text}</p>
      {p.standing === 'approved' && p.endsSoon && (
        <p data-testid="person-ends-soon" className="font-medium">{t('embedGrants.person.endsSoon', { person: grant.identity, date: day(grant.expires) })}</p>
      )}
    </>
  );
}

/** A key just made: shown once, with a copy button. */
function ShownKey({ value, onDone }: { value: string; onDone: () => void }) {
  return (
    <div role="status" className="mb-3 rounded border border-warning p-3 text-sm" data-testid="new-key">
      <p className="mb-1 font-medium">{t('embedGrants.keyOnce')}</p>
      <input readOnly aria-label={t('embedGrants.key')} className="w-full rounded border border-line px-2 py-1 font-mono text-xs" value={value}
        onFocus={(e) => e.currentTarget.select()} />
      <div className="mt-2 flex gap-2">
        <Button size="sm" onClick={() => { void navigator.clipboard?.writeText(value); toast(t('embedGrants.copied')); }}>{t('embedGrants.copy')}</Button>
        <Button size="sm" variant="ghost" onClick={onDone}>{t('embedGrants.done')}</Button>
      </div>
    </div>
  );
}

/**
 * For administrators: service identities that host sites may show dashboards as, with API keys for the sites'
 * servers (CWBA-819). `path` is the dashboard open now, offered for a new grant.
 */
export function EmbedGrantsAdmin({ path }: { path: string | null }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['embed-grants'], queryFn: embedGrantsApi.list, retry: false });
  const [editing, setEditing] = useState<string | null>(null);
  const [shown, setShown] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (q.isLoading) return <p className="text-sm text-ink-soft">{t('embedGrants.loading')}</p>;
  if (q.error || !q.data) return <p role="alert" className="text-sm text-danger">{t('embedGrants.loadFailed')}</p>;
  const data = q.data;
  const update = (next: Grants) => qc.setQueryData(['embed-grants'], next);
  const act = async (f: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await f();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };
  const newKey = (g: Grant, replaces?: GrantKey) => act(async () => {
    let overlap = 0;
    if (replaces) {
      const answer = window.prompt(t('embedGrants.overlapAsk'), '1');
      if (answer === null) return;
      overlap = Number(answer);
    }
    const k = await embedGrantsApi.newKey(g.id, 90, replaces?.id, overlap);
    setShown(k.key);
    await qc.invalidateQueries({ queryKey: ['embed-grants'] });
  });

  return (
    <section aria-labelledby="embed-grants-title" className="mt-4 border-t border-line pt-3" data-testid="embed-grants-admin">
      <h3 id="embed-grants-title" className="mb-1 text-sm font-semibold text-ink">{t('embedGrants.title')}</h3>
      <p className="mb-2 text-sm text-ink-soft">{t('embedGrants.hint')}</p>
      {data.broken && <p role="alert" className="mb-2 text-sm text-danger">{t('embedGrants.broken')}</p>}
      {data.pepperMissing && <p role="alert" className="mb-2 text-sm text-danger">{t('embedGrants.pepperMissing')}</p>}
      {shown && <ShownKey value={shown} onDone={() => setShown(null)} />}
      {(editing === '' || editing === PERSON) && (
        <GrantForm data={data} path={path} person={editing === PERSON} onCancel={() => setEditing(null)}
          onSave={async (g) => {
            update(await embedGrantsApi.create(g));
            setEditing(null);
            toast(g.kind === 'person' ? t('embedGrants.person.sent', { person: g.identity }) : t('embedGrants.saved'));
          }} />
      )}
      <ul className="mb-3 space-y-3">
        {data.grants.map((g) => (
          <li key={g.id} className="rounded border border-line p-2 text-xs" data-testid={`grant-${g.id}`}>
            {editing === g.id ? (
              <GrantForm data={data} initial={g} person={g.kind === 'person'} path={path} onCancel={() => setEditing(null)}
                onSave={async (x) => { update(await embedGrantsApi.change(g.id, x)); setEditing(null); toast(t('embedGrants.saved')); }} />
            ) : (
              <>
                <p className="font-medium">{g.kind === 'person' ? t('embedGrants.person.for', { person: g.identity }) : g.identity}
                  {g.identityProblem && <span className="ml-2 text-danger">{t('embedGrants.identityProblem')}</span>}
                  {g.expired && <span className="ml-2 text-danger">{t('embedGrants.expired')}</span>}
                </p>
                {g.person && <PersonState grant={g} />}
                <p className="font-mono">{g.dashboards.map((d) => d.path + (d.exists ? '' : ` ${t('embedGrants.deleted')}`)).join(', ')}</p>
                <p className="font-mono">{g.origins.join(', ')}</p>
                <p>{t('embedGrants.summary', { hours: g.maxHours, until: day(g.expires) })}</p>
                <p>{g.ips.length > 0 ? <span className="font-mono">{g.ips.join(', ')}</span>
                  : <span className="font-medium text-danger" data-testid="no-ip-limit">{t('embedGrants.noIpLimit')}</span>}</p>
                {usable(g) && <table className="mt-1 w-full text-left">
                  <thead><tr><th className="font-medium">{t('embedGrants.key')}</th><th className="font-medium">{t('embedGrants.until')}</th>
                    <th className="font-medium">{t('embedGrants.lastUsed')}</th><th /></tr></thead>
                  <tbody>
                    {g.keys.map((k) => (
                      <tr key={k.id} className={k.live ? '' : 'text-ink-soft line-through'}>
                        <td className="font-mono">hxe_{k.id}_…</td>
                        <td>{day(k.retireAt && k.retireAt < k.expires ? k.retireAt : k.expires)}</td>
                        <td>{k.lastUsed ? `${day(k.lastUsed)} ${k.lastIp ?? ''}` : t('embedGrants.never')}</td>
                        <td className="whitespace-nowrap">
                          {k.live && <Button size="sm" variant="ghost" disabled={busy} onClick={() => void newKey(g, k)}>{t('embedGrants.replace')}</Button>}
                          <Button size="sm" variant="ghost" disabled={busy}
                            onClick={() => window.confirm(t('embedGrants.revokeAsk')) && void act(async () => update(await embedGrantsApi.revokeKey(g.id, k.id)))}>
                            {t('embedGrants.revoke')}
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>}
                <div className="mt-2 flex flex-wrap gap-2">
                  {usable(g) && <Button size="sm" disabled={busy} onClick={() => void newKey(g)}>{t('embedGrants.newKey')}</Button>}
                  {changeable(g) && <Button size="sm" variant="ghost" onClick={() => setEditing(g.id)}>{t('embedGrants.change')}</Button>}
                  <Button size="sm" variant="ghost" disabled={busy}
                    onClick={() => window.confirm(t('embedGrants.deleteAsk')) && void act(async () => update(await embedGrantsApi.remove(g.id)))}>
                    {t('embedGrants.delete')}
                  </Button>
                </div>
              </>
            )}
          </li>
        ))}
      </ul>
      {editing === null && !data.broken && (
        <div className="flex flex-wrap gap-2">
          <Button onClick={() => setEditing('')}>{t('embedGrants.add')}</Button>
          <Button onClick={() => setEditing(PERSON)}>{t('embedGrants.person.add')}</Button>
        </div>
      )}
      {error && <p role="alert" className="mt-2 text-sm text-danger">{error}</p>}
    </section>
  );
}
