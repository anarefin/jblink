// Jledger 19 scenario: cash-in. One agent float balance pays out to many users, so every posting
// DEBITS the same balance: a hot source. SHARDS=0 runs it as an ordinary balance, SHARDS=32 as a
// sharded (hot) one. The float is prefunded, so it never overdraws.
import { options as baseOptions } from '../lib/config.js';
import { amount, pick, post, reference, txn } from '../lib/api.js';
import { buildWorld } from '../lib/world.js';
import { handleSummary as summary } from '../lib/summary.js';

export const options = baseOptions();

export function setup() {
  return buildWorld({ hot: ['float'], hotFunding: { float: 100000000 } });
}

export default function (w) {
  post(w.headers, txn(w.hot.float, pick(w.users), amount(), reference('cashin')), { name: 'cash-in' });
}

export function handleSummary(data) {
  return summary(data, 'cash-in');
}
