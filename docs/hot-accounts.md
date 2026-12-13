# Hot accounts (queue, lock, batch, hot lane)

A **hot account** is a balance that many transactions need at the same time: a fee account, a big
merchant, a payroll account. Every transaction that touches it takes the same lock, so they wait
for each other.

This page explains how Jblink keeps that fast on the **queued path**. It follows the design of the
upstream ledger that Jblink re-implements, and uses Jblink's names, settings and classes. The
original design, with the upstream source links, is kept in
[reference/managing-hot-accounts.md](../reference/managing-hot-accounts.md). Where Jblink does
something different, the [deviations table](#13-deviations-from-the-upstream-design) says so.

There is a second, separate tool for hot accounts: **sharding** one balance into hidden sub-balances.
It is described in [hot-balances.md](hot-balances.md). See
[sharding vs hot lane](#sharding-vs-hot-lane-when-to-use-which) for when to use which.

**Words used here** (see also [GLOSSARY.md](../GLOSSARY.md))

| Term | Meaning |
|---|---|
| Parent | The saved request, status `QUEUED`. It never changes status |
| Queue copy | The result row the worker writes: `APPLIED`, `INFLIGHT`, `REJECTED` or `VOID`. Its reference is `<parent reference>_q`. The upstream design calls it the *child* |
| Task | The Redis stream message a worker processes. It becomes the queue copy |
| Leader | The task a worker picked up |
| Sibling | Another waiting parent that can be applied in the same batch as the leader |
| Pair | One source, one destination and one currency |
| Lane | Where a task waits: its partition (`normal`) or the hot lane (`hot`) |

## 1. How it works

Jblink keeps one row per balance and makes each lock do more work:

1. **Queue:** save the request, answer the caller, apply it in the background.
2. **Route by source:** all debits of one balance go to the same partition stream.
3. **Lock:** take a Redis lock on every balance involved, all or nothing.
4. **Batch (coalescing):** under one lock and one commit, apply up to 1,000 waiting transactions.
   This is the main throughput gain.
5. **Version check:** the database refuses a write based on stale data.
6. **Hot lane (optional):** a pair that keeps failing to get its lock gets its own stream.

```mermaid
flowchart TD
    A[POST /transactions] --> B{Backpressure or no save slot?}
    B -- yes --> X[503 QUEUE_BACKPRESSURE, nothing saved]
    B -- no --> C[Resolve balances, choose lane]
    C --> D[Save QUEUED parent + ENQUEUE outbox row, one commit]
    D --> E[Outbox adds task to ledger:q:txn:p or ledger:q:txn:hot]
    E --> F[Partition consumer picks up leader]
    F --> G{Waiting siblings?}
    G -- yes --> H[Lock all balances, apply batch, commit once]
    G -- no --> I[Lock two balances, apply one, commit]
    H -- batch error, not a lock timeout --> I
    H --> J[Queue copies saved]
    I -- succeeds --> J
    I -- fails --> K[Retry, or save REJECTED queue copy]
    H -- lock timeout --> K
```

## 2. Data model

### Balance
One row in `balances`. Amounts are integers in minor units (`credit_balance`, `debit_balance`,
`balance`, and the `inflight_*` three). `version` goes up by 1 on every write. See
[02-data-model](java-ledger-spec/02-data-model.md).

### Transaction
| Field | Rule |
|---|---|
| `transaction_id`, `parent_transaction` | The queue copy points to its parent |
| `source`, `destination`, `currency`, `precise_amount` | The money movement |
| `reference` | **Unique.** The idempotency guard |
| `status` | `QUEUED`, `SCHEDULED`, `APPLIED`, `INFLIGHT`, `REJECTED`, `VOID`, … |
| `created_at` | Orders siblings inside a batch |
| `inflight`, `atomic`, `allow_overdraft`, `overdraft_limit` | Real columns (D-9), also mirrored into `meta_data` |
| `meta_data` | JSON. Holds the mirrored flags and `queue_lane` |

### Parent and queue copy
- A parent stays `QUEUED` forever. The outcome is a new queue copy row.
- The copy's reference is `<parent reference>_q`. Two attempts at one parent collide on the unique
  index, so only one is ever applied.
- **A parent is processed when a queue copy in `APPLIED`, `INFLIGHT`, `REJECTED` or `VOID`
  exists.** Never test the parent's status. Every query uses this one rule: the shared
  "not processed" predicate in `ledger-persistence`
  ([repository package](../ledger-persistence/src/main/java/com/jblink/ledger/persistence/repository/)),
  used by the task reader, coalescing, the hot-lane pending count and recovery.

### Server-owned `meta_data` keys
[ServerOwnedFlags](../ledger-service/src/main/java/com/jblink/ledger/service/domain/ServerOwnedFlags.java)
writes these keys itself and drops any value the caller sent:

- `inflight`, `atomic`, `allow_overdraft`, `overdraft_limit`: mirrors of the columns. The worker reads
  the columns, so a lost `meta_data` key can never turn a limited overdraft into an unlimited one.
- `queue_lane`: `normal` or `hot`, chosen at accept time (section 3).
- `QUEUED_PARENT_TRANSACTION`: the queue copy's link to its parent.
- `jblink_rejection_reason`: on a `REJECTED` copy, the reason in words.

## 3. Accepting a transaction

[QueuedTransactionAcceptor](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedTransactionAcceptor.java),
[QueuedTransactionWriter](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedTransactionWriter.java)

```
accept(txn):
  if reference already used:            replay the stored row (same body)
                                         or 409 TXN_IDEMPOTENCY_MISMATCH (different body)
  resolve "@name" source/destination     # created if missing
  admission check                        # 503 QUEUE_BACKPRESSURE, nothing saved
  take a save slot (wait up to 2s)       # 503 QUEUE_BACKPRESSURE, reason=save_slots
  lane = resolve_lane(source, destination, currency)    # section 9
  txn.meta_data.queue_lane = lane
  in one database transaction:
    INSERT the QUEUED parent
    INSERT an ENQUEUE outbox row (carries the queue copy id and the lane)
  release the save slot
  return 201 QUEUED
```

- The parent and its outbox row commit together, so a saved parent always gets its task
  (see deviation "outbox"). The outbox relay adds the task to Redis after the commit
  ([TransactionEnqueueDispatcher](../ledger-queue/src/main/java/com/jblink/ledger/queue/producer/TransactionEnqueueDispatcher.java)).
- The lane is chosen **before** the insert, so the transaction does not count itself as pending.
- Each process runs at most 20 saves at once (`ledger.queue.max-concurrent-saves`). A request that
  cannot get a slot within `ledger.queue.save-wait-timeout` (2s) gets 503 and nothing is saved.
- A split transaction saves one parent and one task per leg; every leg gets the same `queue_lane`.
  After that, each leg is an ordinary transaction.
- A scheduled transaction (`scheduled_for`) waits in `ledger:q:delayed` and is moved to its
  partition when due.

### Choosing the queue
[Partitions](../ledger-service/src/main/java/com/jblink/ledger/service/domain/Partitions.java),
[QueueLaneRouter](../ledger-queue/src/main/java/com/jblink/ledger/queue/producer/QueueLaneRouter.java)

```
queue_for(task):
  if hot lane enabled and meta_data.queue_lane == "hot": return "ledger:q:txn:hot"
  return "ledger:q:txn:" + (fnv1a_32(source) mod number-of-queues + 1)
```

The dispatcher routes on the **saved** lane; it does not choose again. If the hot lane was switched
off in between, the task goes to its partition. Hash the resolved source balance ID as UTF-8:

| Source | FNV-1a 32-bit | Stream |
|---|---|---|
| `bln_source` | 2508076805 | `ledger:q:txn:6` |
| `bln_merchant_001` | 1955644932 | `ledger:q:txn:13` |
| `bln_payroll` | 3021785537 | `ledger:q:txn:18` |

Debits from one balance share a partition. Credits to one balance arrive from many partitions.
Drain the queues before changing `number-of-queues`.

### Backpressure
[EnqueueAdmission](../ledger-service/src/main/java/com/jblink/ledger/service/impl/EnqueueAdmission.java),
[RedisQueueBackpressure](../ledger-queue/src/main/java/com/jblink/ledger/queue/producer/RedisQueueBackpressure.java)

A queued request gets 503 `QUEUE_BACKPRESSURE`, with nothing saved, when:

| Reason tag | When |
|---|---|
| `memory` | Redis `used_memory / maxmemory` is at least 85%. Skipped when `maxmemory` is 0 |
| `pending_tasks` | `max-pending-tasks > 0` and the entries waiting in all partition streams, their retry streams, the hot lane, `ledger:q:delayed` and the retry delay set reach it |
| `pending_quota` | `ledger.admission.max-pending > 0` and the unprocessed `QUEUED` rows reach it |
| `save_slots` | No save slot free within `save-wait-timeout` |

The Redis verdict is cached for 500ms. If the check itself fails, the request is **allowed**
(counted in `ledger.queue.backpressure.check.errors.total`).

## 4. Locking

[BalanceLocker](../ledger-service/src/main/java/com/jblink/ledger/service/lock/BalanceLocker.java)
(the port),
[RedisBalanceLocker](../ledger-queue/src/main/java/com/jblink/ledger/queue/lock/RedisBalanceLocker.java)
(the Redis implementation; it replaces the old `RedissonBalanceLocker`), decision in
[ADR 0007](adr/0007-all-or-nothing-balance-lock.md).

```
lock_all(keys):                               # lease lock-duration (5m), wait lock-wait-timeout (3s)
  keys  = sort(distinct(non_empty(keys)))     # ledger:lock:balance:{id}[:shard:{h}]
  token = random UUID
  for attempt = 0, 1, 2, ... until the 3s deadline:
    one Lua script: SET key token NX PX lease, for each key in order;
                    if one is taken, delete the keys taken in this attempt (reverse order)
    if all taken: return token
    if the error was not "already held": raise it
    sleep random(1ms, min(5ms * 2^attempt, 100ms)), never past the deadline
  return null                                  # lock timeout
```

Release deletes each key only if it still holds this token:

```lua
if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end
```

- Keys are sorted, so A→B and B→A cannot deadlock. A caller never holds some keys while waiting
  for others.
- One script per attempt, not one round trip per key: a 1,000-transaction batch with 2,000 keys
  costs one call per attempt.
- Release runs on its own and catches errors, so a cancelled or interrupted request still releases.
  A key that is gone or owned by someone else is counted in `ledger.lock.release.lost.total`.
- The lock is not extended while working. If the lease runs out, the version check (section 7) and
  the database floor guard protect the data.
- Key names come from
  [BalanceLockKeys](../ledger-service/src/main/java/com/jblink/ledger/service/domain/BalanceLockKeys.java)
  and, for sharded balances,
  [HotBalanceLocks](../ledger-service/src/main/java/com/jblink/ledger/service/impl/HotBalanceLocks.java).
- The keys are plain strings (they were Redisson hashes). Restart all instances together when
  upgrading; a mixed old and new cluster only contends (`WRONGTYPE` counts as "held"), it never
  breaks.
- Leader-election and job locks (`ledger:lock:job:*`) and partition leases stay on Redisson.
- A `skip_queue` request that cannot get its locks in 3s answers 423 `GEN_RESOURCE_LOCKED` with
  `Retry-After: 1`.

## 5. Processing a task

[PartitionConsumer](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/PartitionConsumer.java),
[QueuedTransactionProcessorImpl](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedTransactionProcessorImpl.java)

Each partition has **one** consumer in the whole cluster (D-4). An instance leases at most
`ceil(N / instances) + 1` partitions (`ledger:lease:txn:{p}`) and runs one virtual-thread consumer
per lease ([PartitionWorker](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/PartitionWorker.java)).
It takes one message at a time and acknowledges it only after the outcome is committed.

```
process(task, is_hot):
  parent = re-read from Postgres
  if parent is processed:                      return DONE
  if coalescing off and not is_hot:            return single(task)
  if batch-size < 2:                           return single(task)
  if not eligible(parent):                     return single(task)
  outcome = try_batch(task, parent)            # section 6
  if outcome:                                  return outcome
  return single(task)
```

**Eligible** means: status `QUEUED`, no parent of its own, not `atomic`, not scheduled, source and
destination set, amount above zero.

### Processing one transaction
[TransactionApplier](../ledger-service/src/main/java/com/jblink/ledger/service/impl/TransactionApplier.java)

```
single(task):
  lock_all([source, destination])               # timeout: lock contention error
    if <ref>_q already exists: DONE (already processed)
    load both balances                          # after locking, never before
    funds and overdraft check                   # section 8
    in one database transaction:
      update both balances with the version check
      insert the queue copy
      insert its ledger event and outbox rows
  unlock
```

## 6. Batching (coalescing)

### Finding siblings
[QueuedBatchReader](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedBatchReader.java),
[CoalescingRepository](../ledger-persistence/src/main/java/com/jblink/ledger/persistence/repository/CoalescingRepository.java)

Try three scopes in order and keep the first that finds any sibling:

| Order | Scope | Helps |
|---|---|---|
| 1 | Same source **and** destination | One busy pair |
| 2 | Same source | Balances that pay out |
| 3 | Same destination | Balances that receive |

Siblings are unprocessed `QUEUED` parents in the leader's currency, not atomic, not scheduled and
not split legs, oldest first, up to `batch-size - 1` (default 1,000, maximum 10,000). The search
ignores lanes, so a hot task can pick up normal-lane siblings. A batch that touches a **sharded**
balance is not coalesced; each transaction is applied alone (see [hot-balances.md](hot-balances.md)).

### Applying the batch
[QueuedBatchApplier](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedBatchApplier.java),
[QueuedBatchWriter](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedBatchWriter.java)

```
try_batch(task, parent):
  siblings = find_siblings(parent)
  if none:                                       return nothing      # single path
  lock_all(every source and destination)
    if lock timeout and only the leader's pair:  raise lock contention (no second wait)
    if lock timeout over other pairs too:        return nothing      # single path
  in one database transaction:
    if the leader is processed now:              return DONE
    keep, per source, only the next pending rows (no sibling overtakes an older one)
    check every reference in one query
    apply the leader, then each sibling, to shared in-memory balances, in order
      a failing sibling: rejected on its own, or left QUEUED for its own task
    update every balance once, with the version check (chunked)
    insert every queue copy, ledger event and outbox row
  unlock
  return APPLIED
```

- Every transaction sees the effect of the ones before it, because they share the in-memory
  balances.
- The "already processed" check runs again **under the lock**: another worker may have applied the
  leader while this one waited.
- **A failing sibling does not roll back the batch.** If its own first try would be rejected
  (insufficient funds, overdraft limit, validation), it gets a `REJECTED` copy in the batch. If it
  would be retried, it stays `QUEUED` for its own task, and later siblings of the same source are
  left too, to keep order
  ([ClassifiedSiblingFailures](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/ClassifiedSiblingFailures.java)).
- A failure of the **leader**, or of the batch itself (stale version, duplicate reference), rolls
  everything back and the leader is applied alone.
- A **lock timeout** on a batch that locks only the leader's own two balances is not followed by
  a second wait on the single path. It is one lock contention, handled by the retry policy
  (section 10). When the batch also locks other pairs' balances (source or destination scope),
  the busy key may be a sibling's, so the leader falls back to the single path instead: it is not
  failed, and its pair is not charged a contention, for someone else's busy balance.
- An interrupted lock wait (a worker shutting down) is not contention: the leader falls back to
  the single path.
- An applied sibling still has a task in its stream. When that task runs, it finds its copy and
  finishes without doing anything.
- Hot-lane tasks batch even when `enable-coalescing` is off. `batch-size` below 2 still turns
  batching off for everyone. A row saved with `queue_lane=hot` counts as hot only while the hot
  lane is on, so turning off both the hot lane and coalescing stops every batch.

### Batch balance update
`CoalescingRepository.updateBalances` writes each balance once with
`UPDATE … FROM (VALUES …) WHERE b.version = v.expected_version`. A missing row in the result is a
conflict: the batch rolls back.

## 7. Version check

[BalanceWriteRepository](../ledger-persistence/src/main/java/com/jblink/ledger/persistence/repository/BalanceWriteRepository.java)
is the only writer of balance amounts:

```sql
UPDATE balances SET ..., version = version + 1
WHERE balance_id = :id AND version = :version_loaded;
```

No row changed means another writer got there first: retryable `GEN_CONFLICT`. `currency` and the
other key columns are never in `SET`, so the row lock stays weak and does not deadlock with
transaction inserts. A trigger (`balances_guard_floor`) also refuses any write that takes a balance
below its declared floor.

## 8. Applying money

[FundsCheck](../ledger-service/src/main/java/com/jblink/ledger/service/domain/FundsCheck.java),
[QueuedDebits](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedDebits.java)

```
available = source.balance - source.inflight_debit_balance
if enable-queued-checks: available -= other pending queued debits of the source   # never itself
if allow_overdraft and overdraft_limit == 0:  pass       # unlimited
else if available >= amount:                  pass
else if overdraft_limit > 0:
     if available - amount < -limit:          TXN_INSUFFICIENT_FUNDS "transaction exceeds overdraft limit"
else:                                         TXN_INSUFFICIENT_FUNDS "insufficient funds in source balance"
then add amount to source debit (or inflight debit) and destination credit (or inflight credit)
```

A `skip_queue` transaction always subtracts the queued debits (D-14).

## 9. Hot lane

[HotPairs](../ledger-queue/src/main/java/com/jblink/ledger/queue/hotlane/HotPairs.java),
[HotPairRouter](../ledger-queue/src/main/java/com/jblink/ledger/queue/hotlane/HotPairRouter.java),
[HotPairContention](../ledger-queue/src/main/java/com/jblink/ledger/queue/hotlane/HotPairContention.java),
[HotLaneWorker](../ledger-queue/src/main/java/com/jblink/ledger/queue/hotlane/HotLaneWorker.java).
The router is reached from the service layer through a `QueueLaneResolver` interface in
[ledger-service](../ledger-service/src/main/java/com/jblink/ledger/service/); without the hot lane a
no-op resolver always answers `normal`.

The hot lane is **off by default** (`ledger.queue.hot-lane.enabled`). It moves a pair that keeps
failing to get its lock into the stream `ledger:q:txn:hot`. One consumer in the whole cluster reads
it: the holder of the lease `ledger:lease:txn:hot`. Its retries use `ledger:q:txn:hot:retry`.

### Redis keys
`pair = source + "|" + destination + "|" + UPPERCASE(currency)`

| Key | Value | Expires |
|---|---|---|
| `ledger:hot:contention:{pair}` | Number of lock failures | `pair-ttl` (5m) |
| `ledger:hot:activity:{pair}` | `1` if there was a recent failure | `pair-ttl` |
| `ledger:hot:state:{pair}` | `promoting`, `hot` or `cooling_down`. Missing means `normal` | 4 × `pair-ttl` (20m) |

### When a lock cannot be acquired
```
record_contention(pair):
  atomically: INCR contention; EXPIRE contention pair-ttl; SET activity 1 EX pair-ttl
  if contention < lock-contention-threshold (3): return
  if state is normal: SET state promoting EX 4 × pair-ttl
  else:               EXPIRE state 4 × pair-ttl
```

Only lock timeouts count, one per attempt, on the single and the batch path alike. A batch counts
its leader's pair. A Redis error here is logged; the task's retry goes on.

### Choosing the lane for a new transaction
"Pending" counts unprocessed `QUEUED` parents of this pair **saved with that lane**
(`COALESCE(meta_data->>'queue_lane', 'normal') = :lane`).

| Current state | Condition | New state | Lane |
|---|---|---|---|
| normal | – | normal | normal |
| promoting | Normal-lane parents pending | promoting | normal |
| promoting | None pending | **hot** (also set activity) | hot |
| hot | Activity key exists | hot | hot |
| hot | No activity, hot-lane parents pending | **cooling_down** | hot |
| hot | No activity, none pending | **normal** (delete all 3 keys) | normal |
| cooling_down | Hot-lane parents pending | cooling_down | hot |
| cooling_down | None pending | **normal** (delete all 3 keys) | normal |

- A pair switches only when none of its **committed** rows is still waiting on the lane it leaves.
- **Order is not guaranteed while the hot lane is on**
  ([ADR 0008](adr/0008-hot-lane-ordering.md)). The hot lane moves one pair, so a source's other
  pairs run beside it on the partition. Two concurrent requests of one pair can also be saved on
  different lanes. This can change which of two competing debits is rejected. It can never
  overspend: every posting still takes the balance locks and passes the version check.
- If Redis or the count fails, the lane is `normal`. The transaction is never rejected for it.
- `ledger.hotpairs.lane.routed.total{lane}` counts each task put on its stream, `normal` and `hot`,
  while the hot lane is on. A request that is refused or rolled back is not counted.

## 10. Failures and recovery

### What the worker does
[RetryRejectPolicy](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/RetryRejectPolicy.java),
[FailureClassifier](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/FailureClassifier.java)

| Error | Action |
|---|---|
| Reference already used | Done. It was already processed |
| Insufficient funds | Reject. With `insufficient-fund-retries`, retry first |
| Overdraft limit, currency or precision mismatch, validation, zero amount | Reject |
| Lock not acquired | Retry. With `reject-lock-contention-immediately`, reject |
| Version conflict (`GEN_CONFLICT`) | Retry, never rejected at once |
| Anything else | Retry |

A task gets 1 try plus up to `max-retry-attempts` (5) retries, then it is rejected. Retries happen
first in place (`partition-retry-inline-max`, 3, about 100ms apart, doubling), then the task is
parked with exponential backoff and jitter (1s to 5m) and moved to the partition's retry stream
`ledger:q:txn:{p}:retry` when due
([RetryStream](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/RetryStream.java)).
The main stream moves on meanwhile ([ADR 0002](adr/0002-partition-retry-queue-trades-order-for-liveness.md)).

**Reject** means: insert a `REJECTED` queue copy with the reason in
`meta_data.jblink_rejection_reason`, change no balance, and write a `transaction.rejected` event to
`ledger_events`.

Messages no worker can ever process (unreadable entry, no queued parent, a rejection that keeps
failing) go to the dead-letter stream `ledger:q:dlq`
([DeadLetterQueue](../ledger-queue/src/main/java/com/jblink/ledger/queue/consumer/DeadLetterQueue.java)).
Nothing reads it automatically.

### Recovering stuck transactions
[QueuedTransactionRecoveryImpl](../ledger-service/src/main/java/com/jblink/ledger/service/impl/QueuedTransactionRecoveryImpl.java)

Because the outbox makes a lost task rare, recovery is a safety net (for example after Redis lost
data). Every `ledger.recovery.interval` (30m), one worker (`ledger:lock:job:recovery`) takes up to
100 of the oldest unprocessed `QUEUED` parents older than 2h. For each, in turn:

1. If the amount is zero, or this would be attempt `max-attempts + 1` (the 4th), reject it.
2. If it belongs to a failed atomic batch, reject it.
3. Otherwise run it through the worker's processor with a fresh copy id, using the lane saved in
   `meta_data.queue_lane`.
4. A used reference counts as done. An exceeded overdraft limit is rejected. Any other error is
   saved in `meta_data.recovery_attempts` and left for the next pass.

`POST /transactions/recover?threshold=` runs it on demand (minimum 2m).

## 11. Examples

Amounts are in minor units. `QueuedCoalescingIT` runs all three.

### A balance that receives
Three customers each pay 1,000 to a merchant with a balance of 0. The tasks may sit in three
different partitions.

| Step | Merchant balance |
|---|---|
| Task 1 finds no sibling by pair or source, then tasks 2 and 3 by destination. One lock, one commit | **3,000** |
| Tasks 2 and 3 find their copies and finish | 3,000 |

### A balance that pays out
Payroll has 10,000 and pays 1,000 to each of three employees. All three tasks are in one partition.

| Step | Payroll balance |
|---|---|
| Task 1 finds tasks 2 and 3 by source. Funds are checked in order: 10,000, then 9,000, then 8,000 | **7,000** |
| Tasks 2 and 3 find their copies and finish | 7,000 |

### A payout without enough funds
Payroll has 10,000 and pays 3,000, 9,000 and 2,000.

| Step | Payroll balance |
|---|---|
| Task 1 batches all three. 3,000 applies (7,000 left). 9,000 fails insufficient funds and gets its own `REJECTED` copy. 2,000 applies. One commit | **5,000** |
| Tasks 2 and 3 find their copies and finish | 5,000 |

The upstream design rolls back the whole batch here and gets the same final balance in three
steps; Jblink keeps the batch.

### Advice
- Send hot-account traffic through the queue. `skip_queue` transactions are never batched; each
  waits up to 3s for the lock, then gets 423 `GEN_RESOURCE_LOCKED`.
- If you allow overdraft on a paying balance, set an explicit `overdraft_limit`. A limit of 0 is
  unlimited.
- When many different customers pay one balance, shard the balance.
- Leave the hot lane off unless a load test shows that it helps you. One pair's queued tasks already
  run one at a time on their partition, so they do not compete with each other.

### Sharding vs hot lane: when to use which

| | Sharding ([hot-balances.md](hot-balances.md)) | Hot lane (this page) |
|---|---|---|
| What it changes | One balance becomes 8–64 hidden shards | One pair's tasks move to their own stream |
| Fixes | Many writers on **one balance**, from many sources | One **pair** that keeps losing its lock |
| Works for `skip_queue` | Yes | No, queued only |
| Batching | Off for that balance (each posting alone) | On, even when coalescing is off |
| Order per source | Kept | **Not kept** while it is on (ADR 0008) |
| Switched on | Per balance (`"hot": {…}` or `POST /balances/{id}/shard`), permanent | Cluster-wide setting, pairs move in and out on their own |
| Typical use | Fee pool, big merchant, settlement account | Experimental: one pair that keeps losing its lock to other writers and holds up its partition |

Start with the queue and coalescing (on by default). Shard a balance when it stays the bottleneck
across many pairs. Treat the hot lane as experimental.

## 12. Settings

| Property | Environment variable | Default |
|---|---|---|
| `ledger.queue.number-of-queues` | `JBLINK_QUEUE_NUMBER_OF_QUEUES` | 20 |
| `ledger.queue.max-concurrent-saves` | `JBLINK_QUEUE_MAX_CONCURRENT_SAVES` | 20 per process |
| `ledger.queue.save-wait-timeout` | `JBLINK_QUEUE_SAVE_WAIT_TIMEOUT` | 2s |
| `ledger.queue.max-retry-attempts` | `JBLINK_QUEUE_MAX_RETRY_ATTEMPTS` | 5 (0 = never reject) |
| `ledger.queue.insufficient-fund-retries` | `JBLINK_QUEUE_INSUFFICIENT_FUND_RETRIES` | false |
| `ledger.queue.reject-lock-contention-immediately` | `JBLINK_QUEUE_REJECT_LOCK_CONTENTION_IMMEDIATELY` | false |
| `ledger.queue.partition-retry-inline-max` | – | 3 |
| `ledger.queue.retry-base-delay` / `retry-max-delay` | – | 1s / 5m |
| `ledger.queue.hot-lane.enabled` | `JBLINK_QUEUE_ENABLE_HOT_LANE` | false |
| `ledger.queue.hot-lane.queue-name` | `JBLINK_QUEUE_HOT_QUEUE_NAME` | `ledger:q:txn:hot` |
| `ledger.queue.hot-lane.concurrency` | `JBLINK_QUEUE_HOT_QUEUE_CONCURRENCY` | 1 cluster-wide (only 1 is accepted) |
| `ledger.queue.hot-lane.pair-ttl` | `JBLINK_QUEUE_HOT_PAIR_TTL` | 5m (a real duration) |
| `ledger.queue.hot-lane.lock-contention-threshold` | `JBLINK_QUEUE_HOT_PAIR_LOCK_CONTENTION_THRESHOLD` | 3 |
| `ledger.queue.backpressure.enabled` | `JBLINK_QUEUE_ENABLE_BACKPRESSURE` | true |
| `ledger.queue.backpressure.memory-percent` | `JBLINK_QUEUE_BACKPRESSURE_MEMORY_PERCENT` | 85 |
| `ledger.queue.backpressure.max-pending-tasks` | `JBLINK_QUEUE_BACKPRESSURE_MAX_PENDING_TASKS` | 0 (no limit) |
| `ledger.queue.backpressure.check-interval` | `JBLINK_QUEUE_BACKPRESSURE_CHECK_INTERVAL` | 500ms |
| `ledger.admission.max-pending` | – | 0 (no limit) |
| `ledger.transaction.batch-size` | `JBLINK_TRANSACTION_BATCH_SIZE` | 1,000 (maximum 10,000) |
| `ledger.transaction.enable-coalescing` | `JBLINK_TRANSACTION_ENABLE_COALESCING` | true (false is honoured) |
| `ledger.transaction.lock-duration` | `JBLINK_TRANSACTION_LOCK_DURATION` | 5m |
| `ledger.transaction.lock-wait-timeout` | `JBLINK_TRANSACTION_LOCK_WAIT_TIMEOUT` | 3s |
| `ledger.transaction.enable-queued-checks` | `JBLINK_TRANSACTION_ENABLE_QUEUED_CHECKS` | false |
| `ledger.transaction.disable-batch-reference-check` | `JBLINK_TRANSACTION_DISABLE_BATCH_REFERENCE_CHECK` | false |
| `ledger.recovery.interval` / `stuck-threshold` / `batch-size` / `max-attempts` | – | 30m / 2h / 100 / 3 |

There is no per-process worker count for transfers: each partition has one consumer (section 5).
All defaults are in [application.yml](../ledger-app/src/main/resources/application.yml).

## 13. Deviations from the upstream design

| # | Upstream | Jblink | Why |
|---|---|---|---|
| D-4 | Several workers read the same queues, so order is not guaranteed | One leased consumer per partition and one for the hot lane: strict FIFO per partition | A source's debits apply in the order they were accepted. Two exceptions: retries (ADR 0002) and the hot lane while it is on (ADR 0008) |
| D-9 | Flags live only in `meta_data` | `inflight`, `atomic`, `allow_overdraft`, `overdraft_limit` are columns, mirrored into `meta_data` | A lost key cannot turn a limited overdraft into an unlimited one |
| Outbox | Save, then enqueue best effort; recovery finds lost tasks | Parent and `ENQUEUE` outbox row commit together; the relay adds the task after commit | No task is lost when Redis is briefly down |
| Q13 | Webhooks (`transaction.rejected` and others) | Events in `ledger_events`, read with `GET /events` | Pull-based, ordered, replayable |
| Sharding | No sharded balances | A batch that touches a sharded balance is not coalesced | Shards have no row version to re-check a combined write against |
| Hot-lane worker | One hot-lane worker per process | One consumer cluster-wide | More than one would reorder the hot lane's own tasks |
| Failing sibling | Rolls back the whole batch | Rejected alone (or left queued if it would be retried) | Keeps the batching gain |

### Upstream quirks and their status

| # | Upstream quirk | Status in Jblink |
|---|---|---|
| 1 | With queued checks on, a waiting debit counts against itself | **Fixed.** The worker never counts the parent it applies; in a batch, only siblings still pending at that point count |
| 2 | `enable_coalescing: false` is ignored | **Fixed** (D-6). `false` turns batching off, except on the hot lane |
| 3 | `hot_pair_ttl` is multiplied by a second, giving years | **Fixed.** `pair-ttl` is a real duration (D-6) |
| 4 | One failing sibling rolls back the batch | **Different.** The sibling is rejected alone (see third example) |
| 5 | After a batch lock timeout the single path waits again (6s, two contentions) | **Fixed.** A batch lock timeout over the leader's own pair is one contention and goes straight to the retry policy; over other pairs too, the leader falls back to the single path |
| 6 | Order is not guaranteed | **Partly fixed.** Strict FIFO per partition (D-4). A task moved to its retry stream gives up its place ([ADR 0002](adr/0002-partition-retry-queue-trades-order-for-liveness.md)) |
| 7 | Several hot-lane workers with several processes | **Fixed.** One consumer cluster-wide, by lease |

## 14. Metrics

| Metric | Watch for |
|---|---|
| `ledger.hotpairs.contention.total` | A rise means queued transactions are failing to get locks |
| `ledger.hotpairs.lane.routed.total{lane}` | Tasks put on the hot lane (`hot`) against the rest (`normal`). Only counted while the hot lane is on |
| `ledger.transaction.batch.size` | Larger batches mean coalescing is working |
| `ledger.transaction.batch.total{result}` | `success`, `skipped`, `failure`. A rise in `failure` means batches fall back to the single path |
| `ledger.worker.retries.total{reason}` | Steady `lock_contention` or `optimistic_lock` retries mean a bottleneck |
| `ledger.queue.backpressure.rejected.total{queue,reason}` | Requests refused with 503 (`memory`, `pending_tasks`, `pending_quota`, `save_slots`) |
| `ledger.lock.wait` | Time spent waiting for balance locks; p99 is the contention signal |
| `ledger.lock.failed.total` | Lock timeouts |
| `ledger.lock.release.lost.total` | A lock expired before release. Should stay at 0; if not, raise `lock-duration` |
| `ledger.queue.depth{partition}` | Backlog per partition, `partition=hot` for the hot lane |
| `ledger.queue.dlq.total{partition}` | Messages sent to the dead-letter stream |

## 15. Acceptance tests

**Locking** (`RedisBalanceLockerIT`)
- [ ] Keys B, A, A are taken as A then B, once each.
- [ ] B held elsewhere: after a failed attempt, A is released.
- [ ] An interrupted or cancelled caller still releases its keys.
- [ ] A key now owned by another token survives the first owner's unlock.
- [ ] A lock that is always held times out at about 3s.
- [ ] A `WRONGTYPE` key counts as held.

**Queueing**
- [ ] The three hash examples in section 3 give the streams shown (`PartitionsTest`).
- [ ] Redis down after the parent is saved: the caller gets 201 and the transaction is applied once.
- [ ] Redis memory at 85%: 503 and nothing saved (`QueueBackpressureIT`).
- [ ] The 21st concurrent save, with every slot taken, gets 503 and its row is not saved.

**Batching** (`QueuedCoalescingIT`)
- [ ] Each example in section 11 gives the balances shown.
- [ ] Two currencies between the same balances are never in one batch.
- [ ] An `atomic` sibling is left out.
- [ ] A sibling's `overdraft_limit`, loaded from the database, still applies.
- [ ] A hot task batches when coalescing is off.
- [ ] A task whose parent is already processed changes no balance.
- [ ] A batch lock timeout gives one contention and no second wait.

**Correctness under load**
- [ ] A balance of 1,000 and 50 concurrent debits of 100 with no overdraft: exactly 10 apply and the
  balance is 0.
- [ ] A lock that expired mid-write: the late write fails its version check and no invariant breaks
  (`LockLeaseExpiryChaosIT`).
- [ ] After any load test, all balances in a currency sum to zero (`LoadTestInvariantMain`).

**Hot lane** (`HotLaneIT`)
- [ ] 3 recorded contentions make the pair `promoting`.
- [ ] Every row of the state table in section 9 gives the state and lane shown, with lane-filtered
  pending counts.
- [ ] Redis failing while the lane is chosen gives `normal`, and the transaction is accepted.
- [ ] `queue_lane` is saved on the parent and on every split leg; a caller-supplied value is dropped.
- [ ] A pair with tasks on both lanes and funds for one: one applies, one is rejected.
- [ ] Choosing a lane counts nothing; a task put on its stream counts one for its lane.

**Failures**
- [ ] A task that never gets its lock runs 6 times, then gets a `REJECTED` copy and no balance
  changes (`RetryRejectPolicyIT`).
- [ ] A stuck parent that always fails recovery is rejected on the 4th recovery attempt.
- [ ] A rejected transaction has a `REJECTED` copy and no balance changed.
