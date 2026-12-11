import 'server-only';

import { readFileSync, statSync } from 'node:fs';
import * as http from 'node:http';
import * as https from 'node:https';
import path from 'node:path';

/**
 * Calls the ledger through Envoy with mutual TLS (mTLS).
 *
 * The ledger only accepts callers that prove who they are with a client certificate. Envoy checks
 * that certificate against the dev CA and tells the ledger the caller's SPIFFE ID. This helper
 * presents the console's own certificate (spiffe://jblink.local/console), so a browser user never
 * has to import a certificate or paste a key.
 *
 * Uses node:https directly (Node's global fetch cannot present a client certificate without an
 * extra dependency) and returns a standard web Response.
 *
 *   JBLINK_API_URL      default https://localhost:8443        (compose: https://envoy:8443)
 *   JBLINK_CLIENT_CERT  default ../dev-certs/console.pem      (compose: /certs/console.pem)
 *   JBLINK_CLIENT_KEY   default ../dev-certs/console-key.pem  (compose: /certs/console-key.pem)
 *   JBLINK_CA_CERT      default ../dev-certs/ca.pem           (compose: /certs/ca.pem)
 *
 * Relative paths resolve against the frontend/ folder (process.cwd()); the defaults point at the
 * repo root's dev-certs/ folder, which scripts/dev-certs.sh creates.
 */

export const apiUrl = (process.env.JBLINK_API_URL ?? 'https://localhost:8443').replace(/\/$/, '');

function certPath(envName: string, fallback: string): string {
  const v = process.env[envName]?.trim();
  // Runtime paths outside the bundle: tell Turbopack not to trace them into the build output.
  return v
    ? path.resolve(/*turbopackIgnore: true*/ process.cwd(), v)
    : path.resolve(/*turbopackIgnore: true*/ process.cwd(), '..', 'dev-certs', fallback);
}

export const certFiles = {
  cert: certPath('JBLINK_CLIENT_CERT', 'console.pem'),
  key: certPath('JBLINK_CLIENT_KEY', 'console-key.pem'),
  ca: certPath('JBLINK_CA_CERT', 'ca.pem'),
};

/** Thrown when the certificate files are not there; the message tells the user how to fix it. */
export class CertsMissingError extends Error {}

/** Who the proxy is on the TLS connection: the console certificate, or no certificate at all. */
export type TlsIdentity = 'console' | 'anonymous';

let cached: { stamp: string; agents: Record<TlsIdentity, https.Agent> } | undefined;

function stampOf(): string {
  const missing: string[] = [];
  const parts: string[] = [];
  for (const [name, file] of Object.entries(certFiles)) {
    try {
      parts.push(`${file}:${statSync(file).mtimeMs}`);
    } catch {
      missing.push(`${name} (${file})`);
    }
  }
  if (missing.length)
    throw new CertsMissingError(
      `The console's mTLS certificate files are missing: ${missing.join(', ')}. ` +
        'Run scripts/dev-certs.sh from the repo root to create them (or set JBLINK_CLIENT_CERT, JBLINK_CLIENT_KEY and JBLINK_CA_CERT), then retry.',
    );
  return parts.join('|');
}

/** One keep-alive agent per identity; rebuilt when a certificate file changes on disk. */
function agentFor(identity: TlsIdentity): https.Agent {
  const stamp = stampOf();
  if (!cached || cached.stamp !== stamp) {
    cached?.agents.console.destroy();
    cached?.agents.anonymous.destroy();
    const ca = readFileSync(certFiles.ca);
    const common = { keepAlive: true, maxSockets: 32, ca, rejectUnauthorized: true };
    cached = {
      stamp,
      agents: {
        console: new https.Agent({ ...common, cert: readFileSync(certFiles.cert), key: readFileSync(certFiles.key) }),
        anonymous: new https.Agent(common),
      },
    };
  }
  return cached.agents[identity];
}

export interface MtlsInit {
  method?: string;
  headers?: Headers | Record<string, string>;
  body?: Uint8Array;
  /** Whole-request timeout in ms (default 60 s). */
  timeoutMs?: number;
  /** 'anonymous' connects without a client certificate (to show what a stranger gets). */
  identity?: TlsIdentity;
}

/**
 * Sends one request to `${JBLINK_API_URL}${pathAndQuery}`. Throws CertsMissingError when the
 * certificate files are missing and a plain Error when the connection fails.
 */
export function mtlsFetch(pathAndQuery: string, init: MtlsInit = {}): Promise<Response> {
  const url = new URL(`${apiUrl}${pathAndQuery.startsWith('/') ? '' : '/'}${pathAndQuery}`);
  const secure = url.protocol === 'https:';
  const agent = secure ? agentFor(init.identity ?? 'console') : undefined;

  const headers: Record<string, string> = {};
  if (init.headers instanceof Headers) init.headers.forEach((v, k) => (headers[k] = v));
  else Object.assign(headers, init.headers ?? {});
  if (init.body) headers['content-length'] = String(init.body.byteLength);

  const options: https.RequestOptions = {
    method: init.method ?? 'GET',
    hostname: url.hostname.replace(/^\[|\]$/g, ''),
    port: url.port || (secure ? 443 : 80),
    path: `${url.pathname}${url.search}`,
    headers,
    agent,
  };

  return new Promise<Response>((resolve, reject) => {
    const req = (secure ? https.request : http.request)(options, (res) => {
      const chunks: Buffer[] = [];
      res.on('data', (c: Buffer) => chunks.push(c));
      res.on('error', reject);
      res.on('end', () => {
        const out = new Headers();
        for (const [k, v] of Object.entries(res.headers)) {
          if (v === undefined) continue;
          if (Array.isArray(v)) v.forEach((x) => out.append(k, x));
          else out.set(k, v);
        }
        const status = res.statusCode ?? 502;
        const nullBody = [204, 205, 304].includes(status);
        resolve(new Response(nullBody ? null : Buffer.concat(chunks), { status, statusText: res.statusMessage ?? '', headers: out }));
      });
    });
    req.setTimeout(init.timeoutMs ?? 60_000, () => req.destroy(new Error(`timed out after ${init.timeoutMs ?? 60_000} ms`)));
    req.on('error', reject);
    req.end(init.body ? Buffer.from(init.body) : undefined);
  });
}
