// Jledger 19 scenario: peer-to-peer transfers between random users, applied synchronously.
// No hot account: this is the baseline of the plain posting path. TENANTS=N spreads it over N
// tenants (the machine's capacity rather than one tenant's).
import { options as baseOptions } from '../lib/config.js';
import { amount, pick, post, reference, txn } from '../lib/api.js';
import { buildWorlds } from '../lib/world.js';
import { handleSummary as summary } from '../lib/summary.js';

export const options = baseOptions();

export function setup() {
  return buildWorlds({ userFunding: 1000000 });
}

export default function (data) {
  const w = pick(data.worlds);
  const from = pick(w.users);
  let to = pick(w.users);
  while (to === from) to = pick(w.users);
  post(w.key, txn(from, to, amount(), reference('p2p')), { name: 'p2p' });
}

export function handleSummary(data) {
  return summary(data, 'p2p');
}
