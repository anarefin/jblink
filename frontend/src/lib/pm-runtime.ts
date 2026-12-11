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
import type { ApiRequest, ApiResult, TestOutcome } from './types';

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
}

export function runScript(code: string | undefined, ctx: PmContext): PmOutcome {
  const tests: TestOutcome[] = [];
  const vars = { ...ctx.vars };
  let nextRequest: string | null | undefined;
  let waitMs = 0;
  if (!code?.trim()) return { tests, vars, waitMs };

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
    return { tests, vars, nextRequest, waitMs, scriptError: msg };
  }
  return { tests, vars, nextRequest, waitMs };
}
