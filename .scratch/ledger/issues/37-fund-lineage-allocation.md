# 37: Fund lineage: shadow and aggregate balances, FIFO/LIFO/PROPORTIONAL allocation

**What to build:** For a balance created with `track_fund_lineage=true`, the ledger keeps track of which funding provider's money sits in it. Each credit tagged with `meta_data.BLNK_LINEAGE_PROVIDER` is mirrored into a per-provider shadow balance and an aggregate balance, and each debit is allocated across providers by the balance's `allocation_strategy` (FIFO, LIFO or PROPORTIONAL), with the allocation recorded on the original transaction. Lineage work is written to the outbox with the ledger change and processed asynchronously, at least once, on both the sync and the queued apply paths. Inflight shadows and the lineage endpoints are ticket 38.

**Blocked by:** 10: Split transactions (multi-source / multi-destination), 13: Queued transaction accepted with outbox relay

**Status:** ready-for-agent

- [ ] WHEN a transaction touching a tracked balance is applied (sync or by the worker) THE SYSTEM SHALL write a `LINEAGE` outbox event in the same DB transaction, with `lineage_type` (`credit`, `debit` or `both`), source and destination balance ids, provider and inflight flag, deduplicated by `transaction_id` (08 §6, 02 §2.15, D-2).
- [ ] THE SYSTEM SHALL run a lineage processor that claims `LINEAGE` events every 1 s in batches of 100 with a 30 s lease and at most 5 attempts, binding the event's tenant, and marks failures after the last attempt as `failed` and counted (08 §6, 04 §8).
- [ ] WHEN processing a credit into a tracked balance THE SYSTEM SHALL ensure the shadow balance `@{provider}_{identityId}_lineage` and the aggregate balance `@{identityId}_lineage` exist in the tenant's general ledger in the transaction's currency and precision, upsert the lineage mapping, and post a shadow transaction from shadow to aggregate with reference `<ref>_shadow_<provider>` and `meta_data` `{_shadow_for:<txn_id>, _provider, …}` (08 §6, D-15).
- [ ] WHEN processing a debit from a tracked balance THE SYSTEM SHALL allocate the amount across the balance's provider shadows: FIFO oldest mapping first, LIFO newest first, PROPORTIONAL pro-rata by available amount capped at available with the remainder to the last provider; and post release transactions from aggregate to shadow with reference `<ref>_release_<provider>` (08 §6).
- [ ] WHEN the destination of a debit is also tracked THE SYSTEM SHALL post receive transactions with reference `<ref>_receive_<provider>` so the destination inherits the allocated providers (08 §6).
- [ ] WHEN a debit has been allocated THE SYSTEM SHALL record `meta_data.BLNK_FUND_ALLOCATION=[{provider, amount}]` on the original transaction through a metadata update (08 §6, 03 §15).
- [ ] WHEN a lineage event is processed more than once (relay retry, crash after posting) THE SYSTEM SHALL produce no extra shadow, release or receive rows and no double balance effect, relying on tenant-scoped reference uniqueness of the derived transactions (CG-3, D-13, 02 §2.7).
- [ ] Split transactions SHALL produce lineage per leg that touches a tracked balance (03 §5, 08 §6).
- [ ] Tests: the lineage FIFO/LIFO/PROPORTIONAL E2E (10 §4) with sums of allocations equal to the debit and shadow balances never negative; a PROPORTIONAL rounding case where the remainder lands on the last provider; a duplicate-delivery test; port Blnk's `lineage*_test.go` integration scenarios (10 §5 phase 9 exit).
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
