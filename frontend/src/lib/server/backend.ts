import 'server-only';
import { apiUrl } from './mtls';

/**
 * Server-side backend config. The console's client certificate and the metrics token live only
 * here (files and env vars) and are used by the proxy; the browser only ever names a credential
 * profile.
 */
export const backend = {
  url: apiUrl,
  /** Where a developer would call the backend directly (shown in copy-as-curl). */
  publicUrl: (process.env.JBLINK_PUBLIC_API_URL ?? 'https://localhost:8443').replace(/\/$/, ''),
  metricsToken: process.env.JBLINK_METRICS_TOKEN ?? 'ledger_metrics_dev_token',
  /** Host names (without port) the console may be reached on — blocks DNS-rebinding. */
  allowedHosts: (process.env.JBLINK_UI_ALLOWED_HOSTS ?? 'localhost,127.0.0.1,[::1]')
    .split(',')
    .map((h) => h.trim().toLowerCase())
    .filter(Boolean),
};

const CREDENTIALS = new Set(['console', 'metrics', 'none']);

/**
 * The proxy presents the console's certificate, so only the console's own pages may use it:
 *  - the x-ui-cred header is mandatory (a custom header forces a CORS preflight, which this app
 *    never answers, so other websites cannot send it);
 *  - browsers' Sec-Fetch-Site must be same-origin when present;
 *  - the Host must be on the allowlist (defeats DNS rebinding).
 * Returns an error message, or undefined when the request is allowed.
 */
export function rejectUntrusted(headers: Headers): string | undefined {
  const cred = headers.get('x-ui-cred');
  if (!cred || !CREDENTIALS.has(cred)) return 'Missing or unknown x-ui-cred header — this proxy only serves the test console UI.';
  const site = headers.get('sec-fetch-site');
  if (site && site !== 'same-origin' && site !== 'none') return `Cross-site request refused (Sec-Fetch-Site: ${site}).`;
  const host = (headers.get('host') ?? '').toLowerCase().replace(/:\d+$/, '');
  if (backend.allowedHosts.length && !backend.allowedHosts.includes('*') && !backend.allowedHosts.includes(host))
    return `Host "${host}" is not allowed. Set JBLINK_UI_ALLOWED_HOSTS to permit it.`;
  return undefined;
}
