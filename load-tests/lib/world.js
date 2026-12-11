// Jledger 19: builds the accounts one run posts against, in k6's setup() (not measured).
//
// Each run gets its own ledger. The invariant check afterwards (run-suite.sh) checks the whole
// ledger database, so every run must leave the money consistent. Funding balances may overdraw
// (allow_overdraft) and are reported as "unlimited" to the checker; every other balance must stay
// at or above 0.
import { config } from './config.js';
import { NO_HEADERS, amount, bulkApply, createBalance, createBalances, createLedger, txn } from './api.js';

// opts.hot: names of the hot balances this scenario needs, e.g. ['fee'] (sharded when SHARDS > 0).
// opts.hotFunding: { name: majorUnits } to prefund a hot balance, spread over many credits so each
//   shard gets a share (a credit lands on one shard).
// opts.plain: names of extra ordinary balances, e.g. ['employer'].
// opts.userFunding: major units each user balance starts with (0 = none).
export function buildWorld(opts) {
  // k6 authenticates with its client certificate (config.js tlsAuth): no credential headers.
  const headers = NO_HEADERS;
  const ledger = createLedger(headers, `k6 ${config.runId}`).ledger_id;
  const world = createBalance(headers, ledger, 0, { role: 'world' }).balance_id;

  const users = createBalances(headers, ledger, opts.users ?? config.users, { role: 'user' });

  const hot = {};
  for (const name of opts.hot || []) {
    hot[name] = createBalance(headers, ledger, config.shards, { role: name }).balance_id;
  }
  const plain = {};
  for (const name of opts.plain || []) {
    plain[name] = createBalance(headers, ledger, 0, { role: name }).balance_id;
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
  bulkApply(headers, funding);

  return {
    // Extra headers every request sends (none: the client certificate is the credential).
    headers,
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

export { amount };
