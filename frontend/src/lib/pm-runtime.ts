'use client';

/**
 * A tiny Postman-compatible runtime so the UI can execute the *same* pre-request and test
 * scripts as the backend's Newman suite (docs/postman). Only the `pm` surface the collection
 * actually uses is implemented; chai provides `pm.expect`.
 *
 * The scripts come from this repository's own collection (generated into
 * src/scenarios/catalog.generated.json), never from user input.
 */
import { expect } from 'chai';
import type { ApiRequest, ApiResult, Credential, HttpMethod, TestOutcome } from './types';

export interface PmContext {
  requestName: string;
  vars: Record<string, string>;
  /** Variables that come from the "environment" (read-only for scripts). */
  env: Record<string, string>;
  request: ApiRequest;
  result?: ApiResult;
}

export interface PmOutcome {
  tests: TestOutcome[];
  vars: Record<string, string>;
  nextRequest?: string | null;
  /** Largest setTimeout delay requested by a pre-request script (Newman waits for timers). */
  waitMs: number;
  scriptError?: string;
  /**
   * Requests a script queued with pm.sendRequest. The runner sends them in parallel (as Newman
   * does) and calls each callback before it continues; callbacks may set variables in `vars`.
   */
  pending: PendingRequest[];
}

/** The part of a Postman response a pm.sendRequest callback can read. */
export interface PmResponse {
  code: number;
  status: string;
  headers: { get: (n: string) => string | undefined };
  json: () => unknown;
  text: () => string;
}

export interface PendingRequest {
  request: ApiRequest;
  callback?: (err: unknown, res: PmResponse | null) => void;
}

/** Postman's `{ url, method, header, body: { mode: 'raw', raw } }` (or a bare URL). */
type PmRequestSpec =
  | string
  | {
      url: string;
      method?: string;
      header?: Record<string, string> | { key: string; value: string }[];
      body?: { mode?: string; raw?: string };
    };

/** Turns a pm.sendRequest argument into a proxy request. The proxy presents the console certificate. */
export function toPendingRequest(spec: PmRequestSpec): ApiRequest {
  const s = typeof spec === 'string' ? { url: spec } : spec;
  let path = s.url.replace('{{base_url}}', '');
  const m = /^https?:\/\/[^/]+(.*)$/.exec(path);
  if (m) path = m[1] || '/';
  const list = Array.isArray(s.header)
    ? s.header.map((h) => [h.key, h.value] as const)
    : Object.entries(s.header ?? {});
  // The proxy always presents the console's client certificate; only /metrics adds a bearer token.
  let credential: Credential = 'console';
  const headers: Record<string, string> = {};
  let contentType: string | undefined;
  for (const [k, v] of list) {
    const key = k.toLowerCase();
    if (key === 'authorization' && /metrics_token|^Bearer /i.test(v)) credential = 'metrics';
    else if (key === 'content-type') contentType = v;
    else headers[k] = v;
  }
  return {
    method: (s.method ?? 'GET').toUpperCase() as HttpMethod,
    path,
    credential,
    headers: Object.keys(headers).length ? headers : undefined,
    contentType,
    body: s.body?.raw,
  };
}

export function toPmResponse(r: ApiResult): PmResponse {
  return {
    code: r.status,
    status: r.statusText,
    headers: { get: (n: string) => r.headers[n.toLowerCase()] },
    json: () => JSON.parse(r.text),
    text: () => r.text,
  };
}

export function runScript(code: string | undefined, ctx: PmContext): PmOutcome {
  const tests: TestOutcome[] = [];
  const vars = { ...ctx.vars };
  let nextRequest: string | null | undefined;
  let waitMs = 0;
  const pending: PendingRequest[] = [];
  if (!code?.trim()) return { tests, vars, waitMs, pending };

  const r = ctx.result;
  const responseJson = () => {
    if (!r) throw new Error('no response');
    return JSON.parse(r.text); // like Postman: parse the raw text (a JSON string body stays a string)
  };
  const varStore = {
    get: (k: string) => vars[k] ?? ctx.env[k],
    set: (k: string, v: unknown) => {
      vars[k] = String(v);
    },
    has: (k: string) => k in vars,
    unset: (k: string) => {
      delete vars[k];
    },
    replaceIn: (t: string) => t.replace(/\{\{([^{}]+)\}\}/g, (all, k: string) => vars[k] ?? ctx.env[k] ?? all),
  };
  const pm = {
    info: { requestName: ctx.requestName },
    variables: varStore,
    collectionVariables: varStore,
    environment: varStore,
    globals: varStore,
    request: {
      method: ctx.request.method,
      url: { path: ctx.request.path.split('?')[0].split('/').filter(Boolean) },
      headers: ctx.request.headers ?? {},
    },
    response: r && {
      code: r.status,
      status: r.statusText,
      responseTime: r.durationMs,
      headers: { get: (n: string) => r.headers[n.toLowerCase()] },
      json: responseJson,
      text: () => r.text,
      to: {
        have: {
          status: (n: number) => expect(r.status, 'HTTP status').to.eql(n),
          header: (n: string) => expect(r.headers).to.have.property(n.toLowerCase()),
        },
        be: {
          get ok() {
            expect(r.status).to.be.within(200, 299);
            return true;
          },
        },
      },
    },
    test: (name: string, fn: () => void) => {
      try {
        fn();
        tests.push({ name, passed: true });
      } catch (e) {
        tests.push({ name, passed: false, error: e instanceof Error ? e.message : String(e) });
      }
    },
    expect,
    sendRequest: (spec: PmRequestSpec, callback?: PendingRequest['callback']) => {
      pending.push({ request: toPendingRequest(spec), callback });
    },
  };
  const postman = {
    setNextRequest: (n: string | null) => {
      nextRequest = n;
    },
  };
  const fakeSetTimeout = (_fn: () => void, ms = 0) => {
    waitMs = Math.max(waitMs, ms);
    return 0;
  };
  try {
    new Function('pm', 'postman', 'setTimeout', code)(pm, postman, fakeSetTimeout);
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    tests.push({ name: 'script ran without errors', passed: false, error: msg });
    return { tests, vars, nextRequest, waitMs, scriptError: msg, pending };
  }
  return { tests, vars, nextRequest, waitMs, pending };
}
