# Performance baseline: one laptop, 8 CPUs, 16 GB (jledger ticket 19)

> Note (2026-12-11): recorded when Jblink was multi-tenant (per-tenant counters, and load sharded across tenants). Tenancy was removed by ADR 0005, so the multi-tenant figures below are history and need re-measuring on the single-tenant build.

Recorded 2026-12-11 on branch `load-test-1`, with the k6 suite in [load-tests/](../load-tests/README.md).
This is the Phase 4 gate run. In short:

- **Money stayed correct under every load.** All 12 recorded runs (19 tenants) passed the
  invariant check: every currency sums to 0, no balance is below its floor, every stored balance
  equals a recomputation from its transactions, and on the chain-on run the hash chain verifies.
- **One tenant tops out at about 300–350 TPS** (peak 15 s rate). The whole machine reaches about
  **700 TPS on average and 1,430 TPS at peak** when the load is spread over 8 tenants.
- **The Phase 4 gate is not met.** Sharded hot balances give 1.5–1.7× the throughput of unsharded
  ones, not 5×. Sharding does remove the hot-row lock, but a second, tenant-wide serialisation
  point then caps everything: the per-tenant `ledger_event_counters` row lock (decision D-110.2).
  See [Bottleneck](#the-bottleneck-the-per-tenant-event-counter-lock-d-1102).
- The target SLOs (3K TPS sustained, 6K burst, sync p99 < 150 ms, queued p99 < 2 s) are **not
  proven here**. They are for the K8s environment, later. On this laptop the offered 3K/6K is
  roughly 10× one tenant's capacity, so most of those runs measure overload.

## 2026-12-12: after the event counter left the commit path (ADR 0006)

Suite `load-tests/results/2026-12-12-seq/`: single-tenant build, same caps (ledger 3.0, Postgres 2.5 CPU). Hot balances run sharded only (32 shards). Before: `load-tests/results/2026-12-12-fresh/`, same build with the counter lock.

| run | TPS avg before → after | TPS peak after | sync p99 after | invariants |
|---|---|---|---|---|
| p2p | 416 → **1,600** (3.8×) | 1,920 | 1.15 s | PASS |
| fee (sharded) | 333 → **933** (2.8×) | 1,079 | 2.66 s | PASS |
| cash-in (sharded) | 313 → **987** (3.2×) | 1,089 | 2.50 s | PASS |
| salary (sharded) | 68 → 104 | 405 | 10.0 s | PASS (53 % errors: 423 on the clearing balance) |
| mixed | 311 → **1,144** (3.7×) | 1,368 | 2.90 s | money PASS; queue drain FAIL |
| mixed-chain | 253 → **774** (3.1×) | 1,041 | 3.18 s | money and chain PASS; queue drain FAIL |

- **The counter lock is gone:** 0 % of backends wait on it, against 75–86 % before.
- **New limits:**
  - **WAL flush.** 57–72 % of active backends wait on `LWLock/WALWrite` at `COMMIT`.
  - **Postgres CPU**, at about 2.35–2.75 of 2.5 cores on average.
  - This is the measurement for the Postgres sharding decision (ADR 0006, "Postgres sharding: deferred"). Sharding would spread both of these limits; one Postgres does not go much further.
- **Money stayed correct in every run.** Every run passed: sum = 0, floors, stored = recomputed, gap-free event seqs, and the hash chain on `mixed-chain`.
- **The queue drain failed in `mixed` and `mixed-chain`.** 14,267 and 23,375 queued transactions were still waiting after 10 minutes. The cause is the outbox relay, not the queue:
  - Every posting writes one `MONITOR_EVAL` outbox row per balance it touches, even though the suite creates **no monitors**. The table had 2.2 million such rows.
  - The relay drained about 145 rows/s, while the load produced about 3,000/s.
  - The `ENQUEUE` rows of queued transactions are claimed in due order, so they waited behind about 880,000 `MONITOR_EVAL` rows.
  - The earlier suite already showed the start of this (queued end-to-end p50 about 50 s at 311 TPS).
  - Fix options: skip `MONITOR_EVAL` for balances without monitors; claim `ENQUEUE` ahead of `MONITOR_EVAL`; raise the relay's batch size and poll rate.

## Machine and stack

| | |
|---|---|
| Machine | Apple Mac16,8, M4 Pro (12 cores), 24 GB, macOS 27.2.1 |
| Container runtime | OrbStack (Docker 29.8.2), VM limited to **8 CPUs and 16 GB** |
| Budget | everything, k6 included, inside those 8 CPUs / 16 GB ([docker-compose.loadtest.yaml](../docker-compose.loadtest.yaml)) |
| Ledger | `jblink/ledger:local` (eclipse-temurin 25 JRE), profiles `api,worker`, **3.0 CPUs, 4 GB** (heap 75 %), Hikari pool 50 |
| PostgreSQL | 18.7, **2.5 CPUs, 4 GB**, `shared_buffers=1GB`, `max_connections=200`, `wal_level=logical` |
| Redis | 8.12, **0.5 CPU, 1 GB** |
| k6 | grafana/k6 1.4.2, **1.5 CPUs, 2 GB**, at most 600 VUs, open model (`ramping-arrival-rate`) |
| Monitoring | Prometheus 3.7.3 (0.2 CPU, 1 GB; k6 remote-write on), Grafana 12.2.1 (0.1 CPU, 512 MB), Alertmanager and alert-log (0.05 CPU, 256 MB each), MinIO (0.1 CPU, 512 MB) |
| Total limits | 8.0 CPUs, 13.5 GB (2.5 GB left for the VM itself) |
| Auth | **gateway mode** (`JBLINK_AUTH_MODE=gateway`, D-119.1): no credential verified in the ledger; see [Findings](#findings) |
| Hash chain | off, except the `mixed-chain` run |
| Rate limits | none configured (the default) |

Each run creates a **fresh tenant** with 2,000 user balances (prefunded where the scenario needs
it), runs 120 s (ramp 18 s, steady 72 s, burst 15 s, steady 15 s), waits for the queue to drain,
then runs the invariant check. The JVM is warmed with an unrecorded 30 s run first. The raw
numbers are committed under [load-tests/results/](../load-tests/results/):

- `baseline-2026-12-11/`: the 9 standard runs at the ticket's load (3,000/s steady, 6,000/s
  burst).
- `sustainable-2026-12-11/`: P2P and mixed at 250/s (burst 300/s), for latency below one tenant's
  peak.
- `multitenant-2026-12-11/`: P2P over 8 tenants at 3,000/6,000/s.

## Results

TPS = applied postings per second, averaged over the 120 s window. Peak = the highest 15 s rate
(Prometheus). Latency is the client-side (k6) answer time of `skip_queue` posts. "Queued e2e" is
the server's `ledger.queue.end_to_end.duration` (enqueue to applied); its top bucket is 60 s. Errors
are non-201 answers: almost all are 423 `GEN_RESOURCE_LOCKED` (a balance lock not acquired within
3 s) or 10 s client timeouts. There were no 4xx business rejections and no 5xx.

### At the ticket's load (3,000/s steady, 6,000/s burst; one tenant per run)

| run | shards | TPS avg | TPS peak | sync p50 / p95 / p99 ms | queued e2e p50 / p95 / p99 | errors | 423s | invariants |
|---|---|---|---|---|---|---|---|---|
| p2p | – | 311.7 | 350.0 | 1,654 / 3,607 / 4,501 | – | 0.9 % | 328 | PASS |
| fee, unsharded | 0 | 174.7 | 230.2 | 2,590 / 3,005 / 3,253 | – | 29.8 % | 8,916 | PASS |
| fee, sharded | 32 | 304.2 | 353.3 | 1,716 / 3,003 / 3,127 | – | 11.3 % | 4,658 | PASS |
| cash-in, unsharded | 0 | 180.4 | 244.0 | 2,227 / 3,004 / 3,044 | – | 30.0 % | 9,269 | PASS |
| cash-in, sharded | 32 | 270.9 | 311.6 | 1,925 / 3,004 / 3,209 | – | 14.0 % | 5,280 | PASS |
| salary, unsharded | 0 | 57.3 | 65.8 | 3,003 / 10,001 / 10,003 | – | 61.2 % | 7,641 | PASS |
| salary, sharded | 32 | 52.0 | 180.6 | 3,003 / 10,001 / 10,003 | – | 73.0 % | 9,771 | PASS |
| mixed | 32 | 278.8 | 321.6 | 2,004 / 3,819 / 4,429 | 57.6 s / > 60 s / > 60 s | 10.2 % | 3,813 | PASS |
| mixed, chain on | 32 | 239.5 | 309.9 | 2,348 / 4,262 / 5,544 | 55.1 s / > 60 s / > 60 s | 12.6 % | 4,142 | PASS (chain verified) |

k6 skipped about 355,000 of the 3,000/s iterations per run because every VU was waiting. Offered
load beyond capacity just queues, which is why the latencies are seconds.

### Below one tenant's peak (250/s steady, 300/s burst)

| run | TPS avg | TPS peak | sync p50 / p95 / p99 ms | queued e2e p50 / p95 / p99 | errors | invariants |
|---|---|---|---|---|---|---|
| p2p | 167.5 | 261.3 | 1,764 / 5,784 / 6,879 | – | 3.4 % | PASS |
| mixed | 209.8 | 310.7 | 590 / 3,882 / 10,002 | 6.4 s / > 60 s / > 60 s | 6.2 % | PASS |

Even 250/s is not sustainable for one tenant: see the convoy below. For comparison, a 30 s warm
probe of P2P at 300/s on an emptier database, before the convoy formed, gave 287 TPS at p50
4.9 ms / p95 11.6 ms / p99 101 ms with no errors. That is the latency of the posting path itself,
without a lock queue.

### The machine, not one tenant (P2P over 8 tenants, 3,000/6,000/s)

| run | TPS avg | TPS peak | sync p50 / p95 / p99 ms | errors | ledger CPU avg / peak | postgres CPU avg / peak | invariants |
|---|---|---|---|---|---|---|---|
| p2p, 8 tenants | **698.4** | **1,432.9** | 659 / 1,688 / 2,699 | 0.001 % | 1.07 / 2.46 of 3.0 | 2.23 / 2.84 of 2.5 | PASS (8 of 8) |

With 8 counter rows instead of one, Postgres uses nearly its whole CPU cap. That is roughly the
throughput this 8-CPU / 16 GB budget gives the current design.

### Phase 4 gate: sharded vs unsharded

| scenario | unsharded TPS | sharded TPS | ratio (avg) | ratio (peak) | gate (≥ 5×) |
|---|---|---|---|---|---|
| fee pool (all credits) | 174.7 | 304.2 | 1.74× | 1.53× | not met |
| cash-in (hot debit source) | 180.4 | 270.9 | 1.50× | 1.28× | not met |
| salary batch (hot clearing balance) | 57.3 | 52.0 | 0.91× | 2.75× | not met |

**What sharding did.** Unsharded, the hot balance is the limit. Postings queue on its Redis lock
(about 9,000 423s per run), Postgres is almost idle (2.3 active backends), and only 3 % of them
wait on the counter row. Sharded, the 423s halve and throughput rises to the **same ~300 TPS as
plain P2P, which has no hot account at all**. Sharding removed the hot-row bottleneck as designed,
but the tenant's next bottleneck sits just above it, so the 5× gate cannot be shown on one tenant.

**Salary.** This scenario does not isolate the clearing balance. At 150 chunks/s, the **employer**
(an ordinary balance in both runs) is debited 150 times a second, so it is the hot row in both
runs. Each chunk's bulk fan-out (20 items, atomic) then also waits on the counter row. Most chunks
time out (10 s) or get 423. A fair salary comparison needs a sharded employer, or far fewer chunks
per second (a real payroll is a few chunks per run, not 150 per second).

## The bottleneck: the per-tenant event counter lock (D-110.2)

To keep `ledger_events.seq` gap-free and in commit order (D-110.1), every transaction that writes
an event locks its tenant's one `ledger_event_counters` row just before commit, and holds it
through the commit, including the WAL flush. So **every commit of one tenant is serialised**,
whatever balances it touches. Postgres backends were sampled every 2 s during each run:

| run | avg active backends | waiting on the counter row |
|---|---|---|
| p2p | 43.3 | 85 % |
| fee / cash-in, unsharded | 2.3 / 2.5 | 3 % / 3 % |
| fee / cash-in, sharded | 28.8 / 29.9 | 84 % / 80 % |
| mixed / mixed, chain on | 43.5 / 41.9 | 89 % / 81 % |
| p2p, 8 tenants | 27.3 | 70 % |

The ledger never got near its CPU cap (at most 1.56 of 3 cores on one tenant). Postgres averaged
1.0–1.8 of 2.5 cores, peaking at its cap. Up to the whole Hikari pool (50 connections) was queued on the one row.

**It is also metastable.** In the 250/s P2P run the ledger kept up for the first ~50 s. Once the
rate reached 250/s, it flipped into a convoy within one sample: 47–50 backends on the counter row,
a spike of `LWLock/LockManager` (every commit wakes every waiter), and the pool exhausted. It never
recovered: once a queue exists, the tenant's throughput falls to about 170 TPS, below the 250/s
arriving. Without a queue the same path did 287 TPS at p50 5 ms. One tenant's practical capacity is
therefore about 170 TPS sustained, with 300–350 TPS bursts.

What to consider before any redesign (the user's D-110.2 ruling asked for this measurement first):

- assign `seq` after commit (for example from a sequence, with an ordered reader that tolerates
  gaps until a watermark), or per shard / per partition counters merged by the reader;
- take the counter lock as late as possible. The lock is held until the commit's WAL flush ends;
  `synchronous_commit=off` would shorten that, but gives up durability of the last commits on a
  crash, so it is not a fix for a ledger;
- meanwhile, spread load over tenants where the business allows: 8 tenants gave 2.2× one tenant's
  average and 4.1× its peak.

## Findings

1. **Per-request bcrypt in the ledger (fixed by gateway mode, D-119.1).** In the default
   `credentials` mode every request re-verifies its master key or API key with bcrypt (cost 10).
   On 3 ledger CPUs, P2P offered 300/s collapsed to **1.9 TPS** (97 % errors, 10 s timeouts),
   against **287 TPS** with cheap auth. The bcrypt work starved the thread holding the counter lock.
   Authentication is now the gateway's job: with `JBLINK_AUTH_MODE=gateway` the ledger trusts the
   gateway's tenant and caller headers and verifies no credential (README, "Gateway
   authentication"). The default mode is unchanged and keeps this cost.
2. **The pre-auth brute-force guard limited concurrency per client IP (credentials mode).**
   `AuthFailureRateLimitFilter` reserves a token from a 20-per-IP bucket for every request in
   flight and returns it afterwards. So more than 20 concurrent **valid** requests from one address
   (k6, or every service behind one NAT or load balancer) got 429 `GEN_RATE_LIMITED`. Gateway mode
   charges only refusals of the gateway secret instead; credentials mode keeps the old behaviour
   (follow-up if credentials mode is used behind shared addresses).
3. **The queue path degrades badly under load.** In the mixed runs, queued postings waited on
   average about 57 s (p95/p99 beyond the histogram's 60 s top bucket) at the ticket's load, and
   6.4 s at 250/s. After the load stopped, about 1,000 queued postings took about 5 minutes to
   drain: queue workers on different partitions contend for the same user balances and back off for
   7–10 s per retry. **140 queued postings were rejected** (`max_retries`, lock contention) in the
   250/s run. Rejections move no money and the invariants hold, but clients must expect them.
4. **The hash chain costs about 14 %** at overload (mixed 278.8 → 239.5 TPS, p99 4.4 → 5.5 s).
   Sealing (30 s trailing) kept up, and the chain verified.
5. **A cold JVM is slow for the first ~30 s** (196 TPS and p50 2.2 s, against 287 TPS and p50 5 ms
   warm). The suite warms up first, and production rollouts should too.
6. **The k6 client was never the limit**: at most 0.42 of its 1.5 cores.

## How to reproduce

```bash
load-tests/run-suite.sh                                      # the 10 standard runs, ~45 min
SUITE=sustainable ONLY=p2p,mixed RATE=250 BURST_RATE=300 load-tests/run-suite.sh
```

See [load-tests/README.md](../load-tests/README.md) for every knob and how to read the output.
