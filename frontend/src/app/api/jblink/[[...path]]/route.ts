import type { NextRequest } from 'next/server';
import { backend, rejectUntrusted } from '@/lib/server/backend';
import { CertsMissingError, mtlsFetch } from '@/lib/server/mtls';

/**
 * Same-origin proxy to the Jblink backend (which has CORS disabled and only accepts mTLS callers).
 *
 *   browser ── /api/jblink/<path>  (x-ui-cred: console|metrics|none)
 *           └─► Envoy (JBLINK_API_URL)/<path> over mTLS with the console's client certificate
 *               (spiffe://jblink.local/console); Envoy forwards the verified identity to the ledger.
 *
 *   console  the console certificate (roles admin, poster, reader, ops_recon)
 *   metrics  the console certificate plus Authorization: Bearer <JBLINK_METRICS_TOKEN>
 *   none     no client certificate at all (shows what an unknown caller gets)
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

async function handle(req: NextRequest, ctx: { params: Promise<{ path?: string[] }> }) {
  const refused = rejectUntrusted(req.headers);
  if (refused) return uiError(403, refused, false);
  const cred = req.headers.get('x-ui-cred')!;
  const { path = [] } = await ctx.params;
  const target = `/${path.map(encodeURIComponent).join('/')}${req.nextUrl.search}`;

  const headers = new Headers();
  const ct = req.headers.get('content-type');
  if (ct) headers.set('content-type', ct);
  req.headers.forEach((v, k) => {
    if (k.startsWith('x-fwd-')) headers.set(k.slice(6), v);
  });
  const reqId = req.headers.get('x-request-id');
  if (reqId) headers.set('x-request-id', reqId);
  // Identity comes only from the TLS certificate; never let a caller-supplied header pose as Envoy's.
  headers.delete('x-forwarded-client-cert');
  if (cred === 'metrics') headers.set('authorization', `Bearer ${backend.metricsToken}`);

  const body = ['GET', 'HEAD'].includes(req.method) ? undefined : new Uint8Array(await req.arrayBuffer());
  const started = Date.now();
  let res: Response;
  try {
    res = await mtlsFetch(target, {
      method: req.method,
      headers,
      body: body && body.byteLength ? body : undefined,
      identity: cred === 'none' ? 'anonymous' : 'console',
    });
  } catch (e) {
    if (e instanceof CertsMissingError) return uiError(502, e.message);
    const code = (e as NodeJS.ErrnoException).code;
    if (cred === 'none' && code !== 'ECONNREFUSED' && code !== 'ENOTFOUND' && code !== 'EAI_AGAIN')
      return uiError(
        502,
        `Envoy refused the connection without a client certificate (${(e as Error).message}). That is the expected answer for a caller that cannot prove who it is.`,
      );
    return uiError(502, `Cannot reach the Jblink backend through Envoy at ${backend.url}: ${(e as Error).message}`);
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

function uiError(status: number, raw: string, network = true) {
  // TLS errors carry newlines, which are not allowed in a header value.
  const message = raw.replace(/\s+/g, ' ').trim();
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
