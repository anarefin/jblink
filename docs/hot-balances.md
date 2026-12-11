# Hot balances (sharded credits and debits)

Jledger ticket 14, D-114 (spec Q12, Phase 4 items 1-3 and 7).

A **hot balance** is a balance that many postings hit at the same moment: a fee pool, a big
merchant, a settlement account. An ordinary balance is one row, and every posting locks it, so
postings to it run one after another. A hot balance spreads its amounts over a fixed number of
hidden **shards**, so postings to different shards run side by side.

## Creating one

```http
POST /balances
{ "ledger_id": "ldg_…", "currency": "USD", "precision": 100, "hot": { "shard_count": 32 } }
```

- `shard_count` must be 8, 16, 32 or 64. `"hot": {}` means 32. Leave `hot` out for an ordinary
  balance.
- Any other value (7, 0, 128, 32.5, a huge number) answers **400 `BAL_VALIDATION_ERROR`** with the
  message under `errors.hot`: `hot.shard_count must be one of 8, 16, 32, 64`.
- The response carries `shard_count`. An ordinary balance has no `shard_count` field.
- `shard_count` is immutable: trigger `balances_guard_shard_count` (V114.1) refuses any change once
  it is set. Turning an existing balance hot is ticket 15.

## What callers see

Nothing changes for readers. Every read returns the **aggregate**: the balance row plus the sum of
its shards, computed in one SQL statement, so a read never mixes shard states from different
moments. That covers `GET /balances/{id}`, the list and filter endpoints (filters on amounts compare
the aggregate), balance-at-time, snapshots, inflight amounts and every internal reader (funds check,
monitors, previews). Shards are never returned. `version` is the row's version plus the number of
shard writes, so it still rises with every posting.

## How postings are placed

Let `n = shard_count` and `h = hash(transaction_id) % n` (CRC-32 of the id).

| Posting | Shard |
|---|---|
| Credit, inflight credit | shard `h` |
| Debit, inflight debit | shard `h` if it holds enough on its own; else shard `h + 1`; else the **slow path** |
| Commit or void of a hold | shard `h` or `h + 1` if that shard holds the hold's amount; else the slow path |

The **slow path** locks every shard of the balance in shard order (`SELECT … ORDER BY shard_no FOR
UPDATE`) and spreads the change: debits drain the shards' available amounts starting at `h`,
wrapping around; commits and voids take the inflight amount from the shards that hold it. Only when
every shard is drained does the rest go negative, on shard `h`, which is how an allowed overdraft
lands.

**Funds and overdraft are always checked on the aggregate**, never on one shard: the funds check
reads the aggregate, and a debit that a single shard cannot cover falls through to the slow path,
which draws on all shards.

## Locks and deadlock freedom

- **Redis** (performance layer): `HotBalanceLocks` gives every writer of a hot balance the same
  keys: `ledger:{tenant}:lock:balance:{id}` for an ordinary balance and
  `ledger:{tenant}:lock:balance:{id}:shard:{h}` for a hot one, where `h` is the shard the writer
  starts on. Sync and worker postings (`TransactionApplier`) and hold commits/voids
  (`InflightServiceImpl`) use it; keys are sorted, so every writer takes them in one order.
- **No coalescing**: a queued batch that touches a hot balance is not coalesced
  (`QueuedBatchApplier` skips it, `QueuedBatchWriter` refuses it). A batch writes one combined
  change per balance under its most permissive floor; on shards, with no row version to re-check,
  that could let a stale in-memory funds check pass a concurrent debit. Each queued transaction is
  applied alone instead, with its own floor. Sharding already removes the row bottleneck that
  coalescing exists for.
- **Postgres** (final guard): a fast try runs inside a savepoint and is rolled back when the shard
  cannot take the change (Postgres would otherwise keep the lock of a row it rejected on re-check),
  so a writer never waits for a shard while holding another shard of the same balance; the slow
  path locks all shards in shard order and writes each changed shard with a version check (zero
  rows is a retryable `GEN_CONFLICT`). Balances are written in balance id order, as before. Every
  writer declares its own transaction's floor before writing, so ticket 07's trigger checks it.

## The floor on the aggregate (ticket 07)

Trigger `balance_shards_guard_floor` (V114.1) extends ticket 07's `balances_guard_floor` to shards.
When a shard write leaves that shard's available (`balance - inflight_debit_balance`) below 0 and
lower than before, the trigger locks all the balance's shards and requires the **sum of the
negative parts** of the shards (and the row) to stay at or above the floor declared in
`jblink.balance_floors` (0 by default, `-overdraft_limit`, or none). A shard that stays at or above 0
cannot lower that sum, and the aggregate is never below it, so the aggregate can never pass the
floor, even when concurrent writers each hold a different shard. A refusal maps to
`TXN_INSUFFICIENT_FUNDS`, as for ordinary balances.

## Schema (V114.1)

```
balances.shard_count   INTEGER NULL, CHECK IN (8,16,32,64), immutable once set
balance_shards(tenant_id, balance_id, shard_no, balance, credit_balance, debit_balance,
               inflight_balance, inflight_credit_balance, inflight_debit_balance, version)
ledger.shard_sum(balance_id, component)   STABLE: one statement, one snapshot
ledger.balances_aggregate                 view used by native reads (security_invoker, RLS)
```

Shard rows are created by trigger `balances_create_shards` with the balance and carry the same
BAL-1..3 checks as balances, under the same RLS.

## Known limits

- Monitor evaluation (`MONITOR_EVAL`) of a hot balance carries the aggregate as the writer saw it;
  concurrent postings may evaluate against the same `version`, so the dedup key also names the
  transaction.
- Shard skew is not rebalanced yet: that is ticket 15's rebalancer. A skewed hot balance still works,
  its debits just take the slow path more often.
- The invariant checker of ticket 08 does not exist yet; the hot-balance property tests
  (`ShardAllocationTest`, `HotBalanceIT`) check the same invariants (aggregate = sum of postings,
  floor never breached across shards).

Try it: Postman folder 21 creates a hot balance, posts 10 credits in parallel and reads the
aggregate.
