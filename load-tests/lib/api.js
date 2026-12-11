// Jledger 19: the ledger calls the scenarios make, and the metrics they feed.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Rate } from 'k6/metrics';
import { config } from './config.js';

// Ledger postings that were applied (a bulk request of N items counts N). Its rate is the TPS.
export const postings = new Counter('postings');
// Per posting request: 1 when it did not succeed (any status other than 201).
export const postingErrors = new Rate('posting_errors');
// Failures by kind, so the baseline can tell lock contention from real errors.
export const lockTimeouts = new Counter('lock_timeouts_423');
export const rejected = new Counter('business_rejects_4xx');
export const serverErrors = new Counter('server_errors_5xx');
export const transportErrors = new Counter('transport_errors');

const JSON_HEADERS = { 'Content-Type': 'application/json' };

function call(method, path, body, headers, tags) {
  const res = http.request(method, `${config.baseUrl}${path}`, body === null ? null : JSON.stringify(body), {
    headers: Object.assign({}, JSON_HEADERS, headers),
    timeout: config.timeout,
    tags,
  });
  return res;
}

function must(res, what) {
  if (res.status < 200 || res.status >= 300) {
    throw new Error(`${what} failed: ${res.status} ${res.body}`);
  }
  return res.json();
}

// ---- setup-time calls (not measured) -------------------------------------------------------

export function createTenant(name) {
  const res = call('POST', '/admin/tenants', { name }, { 'X-Jblink-Roles': 'platform_admin', 'X-Jblink-Subject': 'k6', 'X-Jblink-Gateway-Secret': config.gatewaySecret }, { kind: 'setup' });
  return must(res, 'create tenant');
}

// What the gateway forwards for a caller of `tenantId` (gateway auth mode, D-119.1): the ledger
// verifies no credential and trusts these headers.
export function gatewayHeaders(tenantId) {
  return {
    'X-Jblink-Tenant': tenantId,
    'X-Jblink-Subject': 'k6',
    'X-Jblink-Roles': 'tenant_admin',
    'X-Jblink-Gateway-Secret': config.gatewaySecret,
  };
}

export function createLedger(auth, name) {
  return must(call('POST', '/ledgers', { name }, auth, { kind: 'setup' }), 'create ledger');
}

export function createBalance(auth, ledgerId, shards, meta = {}) {
  const body = { ledger_id: ledgerId, currency: 'USD', precision: 100, meta_data: meta };
  if (shards > 0) body.hot = { shard_count: shards };
  return must(call('POST', '/balances', body, auth, { kind: 'setup' }), 'create balance');
}

// Creates `count` ordinary balances, 50 requests at a time; returns their ids.
export function createBalances(auth, ledgerId, count, meta = {}) {
  const ids = [];
  for (let i = 0; i < count; i += 50) {
    const reqs = [];
    for (let j = i; j < Math.min(count, i + 50); j++) {
      reqs.push({
        method: 'POST',
        url: `${config.baseUrl}/balances`,
        body: JSON.stringify({ ledger_id: ledgerId, currency: 'USD', precision: 100, meta_data: meta }),
        params: { headers: Object.assign({}, auth, JSON_HEADERS), tags: { kind: 'setup' } },
      });
    }
    for (const res of http.batch(reqs)) ids.push(must(res, 'create balance').balance_id);
  }
  return ids;
}

// Applies `items` (transaction bodies) synchronously in bulk requests of at most 1000.
export function bulkApply(auth, items) {
  for (let i = 0; i < items.length; i += 1000) {
    const chunk = items.slice(i, i + 1000);
    const res = call(
      'POST',
      '/transactions/bulk',
      { skip_queue: true, transactions: chunk },
      auth,
      { kind: 'setup' },
    );
    must(res, `bulk setup chunk ${i / 1000}`);
  }
}

// ---- measured calls -------------------------------------------------------------------------

let seq = 0;
// A reference unique across the run (idempotent replay is on: a reused reference posts nothing).
export function reference(prefix) {
  seq += 1;
  return `${config.runId}-${prefix}-${exec.vu.idInTest}-${seq}`;
}

export function txn(source, destination, amount, ref, extra = {}) {
  return Object.assign(
    { reference: ref, description: 'k6 load', source, destination, amount, currency: 'USD', precision: 100 },
    extra,
  );
}

let printed = 0;
function account(res, count) {
  const ok = res.status === 201;
  postingErrors.add(!ok);
  // DEBUG_ERRORS=N prints the first N failed responses of each VU (status and body).
  if (!ok && printed < Number(__ENV.DEBUG_ERRORS || 0)) {
    printed += 1;
    console.warn(`${res.request.method} ${res.url} -> ${res.status} ${res.error || ''} ${String(res.body).slice(0, 300)}`);
  }
  if (ok) {
    postings.add(count);
  } else if (res.status === 0) {
    transportErrors.add(1);
  } else if (res.status === 423) {
    lockTimeouts.add(1);
  } else if (res.status >= 500) {
    serverErrors.add(1);
  } else {
    rejected.add(1);
  }
  return ok;
}

// One transfer. queued = false sends skip_queue (applied before the answer: "sync").
export function post(auth, body, { queued = false, name = 'transfer' } = {}) {
  const payload = Object.assign({}, body, queued ? {} : { skip_queue: true });
  const res = call('POST', '/transactions', payload, auth, {
    kind: queued ? 'queued' : 'sync',
    name,
  });
  account(res, 1);
  return res;
}

// One synchronous bulk request; every item is one posting.
export function bulk(auth, items, name = 'bulk') {
  const res = call(
    'POST',
    '/transactions/bulk',
    // atomic: all items or none, so a failed chunk posts nothing (and is simply counted failed).
    { skip_queue: true, atomic: true, transactions: items },
    auth,
    { kind: 'sync', name },
  );
  account(res, items.length);
  return res;
}

export function amount() {
  // 0.01 .. 1.00, so prefunded balances never run dry during a run.
  return Math.floor(Math.random() * 100 + 1) / 100;
}

export function pick(list) {
  return list[Math.floor(Math.random() * list.length)];
}
