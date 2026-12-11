// Jledger 19: what a run leaves behind in out/<RUN_ID>/ (k6's handleSummary).
//   summary.json  k6's full end-of-test data (every metric, every threshold)
//   result.json   the few numbers docs/perf-baseline.md tabulates, plus the tenant to check
//   summary.txt   the same, readable
import { config } from './config.js';

function metric(data, name) {
  return data.metrics[name] ? data.metrics[name].values : undefined;
}

function round(n, digits = 1) {
  if (n === undefined || n === null || Number.isNaN(n)) return null;
  const f = 10 ** digits;
  return Math.round(n * f) / f;
}

export function handleSummary(data, scenario) {
  const setup = data.setup_data || {};
  // The load window only: testRunDurationMs also counts setup() and the graceful stop.
  const testSeconds = config.durationSeconds;
  const postings = metric(data, 'postings') || { count: 0 };
  const errors = metric(data, 'posting_errors') || { rate: 0, passes: 0, fails: 0 };
  const sync = metric(data, 'http_req_duration{kind:sync}') || {};
  const queued = metric(data, 'http_req_duration{kind:queued}') || {};
  const count = (n) => (metric(data, n) || { count: 0 }).count;

  const result = {
    run_id: config.runId,
    scenario,
    shards: config.shards,
    tenants: config.tenants,
    offered_rate: config.rate,
    burst_rate: config.burstRate,
    duration_s: testSeconds,
    wall_s: round(data.state.testRunDurationMs / 1000, 1),
    tenant_id: setup.tenantId,
    unlimited_balances: setup.unlimited || [],
    hot_balances: setup.hot || {},
    postings: postings.count,
    // Average over the whole window (ramp, steady, burst). run-suite.sh adds the peak 10 s rate.
    tps: round(postings.count / testSeconds, 1),
    requests: errors.passes + errors.fails,
    error_rate: round(errors.rate * 100, 3),
    lock_timeouts_423: count('lock_timeouts_423'),
    business_rejects_4xx: count('business_rejects_4xx'),
    server_errors_5xx: count('server_errors_5xx'),
    transport_errors: count('transport_errors'),
    dropped_iterations: count('dropped_iterations'),
    sync_ms: { p50: round(sync.med), p95: round(sync['p(95)']), p99: round(sync['p(99)']), max: round(sync.max) },
    queued_accept_ms: queued.max
      ? { p50: round(queued.med), p95: round(queued['p(95)']), p99: round(queued['p(99)']) }
      : null,
  };

  const text = [
    `run ${result.run_id}: ${scenario}, shards=${result.shards}, offered ${result.offered_rate}/s (burst ${result.burst_rate}/s), ${result.duration_s}s`,
    `  tenant            ${result.tenant_id}`,
    `  postings          ${result.postings}  (${result.tps} TPS average over the ${testSeconds}s load window)`,
    `  error rate        ${result.error_rate} %  (423: ${result.lock_timeouts_423}, 4xx: ${result.business_rejects_4xx}, 5xx: ${result.server_errors_5xx}, transport: ${result.transport_errors})`,
    `  dropped iters     ${result.dropped_iterations}  (offered load k6 could not start: all VUs busy)`,
    `  sync latency ms   p50 ${result.sync_ms.p50}  p95 ${result.sync_ms.p95}  p99 ${result.sync_ms.p99}  max ${result.sync_ms.max}`,
    result.queued_accept_ms
      ? `  queued accept ms  p50 ${result.queued_accept_ms.p50}  p95 ${result.queued_accept_ms.p95}  p99 ${result.queued_accept_ms.p99}`
      : '  queued accept ms  (no queued postings in this scenario)',
    '',
  ].join('\n');

  const dir = `out/${config.runId}`;
  // Keep summary.json small enough to commit: drop the long id lists of setup().
  const kept = Object.assign({}, data, { setup_data: { tenantId: setup.tenantId, hot: setup.hot, unlimited: setup.unlimited } });
  return {
    stdout: text,
    [`${dir}/summary.json`]: JSON.stringify(kept, null, 2),
    [`${dir}/result.json`]: JSON.stringify(result, null, 2),
    [`${dir}/summary.txt`]: text,
  };
}
