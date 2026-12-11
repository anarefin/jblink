// Jledger 19 scenario: a fee pool. Many payers pay a fee into ONE balance, so every posting
// CREDITS the same balance: a hot destination (all credits). SHARDS=0 runs it unsharded,
// SHARDS=32 sharded.
import { options as baseOptions } from '../lib/config.js';
import { amount, pick, post, reference, txn } from '../lib/api.js';
import { buildWorld } from '../lib/world.js';
import { handleSummary as summary } from '../lib/summary.js';

export const options = baseOptions();

export function setup() {
  return buildWorld({ hot: ['fee'], userFunding: 1000000 });
}

export default function (w) {
  post(w.headers, txn(pick(w.users), w.hot.fee, amount(), reference('fee')), { name: 'fee' });
}

export function handleSummary(data) {
  return summary(data, 'fee-hot');
}
