// Jledger 19: every knob of the load suite, read from environment variables (k6 `-e NAME=value`
// or the k6 service's environment in docker-compose.loadtest.yaml). See load-tests/README.md.

function num(name, fallback) {
  const raw = __ENV[name];
  if (raw === undefined || raw === '') return fallback;
  const n = Number(raw);
  if (Number.isNaN(n)) throw new Error(`${name} must be a number, got "${raw}"`);
  return n;
}

function str(name, fallback) {
  const raw = __ENV[name];
  return raw === undefined || raw === '' ? fallback : raw;
}

export const config = {
  // Where the ledger answers. Inside compose it is the `ledger` service.
  baseUrl: str('BASE_URL', 'http://localhost:5001'),
  // The ledger runs in gateway auth mode (JBLINK_AUTH_MODE=gateway): k6 plays the gateway and
  // sends X-Jblink-Tenant, X-Jblink-Roles (tenant_admin; platform_admin to create the run's
  // tenant) and this shared secret.
  gatewaySecret: str('GATEWAY_SECRET', 'ledger_gateway_dev_secret'),
  // Optional: post as an existing tenant (its id, tnt_...) instead of a fresh one per run.
  tenantId: str('TENANT_ID', ''),
  // Names this run; it prefixes every reference and names the output folder out/<RUN_ID>/.
  runId: str('RUN_ID', `run-${Date.now()}`),
  // Offered load in transactions (iterations) per second: steady RATE, then a BURST_RATE spike.
  rate: num('RATE', 3000),
  burstRate: num('BURST_RATE', 6000),
  // Total run length in seconds (ramp 15 %, steady 60 %, burst 12.5 %, steady 12.5 %).
  durationSeconds: num('DURATION', 120),
  // Hot balances: 0 = an ordinary (unsharded) balance, else 8, 16, 32 or 64 shards.
  shards: num('SHARDS', 32),
  // How many user balances to spread postings over (P2P, payers, payees, employees).
  users: num('USERS', 2000),
  // P2P only: spread the run over this many fresh tenants (USERS split between them). Each tenant
  // has its own event counter row (D-110.2), so this measures the machine rather than one tenant.
  tenants: num('TENANTS', 1),
  // Upper bound on concurrent virtual users (k6 has 2 GB in the capped stack).
  maxVus: num('MAX_VUS', 600),
  // Salary batch: employees paid per chunk (one bulk request each).
  chunkSize: num('CHUNK_SIZE', 20),
  // Mixed profile: the share of transfers sent through the queue (no skip_queue).
  queuedShare: num('QUEUED_SHARE', 0.15),
  // Per-request timeout.
  timeout: str('REQUEST_TIMEOUT', '10s'),
};

// The arrival-rate stages for a run: ramp up, hold, burst, hold.
export function stages(rate = config.rate, burst = config.burstRate) {
  const d = config.durationSeconds;
  const s = (fraction) => `${Math.max(1, Math.round(d * fraction))}s`;
  return [
    { target: rate, duration: s(0.15) },
    { target: rate, duration: s(0.6) },
    { target: burst, duration: s(0.05) },
    { target: burst, duration: s(0.075) },
    { target: rate, duration: s(0.125) },
  ];
}

// The k6 options shared by every scenario. `exec` is the scenario's default function.
export function options(extra = {}) {
  return Object.assign(
    {
      scenarios: {
        load: {
          executor: 'ramping-arrival-rate',
          startRate: Math.max(1, Math.round(config.rate / 10)),
          timeUnit: '1s',
          preAllocatedVUs: Math.min(200, config.maxVus),
          maxVUs: config.maxVus,
          stages: stages(),
        },
      },
      // setup() creates a tenant and funds up to a few thousand balances.
      setupTimeout: '300s',
      summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'max'],
      // Reported, never aborting: the run records what the capped laptop does.
      thresholds: {
        'http_req_duration{kind:sync}': ['p(99)<150'],
        'http_req_duration{kind:queued}': ['p(99)<150'],
        'http_req_failed{kind:sync}': ['rate<0.01'],
        posting_errors: ['rate<0.01'],
      },
      discardResponseBodies: false,
      tags: { run: config.runId },
    },
    extra,
  );
}
