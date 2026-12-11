# Hot balances (sharded credits and debits)

Jledger tickets 14 (D-114; spec Q12, Phase 4 items 1-3 and 7) and 15 (D-115.1, D-115.2; Phase 4
items 3-4).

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
  it is set. An existing balance can be turned hot once, see below.

## Turning an existing balance hot (ticket 15, D-115.1)

```http
POST /balances/{id}/shard
{ "shard_count": 16 }
```

- Tenant admin only: the master key, or a token with role `tenant_admin`. An API key (or a scoped
  token) gets **403 `AUTH_INSUFFICIENT_PERMISSIONS`**, whatever its scopes.
- `shard_count` as for `POST /balances` (8, 16, 32, 64; absent = 32; anything else 400
  `BAL_VALIDATION_ERROR`). The answer is 200 with the balance, now showing `shard_count`.
- **409 `BAL_HAS_INFLIGHT`** while the balance holds inflight funds: commit or void them first.
  **409 `BAL_ALREADY_HOT`** if it is hot already. **404 `BAL_NOT_FOUND`** for an unknown id.
- The aggregate is unchanged: `balance`, `credit_balance` and `debit_balance` read the same before
  and after. One UPDATE sets `shard_count` and zeroes the row; trigger `balances_create_shards`
  (V115.1) creates the shards with exactly the row's old amounts, the available amount spread
  evenly (an overdrawn balance keeps its overdraft on shard 0). The append-only guard lets only
  that UPDATE lower the row's totals, and only without inflight funds.
- Locks: the conversion takes the same Redis key every posting to the (not yet hot) balance takes
  (`HotBalanceLocks`, ordinary balance key) and the row lock, and bumps the row's version, so a
  posting that loaded the balance before is refused by its version check (retryable
  `GEN_CONFLICT`) and one that loads it after writes the shards. It then drops this instance's
  cached shard count (`HotBalanceLocks.forget`). Another instance may still pick the ordinary key
  for a while; that only serializes its postings, Postgres remains the guard.

## The shard rebalancer (ticket 15, D-115.2)

Credits land wherever the hash sends them and debits drain whichever shard they hit, so shard
funds drift apart and debits fall to the slow path more often. A leader-elected job
(`ledger:lock:job:shard-rebalancer`, worker instances only) levels them:

- Every `ledger.hot-balances.rebalance.interval` (30s) the instance holding the job lock reads each
  tenant's hot balances. **Skew** = `(max - min) / mean` of the shards' available amounts (0 when
  level or when the aggregate is at or below 0). At or above `skew-threshold` (0.5) the balance
  is levelled. `enabled: false` turns the job off.
- A rebalance takes the balance's `HotBalanceLocks` key, declares the zero floor (ticket 07), locks
  every shard in shard order and moves funds from shards above the mean to shards below it (the
  remainder one minor unit at a time on the lowest shards). A donor never goes below its target,
  so no shard goes below 0. Each shard write is version-checked.
- Each rebalance is **one internal zero-sum transfer**: source and destination are the hot balance,
  reference `internal.rebalance.<transaction id>`, amount = the funds moved, description
  `internal shard rebalance`, `meta_data` `{"internal": "rebalance", "shard_moves": {"<shard>":
  "<signed minor units>"}}`. The balance does not change; `credit_balance` and `debit_balance`
  each rise by the amount moved, as for any self-transfer, so balance-at-time replays stay exact.
  `src_ne_dst` admits a same-balance row only with that reference (V115.1); the API still refuses
  same-balance transactions.
- **Audit trail**: the row is journalled (`transaction_journal`), sealed into the tenant's hash
  chain and emitted to `ledger_events` (`transaction.applied`), like any posting.
- **Listings**: `GET /transactions` and `POST /transactions/filter` leave rebalance transfers out,
  unless a `reference` filter's value starts with `internal.rebalance.`, for example
  `GET /transactions?reference_like=internal.rebalance.%` or `{"field": "reference", "operator":
  "like", "value": "internal.rebalance.%"}`. `GET /transactions/{id}` and
  `/transactions/reference/{ref}` always find them.
- **Metric**: gauge `ledger.balance.shard.skew{balance_id}` (plus `tenant` when tenant tags are
  on), the skew as the rebalancer last saw it, for ticket 18's dashboards. Counter
  `ledger.balance.rebalance.failures{tenant}` counts tenants whose rebalance run failed (each is
  also logged at ERROR with its stack trace; the job carries on with the next tenant).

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
- Between rebalancer runs a skewed hot balance still works; its debits just take the slow path
  more often.
- The invariant checker of ticket 08 does not exist yet; the hot-balance property tests
  (`ShardAllocationTest`, `HotBalanceIT`) check the same invariants (aggregate = sum of postings,
  floor never breached across shards).

Try it: Postman folder 21 creates a hot balance, posts 10 credits in parallel and reads the
aggregate, then converts an ordinary balance with `POST /balances/{id}/shard`.
