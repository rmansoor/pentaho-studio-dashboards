import { useQuery } from '@tanstack/react-query';
import { getJson, pluginApi } from '@studio/common/lib/api';

/**
 * What the dashboard does with an embed widget's web address.
 * - `internal`: a page on this Pentaho server; framed as is (it needs the user's session and full script access).
 * - `sandboxed`: another site; framed with a sandbox, no referrer and no device permissions.
 * - `blocked`: refused, with the reason shown in the widget.
 */
export type EmbedDecision =
  | { kind: 'internal'; src: string }
  | { kind: 'sandboxed'; src: string; sandbox: string }
  | { kind: 'blocked'; reason: string };

/** Scripts and forms run in the site's own origin; it can't reach this page, navigate it, or use devices. */
export const EMBED_SANDBOX = 'allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox';

/**
 * Host patterns from the plugin's settings.xml: `example.com` matches that host only, `*.example.com`
 * matches its subdomains (not example.com itself). Ports are ignored; matching is case-insensitive.
 */
export function hostAllowed(host: string, patterns: string[]): boolean {
  const h = host.toLowerCase();
  return patterns.some((raw) => {
    const p = raw.trim().toLowerCase();
    if (!p) return false;
    if (p.startsWith('*.')) return h.endsWith(p.slice(1)) && h.length > p.length - 1;
    return h === p;
  });
}

/**
 * Decides how to frame a web address.
 * @param allowedHosts the server's list; empty means any https site may be embedded (sandboxed)
 * @param origin this page's origin
 */
export function embedDecision(url: string, allowedHosts: string[], origin: string): EmbedDecision {
  let u: URL;
  try {
    u = new URL(url.trim());
  } catch {
    return { kind: 'blocked', reason: 'This is not a valid web address.' };
  }
  if (u.protocol !== 'https:' && u.protocol !== 'http:') return { kind: 'blocked', reason: 'Only http and https addresses can be embedded.' };
  if (u.username || u.password) return { kind: 'blocked', reason: 'Addresses with a user name or password can’t be embedded.' };
  if (u.origin === origin) return { kind: 'internal', src: u.href };
  const listed = allowedHosts.some((p) => p.trim());
  if (listed && !hostAllowed(u.hostname, allowedHosts))
    return { kind: 'blocked', reason: `${u.hostname} isn’t on this server’s list of sites that dashboards may embed. An administrator can add it in studio-dashboards/settings.xml.` };
  if (u.protocol === 'http:' && !(listed && hostAllowed(u.hostname, allowedHosts)))
    return { kind: 'blocked', reason: 'Plain http sites can’t be embedded unless an administrator lists them. Use an https address.' };
  return { kind: 'sandboxed', src: u.href, sandbox: EMBED_SANDBOX };
}

/**
 * The server's embed host list; undefined while it loads, so an external page is never framed before the list
 * is known. A server that doesn't report one (or fails) yields an empty list.
 */
export function useEmbedHosts(): string[] | undefined {
  const q = useQuery({
    queryKey: ['dashboards-system-status'],
    queryFn: () => getJson<{ embedAllowedHosts?: string[] }>(`${pluginApi('dashboard')}/system/status`),
    staleTime: 10 * 60_000,
    retry: false,
  });
  if (q.isPending) return undefined;
  return q.data?.embedAllowedHosts ?? [];
}
