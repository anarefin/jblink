// Jledger 19 scenario: the mixed profile aimed at the spec target (3K TPS sustained, 6K burst).
// Per iteration, one of: P2P (sync), P2P through the queue (QUEUED_SHARE), cash-in from the hot
// float, or a fee into the hot fee pool. Hot balances use SHARDS (default 32).
import { config, options as baseOptions } from '../lib/config.js';
import { amount, pick, post, reference, txn } from '../lib/api.js';
import { buildWorld } from '../lib/world.js';
import { handleSummary as summary } from '../lib/summary.js';

export const options = baseOptions();

export function setup() {
  return buildWorld({ hot: ['float', 'fee'], hotFunding: { float: 100000000 }, userFunding: 1000000 });
}

export default function (w) {
  const r = Math.random();
  const p2pShare = 0.55 - config.queuedShare;
  if (r < config.queuedShare) {
    const [from, to] = pair(w.users);
    post(w.headers, txn(from, to, amount(), reference('q')), { queued: true, name: 'p2p-queued' });
  } else if (r < config.queuedShare + p2pShare) {
    const [from, to] = pair(w.users);
    post(w.headers, txn(from, to, amount(), reference('p2p')), { name: 'p2p' });
  } else if (r < 0.8) {
    post(w.headers, txn(w.hot.float, pick(w.users), amount(), reference('cashin')), { name: 'cash-in' });
  } else {
    post(w.headers, txn(pick(w.users), w.hot.fee, amount(), reference('fee')), { name: 'fee' });
  }
}

function pair(users) {
  const from = pick(users);
  let to = pick(users);
  while (to === from) to = pick(users);
  return [from, to];
}

export function handleSummary(data) {
  return summary(data, 'mixed');
}
