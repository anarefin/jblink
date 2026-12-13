# Load tests (k6)

Jledger ticket 19. This folder holds a [k6](https://k6.io) load suite for the ledger. It runs
against the docker-compose stack on one laptop and answers three questions:

1. **How fast is the ledger on this machine?** It reports transactions per second (TPS) and latency
   per scenario. The recorded baseline is in [docs/perf-baseline.md](../docs/perf-baseline.md).
2. **Do hot (sharded) balances help?** Each hot-account scenario runs twice, once with an ordinary
   balance and once with a sharded one. The Phase 4 gate asks for at least 5× the throughput.
3. **Is the money still right under load?** After every run the ledger's invariants are checked
   against the database: every currency sums to 0, no balance is below its floor, every stored
   balance equals a recomputation from its transactions, and the hash chain verifies (chain-on run
   only).

## What you need

- Docker with at least **8 CPUs and 16 GB** for its VM (Docker Desktop → Settings → Resources).
  Every container, k6 included, is capped so that the whole test fits in that budget
  ([docker-compose.loadtest.yaml](../docker-compose.loadtest.yaml)).
- Java 25 (the invariant check runs through Gradle), `python3` (for the report) and `curl`.
- The dev mTLS certificates: `scripts/dev-certs.sh` (run-suite.sh runs it for you).
- About 40 minutes for the full suite.

You do **not** need k6 installed: it runs in a container (`grafana/k6`).

## Run the whole suite

```bash
load-tests/run-suite.sh
```

It:

1. builds the ledger image and starts the stack under the caps, with Prometheus and Grafana (the
   `monitoring` profile) and k6 (the `loadtest` profile);
2. warms up the JVM with a short unrecorded run;
3. runs the 6 runs below, each on a **fresh ledger** (`POST /ledgers`), and after each one:
   - waits until every queued transaction has been processed and every event has its seq,
   - runs the invariant check (`./gradlew :ledger-test-support:loadTestInvariants`),
   - reads the queued end-to-end latency and the peak TPS from Prometheus,
   - keeps samples of what Postgres was waiting on and of each container's CPU and memory;
4. writes `load-tests/results/<suite>/summary.md` (tables) and a folder per run.

Raw output goes to `load-tests/out/` (git-ignored). `load-tests/results/<suite>/` is meant to be
committed.

| run | scenario file | what it does |
|---|---|---|
| `p2p` | `scenarios/p2p.js` | Transfers between random users, applied before the answer ("sync"). No hot account. |
| `fee-sharded` | `scenarios/fee-hot.js` | Many payers pay one fee balance: every posting **credits** the same balance. |
| `cashin-sharded` | `scenarios/cash-in.js` | One prefunded float pays many users: every posting **debits** the same balance. |
| `salary-sharded` | `scenarios/salary-batch.js` | [Clearing-batch pattern](../docs/clearing-batch-pattern.md): per chunk, one employer → clearing transfer, then one bulk request paying `CHUNK_SIZE` employees **from the clearing balance** (the hot one). |
| `mixed` | `scenarios/mixed.js` | 40 % P2P, 15 % P2P through the queue, 25 % cash-in, 20 % fee; hot balances sharded. |
| `mixed-chain` | `scenarios/mixed.js` | The same with the hash chain on (the ledger restarts for it); the invariant check then also verifies the chain. |

"Sharded" means the hot balance is created with `POST /balances {"hot": {"shard_count": 32}}`; see
[docs/hot-balances.md](../docs/hot-balances.md). The suite runs hot balances sharded only, as
production would: an ordinary (unsharded) hot balance only measures the Redis balance lock, which
answers `423` long before the ledger is busy. Suites before 2026-12-12 also ran the unsharded
variants; their results stay in `load-tests/results/`.

### Knobs (environment variables)

| variable | default | meaning |
|---|---|---|
| `RATE` | 3000 | Offered load, in transactions per second, during the steady part. |
| `BURST_RATE` | 6000 | Offered load during the burst. |
| `DURATION` | 120 | Seconds per run: ramp 15 %, steady 60 %, burst 12.5 %, steady 12.5 %. |
| `USERS` | 2000 | User balances per run. |
| `SHARDS` | 32 | Shards of the hot balance in the "sharded" runs (8, 16, 32 or 64). |
| `CHUNK_SIZE` | 20 | Salary: employees per chunk. The salary runs offer `RATE / CHUNK_SIZE` chunks per second. |
| `ONLY` | (all) | Comma-separated run names, e.g. `ONLY=p2p,fee-sharded`. |
| `SUITE` | date-time | Names the output folders. |
| `SKIP_BUILD` | false | `true` reuses the ledger image already built. |

A quick smoke of everything (about 10 minutes):

```bash
SUITE=smoke DURATION=20 RATE=100 BURST_RATE=200 USERS=200 load-tests/run-suite.sh
```

## Run one scenario by hand

```bash
# 1. The certificates, then the capped stack, with monitoring:
scripts/dev-certs.sh
docker compose -f docker-compose.yaml -f docker-compose.loadtest.yaml \
  --profile monitoring --profile loadtest up -d --build

# 2. k6 (output folder first: k6 does not create it):
mkdir -p load-tests/out/try-1
docker compose -f docker-compose.yaml -f docker-compose.loadtest.yaml \
  --profile monitoring --profile loadtest run --rm --no-deps \
  -e RUN_ID=try-1 -e RATE=200 -e DURATION=30 -e SHARDS=32 \
  k6 run -o experimental-prometheus-rw scenarios/fee-hot.js

# 3. The invariant check over the whole database (funding balances from the run's result.json):
UNLIMITED_BALANCES=$(jq -r '.unlimited_balances | join(",")' load-tests/out/try-1/result.json) \
  ./gradlew -q :ledger-test-support:loadTestInvariants
```

Always pass `--no-deps` to `docker compose run`: without it, compose may recreate the ledger with a
different environment in the middle of your test.

`DEBUG_ERRORS=3` (as `-e DEBUG_ERRORS=3`) prints the first 3 failed responses of each virtual user.

## Reading the results

Each run prints, and saves to `out/<run>/summary.txt`:

```
run 2026-12-11-1200-fee-sharded: fee-hot, shards=32, offered 3000/s (burst 6000/s), 120s
  postings          41000  (341.7 TPS average over the 120s load window)
  error rate        0.2 %  (423: 80, 4xx: 0, 5xx: 0, transport: 0)
  dropped iters     250000  (offered load k6 could not start: all VUs busy)
  sync latency ms   p50 ...
```

- **TPS** counts applied postings: a 201 answer is one posting, a bulk request of 20 items is 20.
- **423** (`GEN_RESOURCE_LOCKED`) means a balance lock was not acquired within 3 s; the client
  should retry. Lots of them mean the hot balance is the bottleneck.
- **dropped iters** means the offered rate was higher than the ledger could absorb. k6 ran out of
  virtual users, all waiting on slow answers, and skipped those transactions. This is expected when
  the offered 3K/6K TPS is more than the laptop can do; the TPS line is what it did do.
- **invariants**: `out/<run>/invariants.txt` ends with `INVARIANTS HOLD` or lists every violation.
  The suite does not stop on a violation; the summary marks the run `FAIL`.
- **counter-lock waits**: the share of busy Postgres backends that were waiting on the
  `ledger_event_counters` row (decision D-110.2), sampled every 2 s.

Grafana (http://localhost:3000, admin / admin) shows the ledger's own dashboards during a run. k6's
metrics are in Prometheus as `k6_*` (for example `sum(rate(k6_postings_total[15s]))`).

## How k6 authenticates

The ledger accepts only callers that prove who they are with a **client certificate** (mTLS).
k6 is no exception, so the load tests measure the real path:

```
k6 ──mTLS──► envoy:8443 ──HTTP + X-Forwarded-Client-Cert──► ledger:5001
```

- k6 presents `dev-certs/k6.pem` (SPIFFE ID `spiffe://jblink.local/k6`, roles `poster`,
  `reader` and, because the setup creates ledgers, `admin` in [ops/ledger/callers.yml](../ops/ledger/callers.yml)) through k6's `tlsAuth` option
  ([lib/config.js](lib/config.js)). There is no key or credential header.
- k6 trusts Envoy's dev server certificate because `SSL_CERT_FILE` points at `dev-certs/ca.pem`
  (docker-compose.loadtest.yaml).
- The invariant check's chain verify (the `mixed-chain` run) is an admin call: it presents
  `dev-certs/admin.p12` (password `changeit`).

Envoy is capped at 0.5 CPU in the load stack. It was added after the 2026-12-11 baseline (and
its CPU came out of k6's share), so compare new runs with that baseline with care.
