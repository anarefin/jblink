'use client';

import type { ApiRequest, ApiResult } from './types';
import { resolve } from './template';
import { useConsole } from './store';

/** Prefix the proxy strips before forwarding an extra header to the backend. */
export const FORWARD_PREFIX = 'x-fwd-';

/** Resolve {{vars}} in every string part of a request. */
export function resolveRequest(req: ApiRequest, vars: Record<string, string>): ApiRequest {
  return {
    ...req,
    path: resolve(req.path, vars),
    body: req.body === undefined ? undefined : resolve(req.body, vars),
    headers: req.headers
      ? Object.fromEntries(Object.entries(req.headers).map(([k, v]) => [k, resolve(v, vars)]))
      : undefined,
    form: req.form?.map((p) => ({ ...p, value: p.value === undefined ? undefined : resolve(p.value, vars) })),
  };
}

async function buildBody(req: ApiRequest): Promise<BodyInit | undefined> {
  if (req.method === 'GET') return undefined;
  if (req.form) {
    if (req.contentType === 'application/x-www-form-urlencoded') {
      return new URLSearchParams(req.form.map((p) => [p.key, p.value ?? '']));
    }
    const fd = new FormData();
    for (const p of req.form) {
      if (p.type === 'file') {
        if (p.file) fd.append(p.key, p.file);
        else if (p.src) {
          const name = p.src.split('/').pop() ?? 'file';
          const url = p.src.startsWith('/') ? p.src : `/samples/${name}`;
          const blob = await (await fetch(url)).blob();
          fd.append(p.key, new File([blob], name, { type: blob.type || 'text/csv' }));
        }
      } else fd.append(p.key, p.value ?? '');
    }
    return fd;
  }
  return req.body;
}

/**
 * Send a request through the same-origin proxy. Resolves {{vars}} from the store, records the
 * result (activity log, last response, entity registry) and never throws: network failures come
 * back as status 0 with `networkError` set.
 */
export async function send(input: ApiRequest, opts: { record?: boolean } = {}): Promise<ApiResult> {
  const state = useConsole.getState();
  const req = resolveRequest(input, state.vars);
  const headers = new Headers();
  headers.set('x-ui-cred', req.credential);
  if (req.credential === 'apikey' && state.apiKey) headers.set('x-ui-apikey', state.apiKey);
  for (const [k, v] of Object.entries(req.headers ?? {})) headers.set(FORWARD_PREFIX + k.toLowerCase(), v);
  if (req.body !== undefined && !req.form) headers.set('content-type', req.contentType ?? 'application/json');
  if (req.form && req.contentType === 'application/x-www-form-urlencoded')
    headers.set('content-type', 'application/x-www-form-urlencoded');

  const started = performance.now();
  let result: ApiResult;
  try {
    // "/" → "/api/jblink" (a trailing slash would cost a 308 redirect).
    const target = req.path === '/' || req.path === '' ? '/api/jblink' : `/api/jblink${req.path.startsWith('/') ? '' : '/'}${req.path}`;
    const res = await fetch(target, {
      method: req.method,
      headers,
      body: await buildBody(req),
      cache: 'no-store',
    });
    const text = await res.text();
    const h: Record<string, string> = {};
    res.headers.forEach((v, k) => {
      if (k === 'x-ui-www-authenticate') h['www-authenticate'] = v;
      else if (!k.startsWith('x-ui-')) h[k] = v;
    });
    let body: unknown = text;
    try {
      body = text ? JSON.parse(text) : '';
    } catch {
      /* not JSON — keep text */
    }
    const networkError = res.headers.get('x-ui-network-error') ?? undefined;
    result = {
      request: req,
      status: networkError ? 0 : res.status,
      statusText: networkError ? 'Backend unreachable' : res.statusText,
      ok: !networkError && res.ok,
      headers: h,
      body,
      text,
      durationMs: Number(res.headers.get('x-ui-duration') ?? Math.round(performance.now() - started)),
      at: new Date().toISOString(),
      networkError,
    };
  } catch (e) {
    result = {
      request: req,
      status: 0,
      statusText: 'Network error',
      ok: false,
      headers: {},
      body: null,
      text: '',
      durationMs: Math.round(performance.now() - started),
      at: new Date().toISOString(),
      networkError: e instanceof Error ? e.message : String(e),
    };
  }
  if (opts.record !== false) state.record(result);
  return result;
}

/** A copy-pasteable curl for the *direct* backend call (secrets shown as env vars). */
export function toCurl(req: ApiRequest, apiUrl = 'http://localhost:5001'): string {
  const parts = [`curl -i -X ${req.method} '${apiUrl}${req.path}'`];
  const cred: Record<string, string | undefined> = {
    master: `-H "X-Jblink-Key: $JBLINK_MASTER_KEY"`,
    apikey: `-H "X-Jblink-Key: $JBLINK_API_KEY"`,
    invalid: `-H "X-Jblink-Key: mk_<tenant_id>_wrong-secret"`,
    platform: `-H "X-Platform-Key: $JBLINK_PLATFORM_KEY"`,
    metrics: `-H "Authorization: Bearer $JBLINK_METRICS_TOKEN"`,
    none: undefined,
  };
  if (cred[req.credential]) parts.push(cred[req.credential]!);
  for (const [k, v] of Object.entries(req.headers ?? {})) parts.push(`-H '${k}: ${v}'`);
  if (req.form) {
    if (req.contentType === 'application/x-www-form-urlencoded')
      req.form.forEach((p) => parts.push(`--data-urlencode '${p.key}=${p.value ?? ''}'`));
    else
      req.form.forEach((p) =>
        parts.push(p.type === 'file' ? `-F '${p.key}=@${p.src?.split('/').pop() ?? p.file?.name}'` : `-F '${p.key}=${p.value ?? ''}'`),
      );
  } else if (req.body !== undefined && req.method !== 'GET') {
    parts.push(`-H 'Content-Type: ${req.contentType ?? 'application/json'}'`);
    parts.push(`--data '${req.body.replace(/'/g, `'\\''`)}'`);
  }
  return parts.join(' \\\n  ');
}

/** How to build the env vars used in copied curl commands. */
export const CURL_ENV_HELP = `# Local docker-compose defaults
export JBLINK_PLATFORM_KEY=ledger_platform_dev_key
TENANT=$(curl -s -H "X-Platform-Key: $JBLINK_PLATFORM_KEY" 'http://localhost:5001/admin/tenants?limit=100' \\
  | jq -r '.[] | select(.name=="default") | .tenant_id')
export JBLINK_MASTER_KEY="mk_\${TENANT}_ledger_default_tenant_dev_key"
export JBLINK_METRICS_TOKEN=ledger_metrics_dev_token`;
