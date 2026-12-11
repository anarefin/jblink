import type { NextRequest } from 'next/server';
import { backend, defaultTenant, masterKey, rejectUntrusted } from '@/lib/server/backend';

/**
 * Same-origin proxy to the Jblink backend (which has CORS disabled).
 *
 *   browser ── /api/jblink/<path>  (x-ui-cred: master|apikey|invalid|platform|metrics|none)
 *           └─► JBLINK_API_URL/<path> with the real credential header attached
 *
 * Extra headers to forward are sent as `x-fwd-<name>`. The body is forwarded byte-for-byte so
 * malformed JSON, multipart uploads and urlencoded forms all reach the backend unchanged.
 */

const HOP_BY_HOP = new Set([
  'connection',
  'keep-alive',
  'transfer-encoding',
  'content-encoding',
  'content-length',
  'upgrade',
]);

async function credentialHeaders(cred: string, apiKey: string | null): Promise<Record<string, string>> {
  switch (cred) {
    case 'master':
      return { 'X-Jblink-Key': masterKey((await defaultTenant()).id) };
    case 'invalid':
      return { 'X-Jblink-Key': masterKey((await defaultTenant()).id, 'wrong-secret') };
    case 'apikey':
      return apiKey ? { 'X-Jblink-Key': apiKey } : {};
    case 'platform':
      return { 'X-Platform-Key': backend.platformKey };
    case 'metrics':
      return { Authorization: `Bearer ${backend.metricsToken}` };
    default:
      return {};
  }
}

async function handle(req: NextRequest, ctx: { params: Promise<{ path?: string[] }> }) {
  const refused = rejectUntrusted(req.headers);
  if (refused) return uiError(403, refused, false);
  const { path = [] } = await ctx.params;
  const target = `${backend.url}/${path.map(encodeURIComponent).join('/')}${req.nextUrl.search}`;

  const headers = new Headers();
  const ct = req.headers.get('content-type');
  if (ct) headers.set('content-type', ct);
  req.headers.forEach((v, k) => {
    if (k.startsWith('x-fwd-')) headers.set(k.slice(6), v);
  });
  const reqId = req.headers.get('x-request-id');
  if (reqId) headers.set('x-request-id', reqId);

  try {
    for (const [k, v] of Object.entries(
      await credentialHeaders(req.headers.get('x-ui-cred')!, req.headers.get('x-ui-apikey')),
    ))
      headers.set(k, v);
  } catch (e) {
    return uiError(502, `Could not resolve the tenant master key: ${(e as Error).message}`);
  }

  const body = ['GET', 'HEAD'].includes(req.method) ? undefined : await req.arrayBuffer();
  const started = Date.now();
  let res: Response;
  try {
    res = await fetch(target, {
      method: req.method,
      headers,
      body: body && body.byteLength ? body : undefined,
      cache: 'no-store',
      redirect: 'manual',
      signal: AbortSignal.timeout(60_000),
    });
  } catch (e) {
    return uiError(502, `Cannot reach the Jblink backend at ${backend.url}: ${(e as Error).message}`);
  }
  const out = new Headers();
  res.headers.forEach((v, k) => {
    if (HOP_BY_HOP.has(k)) return;
    // A WWW-Authenticate header could make the browser pop a login dialog; rename it.
    out.set(k === 'www-authenticate' ? 'x-ui-www-authenticate' : k, v);
  });
  out.set('x-ui-duration', String(Date.now() - started));
  out.set('cache-control', 'no-store');
  // 204/205/304 must not carry a body, or the Response constructor throws.
  const nullBody = [204, 205, 304].includes(res.status);
  return new Response(nullBody ? null : await res.arrayBuffer(), { status: res.status, statusText: res.statusText, headers: out });
}

function uiError(status: number, message: string, network = true) {
  return Response.json(
    { error: message, error_detail: { code: network ? 'UI_PROXY_ERROR' : 'UI_PROXY_FORBIDDEN', message, details: null } },
    { status, headers: network ? { 'x-ui-network-error': message } : {} },
  );
}

export const GET = handle;
export const POST = handle;
export const PUT = handle;
export const PATCH = handle;
export const DELETE = handle;
