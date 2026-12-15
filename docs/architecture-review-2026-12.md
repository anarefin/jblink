# Jblink architecture review — must-fix findings (2026-12-15)

## Context
This is a review of the whole Jblink ledger: its architecture and its critical code paths (posting and locking, outbox/queue/events, security and the web layer, persistence and tests). Jblink is deployed as **one service**, and no other service uses its modules. The review answers two questions: is the 9-module Gradle build justified, and what must be fixed before production? Every finding below names the file and line, says what goes wrong and how, and proposes a fix. Each one was confirmed by reading the code but has not yet been reproduced by a test. The fixes are not implemented yet.

## A. Module structure — do we need multi-module? **No, not in its current form.**

> **Decision and status (2026-12-15): done.** Jblink is now one Spring Boot project at the repository root with the **same layered packages**. There is no Spring Modulith and no package-by-feature. ArchUnit enforces the layer order and forbids package cycles ([ADR 0009](adr/0009-single-module-layered-packages.md)). The feature-package layout proposed below was not adopted, and restructuring `service.impl` (point 4) remains open. The rest of this section is the review as written.

### What exists
`common → persistence → service → queue → security → integration → web → app` (+ `test-support`). All of them build one Spring Boot jar.

### Why it doesn't pay for itself
1. **The split is by technical layer, not by feature.** A change such as "add refund rule" touches service, persistence, web and sometimes queue. The modules make every feature change cross four build units.
2. **No isolation in practice.** Every inter-module edge is `api(...)`, so `web` transitively sees the repositories in `persistence`. The real layering is already enforced by ArchUnit (`ledger-app/src/test/java/com/jblink/ledger/architecture/LedgerArchitectureRules.java`, now `src/test/java/...`). Gradle adds build overhead and no extra protection.
3. **Bogus edges.** `ledger-security` declares `api(project(":ledger-queue"))` but imports nothing from it. The chain is linear (security → queue → service), so the "layers" are just a stack.
4. **The real modularity problem is inside `ledger-service`.** It has 281 classes and `service/impl/` holds 100 of them. That package mixes transactions, inflight, queued posting, hot balances, recon, EOD, exports, CDC, hash chain and events. Every helper (`TransactionWriter`, `QueuedBatchApplier`, `HotShards`…) is public by necessity, so nothing is encapsulated.
5. No module is a reusable contract (confirmed: single deployable), so the main benefit of modules is absent.

### Proposed solution
Move to **one application module, packaged by feature, with boundaries enforced by Spring Modulith (or ArchUnit slices)**:
```
jblink-ledger/            (single Gradle module, Boot app)
  com.jblink.ledger
    shared/               (money, ids, errors — old ledger-common)
    ledger/  balance/  transaction/  inflight/  hotbalance/
    reconciliation/  eod/  export/  events(outbox,sequencing)/  monitor/
    platform/ (security, redis/queue infra, web advice, config)
  each feature: api (public service + DTO) | internal (package-private impl, repo, entity)
test-fixtures via java-test-fixtures plugin (replaces ledger-test-support)
```
- Keep `buildSrc` conventions (Error Prone/NullAway/Spotless/JaCoCo) unchanged.
- Rewrite `LedgerArchitectureRules` as rules for feature boundaries plus layering within each feature. Add `ApplicationModules.verify()` if Modulith is adopted.
- **Sequencing:** do it in one mechanical refactoring branch with no behaviour changes, *after* the critical fixes below land. The build must stay green per step: (1) merge modules into one source set keeping packages, (2) move packages feature by feature, (3) tighten visibility.
- Optional fallback if the team wants fewer moving parts: keep only `app` + `testFixtures`. Do not keep 9 modules.

## B. Critical code findings
### B1. Posting, locking, balances (money correctness)
| # | Sev | Where | Defect → failure | Proposed fix |
|---|---|---|---|---|
| L1 | High | `impl/QueueCopies.java:18,39,52`, `domain/Refunds.java:31`, `QueuedTransactionProcessorImpl.java:128`, `RefundServiceImpl.java:149`, `BatchRollback.java:223` | The worker copy uses reference `<ref>_q` and a refund uses `<txnId>_refund`, and clients may send those suffixes too. A duplicate-reference error is treated as "already processed". A client that posts `inv-9_q` leaves queued `inv-9` stuck QUEUED forever with no money moved. A client that posts `txn_X_refund` blocks the refund, and `BatchRollback` reports a false complete rollback. | Reject client references with reserved suffixes, or better, use a separator outside the allowed charset. Report `alreadyProcessed` only when the clashing row's `parent_transaction` matches. Apply the same check to refunds. |
| L2 | High | `InflightActionWriter.java:114-156`, `InflightServiceImpl.java:437` | Inflight commit/void is serialised only by the Redis action lock. Plain reads at READ COMMITTED and a random reference for partial commits leave no unique index to stop a repeat. A Sentinel failover or lease expiry lets two commits of the same hold both succeed (overcommit). On hot balances, commit and void can both land. | Take `pg_advisory_xact_lock(hashtext(legId))` inside `settle` before reading. This makes Postgres the final guard (D-107). |
| L3 | High | `BulkTransactionServiceImpl.java:273,346`, `BatchRollback.java` | A sync atomic bulk commits each item separately, and rollback is driven from memory. A pod crash mid-batch leaves the batch half-posted for good, and other requests can spend those funds. A client retry gets a new batch id and doesn't fix it. | Post the whole atomic batch in **one DB transaction** under the union of its locks (reuse the `QueuedBatchWriter` approach). Alternatively, persist a batch row as `PENDING` with a recovery sweeper. |
| L4 | Med-High | `application.yml:40` (`lock-duration: 5m`), `RedisBalanceLocker` | 5-minute lease with no renewal and no transaction or statement timeout. A crashed pod locks balances (including hot merchant pairs) with 423 for up to 5 minutes. A stalled write can outlive its lock without knowing (worst on L2). | 15-30s lease with a renewal watchdog. `@Transactional(timeout)` / `SET LOCAL statement_timeout` below the lease on `TransactionWriter`, `InflightActionWriter` and `QueuedBatchWriter`. Abort the commit when renewal fails. |
| L5 | Med | `common/util/Money.java:89` | Amounts are rounded `HALF_UP` without any error (`10.005` posts as `10.01`). A caller can game the rounding by splitting a payment. | Reject sub-precision amounts (`UNNECESSARY` → `TXN_INVALID_AMOUNT`). Keep the old behaviour behind a flag only if parity with the upstream ledger is required. |

### B2. Outbox, queue, events
| # | Sev | Where | Defect → failure | Proposed fix |
|---|---|---|---|---|
| Q1 | High | `OutboxRelayRepository.java:51-69` (CLAIM_DUE), `:167-178`; `OutboxRelay.java:137-147` | The claim takes the oldest 100 rows *before* filtering out rows blocked by an earlier undelivered event of the same balance. When one hot balance has 100+ queued events and its head fails, every poll claims 0 rows and the relay stalls for **all** balances. | Move the "earlier event undelivered" predicate into candidate selection, before `LIMIT`. Alternatively, have `release()` copy the head's `next_attempt_at` to the blocked rows. |
| Q2 | High | `MonitorEvalDispatcher.java:52-53`, `OutboxRelay.java:178-194` | A full evaluation pool (32 slots) throws an exception that counts as a failed attempt. After 5 tries (about 15s) the row is marked `failed`, and nothing ever retries `failed` rows. A burst permanently drops balance-monitor alerts. | Treat a full pool as `OutboxDeferral`. Add a job that re-queues failed rows and an alert on `ledger.outbox.failed.total`. |
| Q3 | High | `consumer/FailureClassifier.java:94` | Infrastructure errors (DB connection, timeouts, Redis) count against `max-retry-attempts=5` (about 31s). A 30-60s Postgres failover **rejects valid queued transfers** (or sends them to the DLQ). | Classify transient infrastructure errors separately: retry with capped backoff and alert, without spending attempts. Only business errors spend attempts. |
| Q4 | Med | `OutboxRelay.java:129-176`, `OutboxRelayRepository.java:130-136` | A 30s claim lease covers a batch that can take up to 500s. Another instance re-claims mid-batch, and `complete()` doesn't check ownership. Result: duplicate delivery and per-balance reordering. | Claim token in the `WHERE` of complete/retry/fail, and release the rest of the batch when the lease is nearly used up. |
| Q5 | Med | `OutboxRelayRunner.java:39-43`, `OutboxServiceImpl.java:45-48` | One thread polls and purges. There is one commit per event, 3 outbox rows per queued txn, and the purge has no time limit and blocks polling. | Batch completes (`id = ANY(?)`), parallelise across balances, run purge on its own thread with a time budget, and write `MONITOR_EVAL` rows only for balances that have monitors. |
| Q6 | Med | `OutboxRelayRunner.java:47-60` | `stop()` holds the lock while the poll loop needs it for `isRunning()`, so every shutdown burns the full 30s. Later lifecycle stops (partition lease release) get SIGKILLed. | Use the `PartitionWorker` pattern: swap the field under the lock, shut down outside it, and make the running flag volatile. |
| Q7 | Med-Low | `consumer/InflightActionWorker.java:162-170` | A non-terminal failure is redelivered every 30s forever, with no attempt cap, DLQ or metric. | Read the delivery count from `XPENDING` and dead-letter after N attempts. |

### B3. Security, web, operability
| # | Sev | Where | Defect → failure | Proposed fix |
|---|---|---|---|---|
| S1 | **High (security)** | `ClientCertIdentityFilter.java:80`, `LedgerSecurityProperties.java:93`, `application.yml:282-287` | On Kubernetes, Boot detects the platform and enables native forwarded-header handling. Tomcat then rewrites `remoteAddr` from `X-Forwarded-For` when the direct peer is private. A request that bypasses the sidecar can send `XFF: 127.0.0.6` + a forged XFCC with the admin SPIFFE ID and become **admin**. The reverse also happens: when the gateway forwards XFF, every request gets 401. | Set `server.forward-headers-strategy: none` (Boot 4 property name to be confirmed during the fix). Add a test with `KUBERNETES_SERVICE_HOST` set that proves XFF cannot change the trust decision. |
| S2 | High (ops) | `OutboxLagHealthIndicator.java:32-35`, `application.yml:365` | Readiness goes DOWN when outbox lag exceeds 5 minutes. After any Redis blip of 5+ minutes, every pod goes not-ready at once, so the outage outlasts the incident. | Remove `outboxLag` from readiness and alert on it instead. |
| S3 | High | `BalanceHistoryController.java:65-70` + `ScopeMatrix.java:26`, `TransactionRecoveryController.java:34-47`, `BalanceSnapshotServiceImpl.java:66-77` | The poster (gateway) can trigger full-table snapshot scans (unbounded `batch_size`, concurrent runs allowed) and stuck-transaction replay, which can starve the DB. | `ResourceScopes.requireAdmin` on both, or move them under `/admin/**`. ShedLock single-flight and cap `batch_size` (for example 10k). |
| S4 | Med | `RateLimitFilter.java:64-83`, `RedisRequestRateLimiter.java:32-50` | The limiter fails open only after Redisson's default timeout plus retries, so every request stalls for seconds when Redis degrades. Single tenant also means one global key, which is a CAS hot spot. | Rate-limit at the gateway/Envoy, where per-end-user identity exists, and drop the per-request Redis call. If it must stay, use a short deadline of about 50ms plus a circuit breaker. |
| S5 | Med | `deploy/istio/network-policy.yaml:5-49`, `authorization-policy.yaml:14-21` | The default-deny egress blocks gateway→ledger:5001 and Prometheus scraping, so the reference manifests produce a ledger nobody can reach. | Add a gateway egress rule and a Prometheus ingress + AuthorizationPolicy rule. Require `appProtocol: http`, otherwise XFCC is never sanitised. |
| S6 | Med | `Dockerfile:17` | No `ExitOnOutOfMemoryError`. Heap is 75% with default direct memory (Netty/Redisson), so a pod either keeps running after an OOM error or is OOM-killed with no diagnostics. | `-XX:+ExitOnOutOfMemoryError -XX:MaxRAMPercentage=65 -XX:MaxDirectMemorySize=256m` + a heap dump path. |

### B4. Persistence, schema and tests
| # | Sev | Where | Defect → failure | Proposed fix |
|---|---|---|---|---|
| P1 | High | `V8.1__transactions_and_journal.sql:2-36` | `transactions` (and journal, balance_snapshots, metadata_history) keeps 7+ years of rows and relies on global UNIQUE (`transaction_id`, `reference` = idempotency). Partitioning by `created_at` later would drop those unique constraints, so the live money table would need an idempotency redesign. | Partition by month **now, while empty**. Move global uniqueness to a small keys table (the pattern `ledger_event_keys` V110.1 already uses). |
| P2 | High | `V8.1:51-57,95-118` | The hash-chain seal `UPDATE transactions SET chain_seq…` touches indexed columns, so it is not a cheap in-place update, and it fires the journal trigger (old and new JSON). About 3 heap rows and 40 index writes per posting. | Move the chain into an append-only `transaction_chain` table, or skip journaling when only chain columns change. Drop the low-selectivity `transactions_status_idx`. |
| P3 | High | `V115.1:101-103`, `V117.1:15-38`, `application.yml:330` | CHECK added without `NOT VALID` and indexes built without `CONCURRENTLY` lock the hot tables. No `lock_timeout`. `out-of-order: true` in prod. | Use `NOT VALID` + `VALIDATE`, `CREATE INDEX CONCURRENTLY` (with `executeInTransaction=false`), and `SET lock_timeout` per migration. Turn out-of-order off in prod. Add a migration lint test. |
| P4 | Med | `V8.1:9-12` | No database CHECK for `precise_amount > 0` or for currency matching the balance's currency. A zero amount or a USD posting on BDT balances is caught only by the app, and EOD sees it a day late. | Add `CHECK (precise_amount > 0) NOT VALID` + validate. Enforce currency with a composite FK `(balance_id,currency)` or a trigger. |
| P5 | Med | `QueuedBatchWriter.java:249` | `saveAllAndFlush` with an IDENTITY id and no `jdbc.batch_size` runs 1,000 single INSERTs per coalesced batch while balance rows are locked. | Native multi-row `INSERT … unnest(...)`, or a sequence with `allocationSize` + `batch_size`/`order_inserts`. |
| P6 | Med | `application.yml:298-312` | Virtual threads with unbounded concurrency against a pool of 50. Per-node worker limits already exceed 50. No `statement_timeout` or `idle_in_transaction_session_timeout`. Hikari waits 30s while Redis locks are held. | Role-level timeouts, Hikari `connection-timeout` of 2-3s, a DB-work semaphore, and a pool sized from the sum of the limits. |
| P7 | Med | `build.gradle.kts` (test-tag routing, `invariantTest`) | The invariant property tests and chaos ITs run only under `invariantTest`. There is no CI pipeline in the repo, so they never run. | Add a CI pipeline that runs `check` + `invariantTest` per PR. |
| P8 | Low | `V110.1:58-71` | Rows in `ledger_events_default` make later partition creation fail every day. | Alert when the default partition is non-empty, plus a step that moves those rows out. |

### What is already solid (keep)
- DB-level money guards: version-checked native balance UPDATEs, a floor trigger, append-only triggers, `NUMERIC(78,0)` → `BigInteger`, and the uniqueness/idempotency index.
- Lock discipline: all-or-nothing sorted Lua lock, commit inside the lock, no self-invocation traps.
- ADR 0006 event sequencing and SKIP LOCKED outbox ordering. The partition consumer acknowledges only after commit.
- XFCC parsing, the central `ScopeMatrix`, error handling that doesn't leak internals, and the SSRF guard.

## C. Proposed order of work
0. **Wave 0, restructure: done (2026-12-15).** The module collapse from section A happened first, as a pure refactor, while no fix was in flight. Every fix below therefore lands in its final location. The paths in section B are relative to the packages, which did not move.
1. **Wave 1, security and money (do now):** S1, L1, L2, L3, Q3, S3.
2. **Wave 2, availability:** S2, Q1, Q2, L4, P6, S6.
3. **Wave 3, schema, before any production data exists:** P1, P3, P4, P2. The partitioning decision is cheapest while the tables are empty.
4. **Wave 4, hardening:** Q4-Q7, P5, P7 (CI), S4, S5, L5, P8.

Each fix is test-first: write a failing IT that reproduces the failure scenario, then fix it. Fixes in different areas can proceed in parallel.

## D. Open decisions
- L5: reject sub-precision amounts (recommended) or keep HALF_UP parity with the upstream ledger?
- S4: move rate limiting to the gateway/Envoy (recommended) or keep it in the ledger with a circuit breaker?
- P1: partition `transactions` now (recommended), or accept the later migration cost?
- ~~A: Spring Modulith or plain ArchUnit for the feature boundaries?~~ Decided: plain ArchUnit, with layered packages and no feature packages (ADR 0009).

