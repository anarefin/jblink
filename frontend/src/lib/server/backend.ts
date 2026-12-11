import 'server-only';

/**
 * Server-side backend config. Secrets live only here (env vars) and are attached by the proxy;
 * the browser only ever names a credential profile.
 */
export const backend = {
  url: (process.env.JBLINK_API_URL ?? 'http://localhost:5001').replace(/\/$/, ''),
  /** Where a developer would call the backend directly (shown in copy-as-curl). */
  publicUrl: (process.env.JBLINK_PUBLIC_API_URL ?? 'http://localhost:5001').replace(/\/$/, ''),
  platformKey: process.env.JBLINK_PLATFORM_KEY ?? 'ledger_platform_dev_key',
  defaultSecret: process.env.JBLINK_DEFAULT_SECRET ?? 'ledger_default_tenant_dev_key',
  metricsToken: process.env.JBLINK_METRICS_TOKEN ?? 'ledger_metrics_dev_token',
  defaultTenantName: process.env.JBLINK_DEFAULT_TENANT_NAME ?? 'default',
  /** Host names (without port) the console may be reached on — blocks DNS-rebinding. */
  allowedHosts: (process.env.JBLINK_UI_ALLOWED_HOSTS ?? 'localhost,127.0.0.1,[::1]')
    .split(',')
    .map((h) => h.trim().toLowerCase())
    .filter(Boolean),
};

const CREDENTIALS = new Set(['master', 'apikey', 'invalid', 'platform', 'metrics', 'none']);

/**
 * The proxy attaches privileged keys, so only the console's own pages may use it:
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

let cachedTenant: { id: string; name: string; at: number } | undefined;

/** Finds the default tenant (same lookup as the Postman collection's bootstrap). Cached 60 s. */
export async function defaultTenant(force = false): Promise<{ id: string; name: string }> {
  if (!force && cachedTenant && Date.now() - cachedTenant.at < 60_000) return cachedTenant;
  const res = await fetch(`${backend.url}/admin/tenants?limit=100`, {
    headers: { 'X-Platform-Key': backend.platformKey },
    cache: 'no-store',
    signal: AbortSignal.timeout(5000),
  });
  if (!res.ok) throw new Error(`GET /admin/tenants returned ${res.status} (is JBLINK_PLATFORM_KEY right?)`);
  const tenants = (await res.json()) as { tenant_id: string; name: string }[];
  const t = tenants.find((x) => x.name === backend.defaultTenantName);
  if (!t)
    throw new Error(
      `No tenant named "${backend.defaultTenantName}". The backend creates it on first start when JBLINK_SERVER_SECRET_KEY is set.`,
    );
  cachedTenant = { id: t.tenant_id, name: t.name, at: Date.now() };
  return cachedTenant;
}

export function masterKey(tenantId: string, secret = backend.defaultSecret): string {
  return `mk_${tenantId}_${secret}`;
}
