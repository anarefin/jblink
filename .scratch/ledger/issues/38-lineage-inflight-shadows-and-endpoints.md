# 38: Lineage for inflight shadows and lineage endpoints

**What to build:** Fund lineage keeps working when money moves through an inflight hold: the shadow transactions are created as inflight and follow the parent when it is committed (fully or partially) or voided. An API consumer can ask which providers' funds sit in a tracked balance with `GET /balances/{id}/lineage`, and how a given transaction was allocated across providers with `GET /transactions/{id}/lineage`.

**Blocked by:** 20: Inflight hold, commit (partial/full), void, sync and queued, action idempotency, 37: Fund lineage: shadow and aggregate balances, FIFO/LIFO/PROPORTIONAL allocation

**Status:** ready-for-agent

- [ ] WHEN an inflight transaction touches a tracked balance THE SYSTEM SHALL create its shadow, release and receive transactions as inflight holds rather than applied rows (08 §6).
- [ ] WHEN the inflight parent is committed, including a partial commit, THE SYSTEM SHALL write a `shadow_commit` `LINEAGE` outbox event in the same DB transaction, and the processor SHALL commit the matching shadows (found by `_shadow_for`) by the same proportion, using work ID `<parent>_<commitId>_<type>` so each commit is applied once (08 §6, 02 §2.15).
- [ ] WHEN the inflight parent is voided THE SYSTEM SHALL write a `shadow_void` `LINEAGE` event, and the processor SHALL void the remaining inflight shadow amounts (08 §6).
- [ ] WHEN a shadow commit or void event is delivered twice THE SYSTEM SHALL apply it once; WHEN the parent's commit arrives before the shadow was created THE SYSTEM SHALL retry the event rather than drop it (CG-3, 08 §6).
- [ ] WHEN a client calls `GET /balances/{id}/lineage` THE SYSTEM SHALL return 200 `{balance_id, total_with_lineage, aggregate_balance_id, providers:[{provider, amount, available, spent, shadow_balance_id}]}` computed from the balance's lineage mappings and shadow balances; an unknown balance SHALL give 404 `BAL_NOT_FOUND` (05 §3).
- [ ] WHEN a client calls `GET /transactions/{id}/lineage` THE SYSTEM SHALL return 200 `{transaction_id, fund_allocation, shadow_transactions}`, where `fund_allocation` comes from `meta_data.BLNK_FUND_ALLOCATION` and `shadow_transactions` are the rows whose `_shadow_for` is this transaction; an unknown transaction SHALL give 404 `TXN_NOT_FOUND` (05 §5, 02 §2.7).
- [ ] Both endpoints SHALL need `read` scope on their resource (`balances` or `transactions`) and return only the caller's tenant data (07 §5).
- [ ] Tests: inflight hold, partial commit then commit of the rest, then a separate hold that is voided, checking shadow balances and `providers` amounts after each step; Blnk contract fixtures for both lineage endpoints; port Blnk's inflight lineage scenarios from `lineage*_test.go`.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
