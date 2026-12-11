'use client';

/**
 * Runs catalog scenarios (the backend's Postman collection) in the browser — a mini Newman.
 * Each run executes the collection + request pre-request scripts, sends the request through
 * the proxy, then executes the collection + request test scripts and stores captured variables.
 */
import catalogJson from '@/scenarios/catalog.generated.json';
import type { ApiRequest, Catalog, CatalogFolder, CatalogRequest, ScenarioRun, TestOutcome } from './types';
import { runScript, toPmResponse, type PendingRequest } from './pm-runtime';
import { send } from './http';
import { missingVars } from './template';
import { useConsole } from './store';

export const catalog = catalogJson as unknown as Catalog;

export const allRequests: CatalogRequest[] = catalog.folders.flatMap((f) => f.requests);
export const requestById = new Map(allRequests.map((r) => [r.id, r]));
export const folderById = new Map(catalog.folders.map((f) => [f.id, f]));

/** Which folder first captures each variable (used to explain "run X first"). */
export const varProducer: Record<string, { folder: string; request: CatalogRequest }> = {};
for (const r of allRequests)
  for (const v of r.captures) if (!varProducer[v]) varProducer[v] = { folder: r.folder, request: r };
varProducer.tenant_id = { folder: '01', request: allRequests.find((r) => r.name === 'Find default tenant')! };

/**
 * The collection's non-empty initial values (e.g. evt_cursor = "0"), as Newman starts with them.
 * Variables a script has set take precedence.
 */
const COLLECTION_DEFAULTS: Record<string, string> = Object.fromEntries(
  Object.entries(catalog.collection.variables).filter(([, v]) => v !== ''),
);

/** "Environment" values the scripts may read. Secrets stay server-side; these are placeholders. */
const ENV = { default_secret: '(server-side)', platform_key: '(server-side)', max_ms: '5000' };

export function toApiRequest(item: CatalogRequest): ApiRequest {
  return {
    method: item.method,
    path: item.path,
    credential: item.credential,
    headers: Object.keys(item.headers).length ? item.headers : undefined,
    contentType: item.contentType,
    body: item.raw,
    form: item.form,
  };
}

export function requiredVars(item: CatalogRequest, vars: Record<string, string>): string[] {
  const texts = [item.path, item.raw, ...Object.values(item.headers), ...(item.form ?? []).map((p) => p.value)];
  return [...new Set(texts.flatMap((t) => missingVars(t ?? undefined, vars)))];
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

export interface RunOptions {
  shouldStop?: () => boolean;
}

export async function runScenario(item: CatalogRequest): Promise<ScenarioRun> {
  const store = useConsole.getState();
  const at = () => new Date().toISOString();
  store.setScenarioRun({ id: item.id, status: 'running', tests: [], at: at() });

  let vars = { ...COLLECTION_DEFAULTS, ...useConsole.getState().vars };
  const req = toApiRequest(item);
  let last: ScenarioRun | undefined;

  for (let attempt = 0; attempt < 25; attempt++) {
    // pre-request: collection then request (same order as Newman)
    let waitMs = 0;
    const pending: PendingRequest[] = [];
    for (const code of [catalog.collection.prerequest, item.prerequest]) {
      const o = runScript(code, { requestName: item.name, vars, env: ENV, request: req });
      vars = o.vars;
      waitMs = Math.max(waitMs, o.waitMs);
      pending.push(...o.pending);
    }
    // pm.sendRequest: send in parallel, then run each callback (they may set variables in `vars`).
    await Promise.all(
      pending.map(async (p) => {
        const r = await send(p.request);
        try {
          p.callback?.(r.networkError ? new Error(r.networkError) : null, r.networkError ? null : toPmResponse(r));
        } catch {
          // a failing callback must not stop the run; its effect shows up in the test results
        }
      }),
    );
    useConsole.getState().setVars(vars);
    if (waitMs) await sleep(waitMs);

    const missing = requiredVars(item, vars);
    if (missing.length) {
      const hints = missing
        .map((v) => (varProducer[v] ? `{{${v}}} comes from "${varProducer[v].request.title}" (folder ${varProducer[v].folder})` : `{{${v}}}`))
        .join('; ');
      last = {
        id: item.id,
        status: 'skipped',
        tests: [],
        note: `Needs data that does not exist yet: ${hints}. Click "Seed demo data" or run the dependency folders first.`,
        at: at(),
      };
      break;
    }

    let result = await send(req);
    // Respect rate limiting instead of reporting a false failure.
    if (result.status === 429 && !item.expect.status.includes(429)) {
      const retry = Number(result.headers['retry-after'] ?? 30);
      await sleep(Math.min(retry, 65) * 1000);
      result = await send(req);
      if (result.status === 429) {
        last = { id: item.id, status: 'skipped', result, tests: [], note: 'Skipped: rate-limited by the backend (429). Wait a minute and retry.', at: at() };
        break;
      }
    }

    const tests: TestOutcome[] = [];
    let next: string | null | undefined;
    for (const code of [catalog.collection.test, item.test]) {
      const o = runScript(code, { requestName: item.name, vars, env: ENV, request: result.request, result });
      vars = o.vars;
      tests.push(...o.tests);
      if (o.nextRequest !== undefined) next = o.nextRequest;
    }
    // Requests without explicit status assertions still get one from the catalog expectation.
    if (!tests.some((t) => /status/i.test(t.name)) && item.expect.status.length) {
      const ok = item.expect.status.includes(result.status);
      tests.unshift({
        name: `status is ${item.expect.status.join(' or ')}`,
        passed: ok,
        error: ok ? undefined : `expected ${item.expect.status.join('/')} but got ${result.status}`,
      });
    }
    useConsole.getState().setVars(vars);
    if (vars.api_key && vars.api_key !== useConsole.getState().apiKey && item.captures.includes('api_key')) {
      useConsole.getState().setApiKey(vars.api_key, 'seed-reader (ledgers:read, balances:read)');
    }
    last = {
      id: item.id,
      status: result.networkError ? 'failed' : tests.every((t) => t.passed) ? 'passed' : 'failed',
      result,
      tests,
      note: result.networkError,
      at: at(),
    };
    if (next === item.name) {
      // Postman polling idiom: postman.setNextRequest(own name) → repeat.
      continue;
    }
    break;
  }
  useConsole.getState().setScenarioRun(last!);
  return last!;
}

/** Folders plus their dependency folders (transitively), in collection order. */
export function withDeps(folderIds: string[]): CatalogFolder[] {
  const wanted = new Set<string>();
  const visit = (id: string) => {
    if (wanted.has(id)) return;
    wanted.add(id);
    folderById.get(id)?.deps.forEach(visit);
  };
  folderIds.forEach(visit);
  return catalog.folders.filter((f) => wanted.has(f.id));
}

export interface ProgressEvent {
  done: number;
  total: number;
  current?: CatalogRequest;
  last?: ScenarioRun;
}

/**
 * Run whole folders. When `deps` is "auto", dependency folders run first only if this
 * folder needs variables that do not exist yet.
 */
export async function runFolders(
  folderIds: string[],
  opts: RunOptions & { deps?: 'auto' | 'always' | 'never'; onProgress?: (e: ProgressEvent) => void } = {},
): Promise<ScenarioRun[]> {
  const vars = { ...COLLECTION_DEFAULTS, ...useConsole.getState().vars };
  let folders: CatalogFolder[];
  if (opts.deps === 'never') folders = catalog.folders.filter((f) => folderIds.includes(f.id));
  else if (opts.deps === 'always') folders = withDeps(folderIds);
  else {
    const needs = catalog.folders
      .filter((f) => folderIds.includes(f.id))
      .some((f) => f.requests.some((r) => requiredVars(r, vars).some((v) => !['run', 'now'].includes(v))));
    folders = needs ? withDeps(folderIds) : catalog.folders.filter((f) => folderIds.includes(f.id));
  }
  const items = folders.flatMap((f) => f.requests);
  const runs: ScenarioRun[] = [];
  for (let i = 0; i < items.length; i++) {
    if (opts.shouldStop?.()) break;
    opts.onProgress?.({ done: i, total: items.length, current: items[i] });
    const run = await runScenario(items[i]);
    runs.push(run);
    opts.onProgress?.({ done: i + 1, total: items.length, last: run });
  }
  return runs;
}

/* ---------------------------------- seed ---------------------------------- */

/** The catalog requests that create a useful demo data set, in dependency order. */
export const SEED_STEPS: { name: string; why: string }[] = [
  { name: 'Find default tenant', why: 'Find your tenant so every call is scoped to it.' },
  { name: 'Create ledger', why: 'A ledger is a book that groups balances.' },
  { name: 'Create balance: Alice USD', why: "Alice's USD wallet." },
  { name: 'Create balance: Bob USD', why: "Bob's USD wallet." },
  { name: 'Create balance: @cash_{{run}} (general ledger)', why: 'A named (indicator) balance in the general ledger.' },
  { name: 'Fund Alice from @World (sync)', why: 'Give Alice 1,000.00 USD from the outside world.' },
  { name: 'Create hold 1 (200.00)', why: 'Reserve 200.00 from Alice for Bob — a hold you can commit or void on the Holds page.' },
  { name: 'Create hold 2 (30.00)', why: 'A second hold, for trying bulk commit.' },
  { name: 'Create hold 3 (20.00)', why: 'A third hold, for trying bulk void.' },
  { name: 'Refundable payment @World -> Bob', why: 'A payment we can refund later.' },
  { name: 'Create monitor', why: 'Watch Alice — notify when her balance crosses a threshold.' },
  { name: 'Create read-only key', why: 'An API key that can only read ledgers/balances (to test 403s).' },
  { name: 'Create matching rule', why: 'A reconciliation rule: match on amount + reference.' },
];

export function seedRequests(): CatalogRequest[] {
  return SEED_STEPS.map((s) => {
    const r = allRequests.find((x) => x.name === s.name);
    if (!r) throw new Error(`seed step not in catalog: ${s.name}`);
    return r;
  });
}
