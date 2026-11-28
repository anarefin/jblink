# 18: Scheduled transactions: ZSET delay mover, leader-elected

**What to build:** A client can post a transaction with `scheduled_for` in the future and get 201 with a SCHEDULED parent; the ledger applies it through the normal partition worker once that time arrives. Delayed work lives in the Redis ZSET `ledger:q:delayed`, scored by due time, and a leader-elected mover moves due entries onto their partition streams every 500ms (ADR 0001). Postgres keeps `scheduled_for` as the durable record, so a lost Redis entry is re-driven by the sweeper.

**Blocked by:** 14: Partition worker with lease applies the queue copy

**Status:** done

- [ ] WHEN a queued `POST /transactions` carries `scheduled_for` THE SYSTEM SHALL persist the parent with status SCHEDULED and an `ENQUEUE` outbox row in one DB transaction, and respond 201 with the SCHEDULED parent (03 §2, §3 step 6, TE-1).
- [ ] WHEN the outbox relay publishes a SCHEDULED task THE SYSTEM SHALL add it to `ledger:q:delayed` with score = `scheduled_for` in epoch-ms and the payload carrying `tenant_id`, instead of publishing it straight to the partition stream (04 §5, ADR 0001).
- [ ] WHILE the `worker` profile runs THE SYSTEM SHALL run a leader-elected mover (ShedLock or a Redisson lock) every 500ms that moves every entry with score ≤ now to its target stream `ledger:q:txn:{p}` and removes it from the ZSET atomically, so with two instances each due entry reaches its stream once (04 §3.1, §2).
- [ ] WHEN `scheduled_for` is already in the past at acceptance THE SYSTEM SHALL make the task due on the mover's next tick (Jblink `TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor`).
- [ ] WHEN the worker applies a SCHEDULED parent THE SYSTEM SHALL map it to an APPLIED (or INFLIGHT) queue copy `<ref>_q` exactly like a QUEUED parent; the parent stays SCHEDULED (03 §2).
- [ ] WHEN a scheduled request repeats a reference THE SYSTEM SHALL replay or reject it per D-13 with `scheduled_for` part of the fingerprint (03 §3.1).
- [ ] The mover and ZSET are generic enough for inflight auto-commit and auto-expiry entries, which ticket 21 adds; durability for lost SCHEDULED entries comes from ticket 17's sweeper, and whichever of 17 and 18 lands second adds the end-to-end "flush Redis, scheduled transaction still applies" test (04 §5).
- [ ] Metrics: `ledger.queue.depth` includes the delayed ZSET size (tag `partition=delayed`), and the mover's lag (now minus the oldest due score) is exported (09 §2).
- [ ] Tests pass with an injected `Clock`: a transaction scheduled 2s ahead is not applied before its time and is applied shortly after; two mover instances never double-move; and the ported Jblink scenarios `TestEnqueueScheduledTransaction` and `TestEnqueue_ScheduledTransactionIsScheduledAtScheduledFor` (10 §3, §4).
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
