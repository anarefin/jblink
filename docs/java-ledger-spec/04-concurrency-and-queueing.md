# 04: Concurrency, Queueing and Delivery

## 1. Guarantees

| ID | Guarantee |
|---|---|
| CG-1 | **No double spend.** Every balance write happens under a distributed lock on all involved balances **and** an optimistic `version` check in the same DB transaction. Either one alone is enough for correctness. Together they give defence in depth (Jblink uses both: `transaction_execution.go:160,652`, `database/balance.go:876`) |
| CG-2 | **Exactly-once effect per reference.** Insert uniqueness on `reference` is the final idempotency guard, so a replayed task with the same reference is a no-op. At the API, the same key gives clients a safe retry: a repeated `POST /transactions` with a matching fingerprint replays the stored row (D-13, 03 §3.1) |
| CG-3 | **At-least-once delivery** for queued transactions (webhooks and hooks were removed by jledger ticket 03, indexing by ticket 04). These go through the outbox and the reliable queue (D-2) |
| CG-4 | **Per-partition FIFO (D-4).** Queued transactions with the same source balance are applied in acceptance order, with two exceptions: a retried transaction (ADR 0002), and any source with a hot pair while the hot-pair lane is enabled (§3.6, ADR 0008). A later `skip_queue` debit cannot spend funds that earlier queued debits on that source are waiting for (D-14, 03 §6), so sync traffic never makes an accepted queued debit fail |
| CG-5 | **Durability first.** A QUEUED row is committed before any queue publish. Recovery (§6) re-drives anything that was lost |

## 2. Distributed locking (Redisson)
Port of `internal/lock/lock.go`.

- **Lock key:** `ledger:lock:balance:{balanceId}`. Redis keys carry no tenant segment, because Jblink is single-tenant (ADR 0005).
- **Multi-lock:** deduplicate the keys, **sort them lexicographically** to avoid deadlock, then acquire them all or none. Each attempt is one Lua script that runs `SET key token NX PX lease` on every key in order and gives back the keys it took when one is held; attempts back off with jitter (5ms·2^n, capped at 100ms) until the wait ends. Release is a compare-and-delete on the token. Implemented by `RedisBalanceLocker`; see ADR 0007 (it replaced `RedissonMultiLock`, which held keys while waiting for others).
- **Wait:** `tryLock(waitTime = ledger.transaction.lock-wait-timeout (3s), leaseTime = ledger.transaction.lock-duration (5m))`. Redisson's watchdog is **disabled** because an explicit lease is given; this matches Jblink's fixed TTL.
- If the lock cannot be acquired in time → `ResourceLockedException` → 423 `GEN_RESOURCE_LOCKED`. In a worker this triggers a retry, or a rejection when `reject-lock-contention-immediately=true`.
- **Sync path under contention:** a `skip_queue` request waits at most `lock-wait-timeout` for its locks, then answers 423. It MUST NOT hold an HTTP request longer than `lock-wait-timeout` plus its own processing time. The 423 response MUST carry `Retry-After: 1` (seconds). This header is additive, so Jblink clients are unaffected. Nothing was persisted, so the client retries with the same body and reference (03 §3.1, 11 §5).
- Lock waits are timed by `ledger.lock.wait`, tagged `path=sync|worker` (09 §2), so contention on hot balances shows up per path.
- **Release:** in `finally`. Releasing a lock the caller no longer owns, for example after the lease expired, MUST be logged and counted, and MUST NOT throw. The DB `version` check (§1 CG-1) catches any resulting race.
- **Other lock uses:**
  - `ledger:lock:refund:{txnId}`, which serializes refunds.
  - `ledger:lock:atomic-batch:{batchId}`.
  - `ledger:lock:inflight-action:{txnId}`.
  - The leader-election locks for scheduled jobs. These use ShedLock with the Redis provider, or a Redisson lock.

## 3. Queued transaction pipeline

### 3.1 Queues
| Queue (Redisson `RBlockingQueue`/`RReliableQueue`) | Purpose | Consumers |
|---|---|---|
| `ledger:q:txn:{p}` for p = 1..N (`number-of-queues`, default 20) | Queued transactions, partitioned | **Exactly 1 consumer per partition** (§4) |
| `ledger:q:txn:hot` | Hot-pair lane (optional) | 1 |
| `ledger:q:inflight-commit` | Queued commit and void actions | `inflight-workers` (default 4) |
| `ledger:q:inflight-expiry` | Delayed auto-void and auto-commit | as above |
| `ledger:q:scheduled` | `RDelayedQueue` feeding the partition queues at `scheduled_for` | — |

- **Partition:** `p = (fnv1a32(source_balance_id) mod N) + 1`, the same formula as Jblink (`queue.go:359-398`). Only the **source** balance ID is hashed. A hot **destination**, such as a fee GL, VAT GL or large merchant wallet, therefore receives from every partition, and from every sync request, and its lock is contended cluster-wide. Coalescing (§3.5) and the hot-pair lane (§3.6) reduce this. The structural remedies (separate fee legs, sharded GLs) are in 11 §4.
- **Task payload:** `{transaction_id (queue copy), parent_transaction_id, enqueued_at, attempt}`. The worker re-reads the QUEUED parent from Postgres, so the payload is never the source of truth.
- **Reliable delivery (decided, ADR 0001):** each partition is a **Redis Stream** read through Redisson `RStream` with one consumer group; the partition lease guarantees a single consumer. `XACK` acknowledges, `XAUTOCLAIM` (idle > visibility timeout) redelivers, and retry and DLQ are separate streams (`ledger:q:txn:{p}:retry`, `ledger:q:dlq`). Delayed messages live in a ZSET `ledger:q:delayed` scored by due epoch-ms, moved to the target stream by a leader-elected mover every 500 ms. The original text follows for history: use Redisson `RReliableQueue`, which has visibility timeout, acknowledgement, dead-letter and delayed messages, if the pinned Redisson version provides it under its licence terms. Otherwise implement the reliable-queue pattern with `RBlockingDeque` plus a per-consumer processing list, `BLMOVE`, and a reaper. **Decide this in Phase 0** after checking the current Redisson OSS feature set.

### 3.2 Publish via outbox
1. Within the request transaction: insert the QUEUED row(s) and an `outbox_events(event_type='ENQUEUE', dedup_key=<queue copy txn id>)` row.
2. After commit, an `ApplicationEventPublisher` hook (`@TransactionalEventListener(AFTER_COMMIT)`) tries to publish immediately. On success it marks the outbox row `completed`.
3. The outbox relay (§8) retries anything not yet published.
4. Workers dedupe on the reference (CG-2), so publishing twice is harmless.

### 3.3 Worker processing
For each task:
1. Load the parent. If a terminal child already exists, acknowledge and stop.
2. **Coalescing**, if enabled (§3.5).
3. Apply the transaction (03 §4).
4. Acknowledge on success. On failure, apply the retry policy (§3.4).

### 3.4 Retry and reject policy
Port of `cmd/workers.go:79-166`.

| Failure | Action |
|---|---|
| Duplicate reference | Acknowledge. Treated as already processed |
| Insufficient funds | **Reject** immediately, unless `queue.insufficient-fund-retries=true`. In that case retry up to `max-retry-attempts` (5), then reject |
| Overdraft limit exceeded | Reject |
| Currency mismatch (D-1), validation errors | Reject |
| Lock contention | Retry with backoff, or reject immediately when `reject-lock-contention-immediately=true`. Increment the hot-pair contention counter |
| Optimistic lock conflict | Retry |
| Any other error | Retry with exponential backoff and jitter (base 1 s, max 5 min). At max attempts, reject |

**Rejection** inserts a REJECTED queue-copy row (03 §14) plus its `transaction.rejected` ledger event. Both go in one DB transaction.

As built (ticket 15): `RetryRejectPolicy` in `ledger-queue` (`queue.consumer`), the default `FailurePolicy` bean.
- `FailureClassifier` decides from the error code, never message substrings (D-3); overdraft is told from insufficient funds by `FundsCheck.OVERDRAFT_LIMIT_EXCEEDED`. "Retry" counts the tries that already failed, as asynq does: at `retryCount >= max-retry-attempts` the task is rejected (`0` retries forever, Jblink parity). An optimistic-lock conflict is never rejected at once, but is still rejected at max attempts.
- Inline retries are `partition-retry-inline-max` (3) with `partition-retry-inline-backoff` (100 ms, doubling). After that the task is parked in its own delay ZSET `ledger:q:retry-delayed` (ticket 18's `DelayedQueue`/`DelayedMover`, mover name `retry-delayed`) for `retry-base-delay`·2ⁿ⁻¹ capped at `retry-max-delay`, with jitter in the upper half. When it is due, the mover adds it to `ledger:q:txn:{p}:retry`. The main-stream message is acknowledged once the task is parked. The lease holder drains the retry stream between messages, oldest first. That stream has no consumer group, and an entry is deleted only after it is handled.
- Rejection: `QueuedTransactionRejecter` writes the REJECTED `<ref>_q` (`meta_data.jblink_rejection_reason`) and emits `transaction.rejected` to `LedgerEventSink` (`aggregate_type=transaction`, `aggregate_id`=copy id, `dedup_key=transaction.rejected:<copy id>`, payload `{event, transaction_id, parent_transaction_id}`) in one DB transaction. The sink is a no-op until jledger ticket 10 (it was a `WEBHOOK` outbox row before ticket 03). A non-ledger error is stored as "transaction could not be processed after N attempts", not as its raw message.
- DLQ `ledger:q:dlq` receives three kinds of message: an unreadable entry, a task whose parent is missing or not QUEUED/SCHEDULED, and a rejection whose write still fails at max attempts. Each entry keeps the original fields plus `dlq_partition`, `dlq_source`, `dlq_error` and `dlq_at`. It is counted per partition in `ledger:q:dlq:count:{p}` (atomically with the XADD) and in `ledger.queue.dlq.total{partition}`.
- `/actuator/queues`: per partition, `retry` (due entries on the retry stream) and `dead_lettered`. Overall, `retry_backing_off` (the ZSET size) and `dlq`.
- The `LockContentionListener` bean (no-op) is the hook for ticket 19's hot-pair counter.

### 3.5 Coalescing (batch apply)
Port of `transaction_coalescing.go`. It is on by default and **can be disabled (D-6)**.

1. When a worker picks up a leader task, it checks whether the leader already has a child. If so, it acknowledges and stops.
2. It loads up to `batch-size − 1` (default 1000, hard cap 10000) **QUEUED siblings** in `created_at` order. Scopes are tried in order: same pair, then same source, then same destination. Siblings must have the same currency, `atomic=false`, no split, and no schedule.
3. It locks the **union** of their balance IDs, sorted, then re-checks the leader under the lock.
4. It applies every sibling **in order** in memory and runs the funds check for each one. A sibling that fails is rejected individually and does not affect the others.
5. It commits all balance updates (batched as `UPDATE … FROM (VALUES …)` in chunks of 1000 with a `version` check and `RETURNING`), all transaction inserts and all outbox rows in **one DB transaction**.
6. Any batch-level failure **falls back** to the single-transaction path for the leader.
7. Each sibling's own queue task, when it later arrives, finds its child already present and acknowledges.
8. References are prefetched in one query unless `disable-batch-reference-check=true`.

### 3.6 Hot-pair lane (optional, `queue.enable-hot-lane`)
Port of `internal/hotpairs/`. Each (source, destination) pair has a Redis state machine: `NORMAL → PROMOTING → HOT → COOLING_DOWN`.
- **Keys:** `ledger:hot:{state|activity|contention}:{pair}`. Activity and contention keys use `hot-pair-ttl` (default 5 m); the state key uses 4× that.
- **Promotion** happens after `hot-pair-lock-contention-threshold` (3) lock failures.
- **Routing:** HOT pairs go to `ledger:q:txn:hot`, which has concurrency 1 and is therefore serialized.
- **Order (ADR 0008):** there is no order between the hot lane and the partitions, so CG-4 does not hold for a source with a hot pair. The lane is off by default and logs a warning at start-up when enabled.
- **Fix (D-6):** the TTL is a `Duration`. It is not multiplied by a unit.

## 4. Strict partition ordering (D-4)
- Each partition queue has a **single active consumer cluster-wide**.
- At start-up, worker instances compete for a **partition lease**: a Redisson `RLock` `ledger:lease:txn:{p}` with a watchdog, so it auto-renews while the holder is alive.
- An instance holding a lease runs one virtual-thread consumer for that partition. Partitions are spread across instances by trying each partition in turn; an instance holds at most `ceil(N / instances) + 1` leases.
- On instance death, the lease expires (watchdog stops, `lockWatchdogTimeout` default 30 s) and another instance takes it over. In-flight but unacknowledged messages are redelivered.
- **Ordering:** the consumer handles one message at a time, except when coalescing, which preserves order inside a batch. Within a partition, transactions are therefore applied in enqueue order.
- **Retries inside a partition:** a retryable failure blocks the partition for at most `partition-retry-inline-max` (3 tries, short backoff). After that the message moves to a **per-partition retry queue**, so one poison transaction does not stall the others. This trades strict order for liveness, which is acceptable because funds checks still run under the lock. **Record this trade-off in the ADR.**

## 5. Scheduled and delayed tasks
- **`scheduled_for`:** added to the delay ZSET (ADR 0001) with score = `scheduled_for`, then moved to the target partition stream when due.
- **Inflight auto-expiry and auto-commit:** delayed tasks on `ledger:q:inflight-expiry`, with task ID `<txnId>` (auto-commit) or `<txnId>:expiry`. They are deduped with an `RSetCache` holding the task ID until it fires. Implementation (ticket 21): each INFLIGHT row with a date writes an `INFLIGHT_TIMER` outbox event in its own transaction; the relay puts the timer on its own delay ZSET `ledger:q:inflight-delayed` (mover `inflight-delayed`), deduped by the RSetCache `ledger:q:inflight-expiry:scheduled`. A fired timer settles the remainder through the manual commit/void path (action lock, deterministic child reference `<leg>_<void|commit>_timer`) and steps back while a queued manual action is pending. The sweeper rebuilds lost timers with `InflightTimerRecovery`.
- **Durability:** delayed tasks are also recorded in Postgres (`scheduled_for` or `inflight_*_date` columns). A **sweeper** job runs every 1 m and re-enqueues anything overdue by more than `scheduled-grace` (2 m) that has no child. Redis loss therefore never drops a scheduled action.

## 6. Stuck-transaction recovery
Port of `queue_recovery.go`.
- A leader-elected job runs every `recovery.interval` (default 30 m) with `stuck-threshold` 2 h, `batch` 100 and `max-attempts` 3.
- **Query:**
```sql
SELECT * FROM ledger.transactions t
WHERE t.status = 'QUEUED' AND t.created_at < now() - :threshold
  AND NOT EXISTS (SELECT 1 FROM ledger.transactions c WHERE c.parent_transaction = t.transaction_id)
ORDER BY t.created_at LIMIT :batch
```
- **Replay** goes through the normal executor. Reject on zero amount, too many attempts, a failed atomic batch, or an exceeded overdraft limit. "Reference already used" counts as done.
- Attempts are tracked in `meta_data.recovery_attempts`, `recovery_status` and `recovery_last_attempt`. A `meta_data` update is allowed by the immutability trigger.
- **Manual trigger:** `POST /transactions/recover?threshold=5m`. The minimum threshold is 2 m. Returns `{recovered, threshold}`.

## 7. Backpressure
Port of `queue_backpressure.go`. Checked before each enqueue; the result is cached for `check-interval` (500 ms).
- Reject if Redis `used_memory / maxmemory ≥ memory-percent` (85 %).
- Reject if `max-pending-tasks > 0` and Σ pending + delayed + retry across transaction queues ≥ that limit.
- **Fail-open:** if the check itself errors, the request proceeds (log and count it).
- On rejection → 503 `QUEUE_BACKPRESSURE`. The QUEUED row is **not** written, because the check runs before persisting.

## 8. Transactional outbox relay (D-2)
- **Claim** (port of `database/lineage.go:279-380`):
```sql
WITH claimed AS (
  SELECT id FROM ledger.outbox_events
  WHERE status IN ('pending','processing') AND next_attempt_at <= now()
    AND (locked_until IS NULL OR locked_until < now()) AND attempts < max_attempts
  ORDER BY id LIMIT :batch FOR UPDATE SKIP LOCKED)
UPDATE ledger.outbox_events o SET status='processing', locked_until = now() + :lease
FROM claimed WHERE o.id = claimed.id RETURNING o.*;
```
  Poll every 1 s, batch 100, lease 30 s. The relay runs as `ledger_app`, like the rest of the application.
- **Dispatch by `event_type`:**
  - `ENQUEUE` publishes to Redisson.
  - `INDEX` publishes to the index queue (`ledger:q:index`). Batches are deduped by `index:refresh:<coll>:<id>`.
  - `MONITOR_EVAL` evaluates balance monitors (08 §3).
  - `WEBHOOK` and `HOOK` were removed by jledger ticket 03 (D-103.1/D-103.2); V103.1 deleted their rows.
- **On success:** `completed`, `processed_at = now()`.
- **On failure:** `attempts + 1`, `next_attempt_at = now() + backoff(attempts)`, `last_error`. When `attempts = max_attempts`, the row becomes `failed`, is counted, and an alert fires.
- **Ordering:** events for the same aggregate are dispatched in `id` order. The relay processes them per `aggregate_id` and keeps that order within a batch.

## 9. Thread model
- `spring.threads.virtual.enabled=true`. HTTP handlers, queue consumers and outbox dispatchers run on virtual threads.
- Bounded concurrency comes from semaphores, mirroring Jblink:
  - async bulk, 100 per node (`transaction.go:38`)
  - concurrent queued saves, 20 (`transaction.go:44`)
  - monitor evaluation, 32 (`transaction.go:48`)
  - bulk inflight workers, 4–16
- JDBC pool (HikariCP) `maximum-pool-size` defaults to 50. **Virtual threads MUST NOT outnumber the pool without a guard**, so every DB-bound executor is gated by a semaphore sized to the pool.
- Avoid `synchronized` around blocking I/O on virtual threads. Use `ReentrantLock`, although JDK 24+ removed most pinning.
