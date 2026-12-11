# 14: Hot balances: sharded credits and debits

**What to build:** A product can create a "hot" balance (fee pool, merchant, settlement) that takes thousands of concurrent postings without serializing on one row. Credits spread across a fixed number of shards and debits find a shard with funds. Overdraft and all reads use the aggregate, so callers see one consistent balance and never see shards (source: Q12, Phase 4 items 1–3 and 7).

**Blocked by:** 07: Postgres as final guard and scheduled chain verification (the floor check must hold on the aggregate)

**Status:** ready-for-agent

Schema decided in the spec:

```
balances.shard_count  -- nullable; ∈ {8,16,32,64}, default 32 when hot; immutable via trigger
balance_shards(balance_id, shard_no, balance, credit, debit, inflight_*, version)
```

- [ ] WHEN `POST /balances` includes `hot: {shard_count}` THE SYSTEM SHALL create the balance with that shard count (32 if `hot: {}`) and create its shard rows. A value outside {8,16,32,64} → 400 with a documented code. The response shows `shard_count`, and shard rows are never exposed.
- [ ] A trigger makes `shard_count` immutable once set.
- [ ] WHEN a hot balance is credited THE SYSTEM SHALL apply the credit to shard `hash(txn_id) % n`.
- [ ] WHEN a hot balance is debited THE SYSTEM SHALL try shard `h`, then `h+1`, and otherwise fall back to locking all shards in sorted order. Overdraft / insufficient funds is checked against the aggregate across shards, never a single shard. Redis lock keys are per shard, and lock ordering prevents deadlock.
- [ ] Every read path (get balance, list, balance-at-time, snapshots, inflight views) returns aggregate values computed in one query, so reads are consistent. Non-hot balances are unchanged.
- [ ] The Postgres floor guard from ticket 07 holds on the aggregate for hot balances.
- [ ] OpenAPI, Postman (create a hot balance, post concurrent credits), frontend console (create-hot option with an explanation) and docs are updated; D-number and CHANGELOG line.
- [ ] Tests: a property test where the aggregate equals the sum of postings under concurrent random credits and debits; a property test where overdraft is never breached across shards; the ticket 08 invariant checker passes with hot balances included.
- [ ] `./gradlew build`, Newman + coverage, Playwright and docs drift build green.
