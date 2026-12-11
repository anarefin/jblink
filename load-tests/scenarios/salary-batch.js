// Jledger 19 scenario: a salary run with the clearing-batch pattern (docs/clearing-batch-pattern.md).
// Each iteration is one chunk: the employer is debited ONCE into the run's clearing balance, then
// one bulk request pays CHUNK_SIZE employees from it. The clearing balance is the hot account
// (every fan-out item debits it): SHARDS=0 runs it unsharded, SHARDS=32 sharded.
//
// The offered RATE here is chunks per second; TPS counts postings (1 + CHUNK_SIZE per chunk).
import { config, options as baseOptions } from '../lib/config.js';
import { amount, bulk, pick, post, reference, txn } from '../lib/api.js';
import { buildWorld } from '../lib/world.js';
import { handleSummary as summary } from '../lib/summary.js';

export const options = baseOptions();

export function setup() {
  return buildWorld({ hot: ['clearing'], plain: ['employer'], plainFunding: { employer: 1000000000 } });
}

export default function (w) {
  const pays = [];
  let totalMinor = 0;
  for (let i = 0; i < config.chunkSize; i++) {
    const a = amount();
    totalMinor += Math.round(a * 100);
    pays.push(txn(w.hot.clearing, pick(w.users), a, reference('salary')));
  }
  const funded = post(w.headers, txn(w.plain.employer, w.hot.clearing, totalMinor / 100, reference('chunk')), { name: 'salary-chunk' });
  if (funded.status === 201) {
    bulk(w.headers, pays, 'salary-fanout');
  }
}

export function handleSummary(data) {
  return summary(data, 'salary-batch');
}
