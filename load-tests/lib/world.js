// Jledger 19: builds the accounts one run posts against, in k6's setup() (not measured).
//
// Each run gets a FRESH TENANT, so the invariant check afterwards (run-suite.sh) sees only this
// run's money. Funding balances may overdraw (allow_overdraft) and are reported as "unlimited" to
// the checker; every other balance must stay at or above 0.
import { config } from './config.js';
import { amount, bulkApply, createBalance, createBalances, createLedger, createTenant, gatewayHeaders, txn } from './api.js';

// opts.hot: names of the hot balances this scenario needs, e.g. ['fee'] (sharded when SHARDS > 0).
// opts.hotFunding: { name: majorUnits } to prefund a hot balance, spread over many credits so each
//   shard gets a share (a credit lands on one shard).
// opts.plain: names of extra ordinary balances, e.g. ['employer'].
// opts.userFunding: major units each user balance starts with (0 = none).
export function buildWorld(opts, tenantSuffix = '') {
  const tenantId =
    (tenantSuffix ? '' : config.tenantId) || createTenant(`k6-${config.runId}${tenantSuffix}`).tenant_id;
  const key = gatewayHeaders(tenantId);
  const ledger = createLedger(key, `k6 ${config.runId}`).ledger_id;
  const world = createBalance(key, ledger, 0, { role: 'world' }).balance_id;

  const users = createBalances(key, ledger, opts.users ?? config.users, { role: 'user' });

  const hot = {};
  for (const name of opts.hot || []) {
    hot[name] = createBalance(key, ledger, config.shards, { role: name }).balance_id;
  }
  const plain = {};
  for (const name of opts.plain || []) {
    plain[name] = createBalance(key, ledger, 0, { role: name }).balance_id;
  }

  const funding = [];
  const fund = (dest, major, tag) =>
    funding.push(txn(world, dest, major, `${config.runId}-fund-${tag}-${funding.length}`, { allow_overdraft: true }));
  if (opts.userFunding) {
    users.forEach((u, i) => fund(u, opts.userFunding, `u${i}`));
  }
  for (const [name, major] of Object.entries(opts.hotFunding || {})) {
    // 512 credits: with 64 shards at most, every shard gets several.
    const parts = 512;
    for (let i = 0; i < parts; i++) fund(hot[name], major / parts, name);
  }
  for (const [name, major] of Object.entries(opts.plainFunding || {})) {
    fund(plain[name], major, name);
  }
  bulkApply(key, funding);

  return {
    // The gateway headers every request sends (named `key` for brevity in the scenarios).
    key,
    tenantId,
    ledger,
    world,
    users,
    hot,
    plain,
    shards: config.shards,
    // Read by run-suite.sh (through the k6 summary) for the invariant check.
    unlimited: [world],
  };
}

// TENANTS > 1: one world per tenant, USERS split between them. tenantId and unlimited list every
// tenant's, comma-separated, for the invariant check.
export function buildWorlds(opts) {
  if (config.tenants <= 1) {
    const w = buildWorld(opts);
    return Object.assign({ worlds: [w] }, w);
  }
  const per = Math.max(2, Math.floor((opts.users ?? config.users) / config.tenants));
  const worlds = [];
  for (let i = 0; i < config.tenants; i++) {
    worlds.push(buildWorld(Object.assign({}, opts, { users: per }), `-t${i}`));
  }
  return {
    worlds,
    tenantId: worlds.map((w) => w.tenantId).join(','),
    unlimited: worlds.flatMap((w) => w.unlimited),
    hot: {},
  };
}

export { amount };
