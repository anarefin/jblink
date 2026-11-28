# 24: Bulk inflight commit/void and bulk-parent commit

**What to build:** An API consumer holding many inflight transactions can resolve them in one call: `POST /transactions/inflight/bulk/commit` or `/bulk/void` with up to 100 items returns a per-item result (succeeded, failed or queued) with a machine-readable code, and one item's failure does not affect the others. A consumer can also pass a bulk batch ID (`bulk_…`) to `PUT /transactions/inflight/{txID}` to commit or void every inflight leg of that batch at once.

**Blocked by:** 23: Bulk transactions: serial sync, atomic rollback, non-atomic, run_async

**Status:** done

- [ ] WHEN a client calls `POST /transactions/inflight/bulk/commit` with `{transactions: [{transaction_id, amount?, precise_amount?}], skip_queue}` THE SYSTEM SHALL commit each item independently (full remainder when no amount is given, partial otherwise) and respond 200 `{succeeded, failed, results: [{transaction_id, status, code, message}]}` (IF-12, 05 §5).
- [ ] WHEN a client calls `POST /transactions/inflight/bulk/void` with `{transaction_ids: [...], skip_queue}` THE SYSTEM SHALL void each item independently and respond with the same result shape (IF-12, 05 §5).
- [ ] WHEN either bulk inflight request has more than 100 items (or none) THE SYSTEM SHALL reject the whole request with a 400 validation error and act on nothing (IF-12, BK-7).
- [ ] WHEN an item fails THE SYSTEM SHALL report it with `status: "failed"` and one of the codes `NOT_FOUND`, `ALREADY_VOIDED`, `ALREADY_COMMITTED`, `NOT_INFLIGHT`, `INVALID_AMOUNT`, `LOCKED` or `INTERNAL_ERROR`, and SHALL still process the remaining items (IF-12).
- [ ] WHEN `skip_queue` is false THE SYSTEM SHALL enqueue each item as a queued inflight action and report `status: "queued"` with code `QUEUED`, or `ALREADY_QUEUED` when an action is already pending for that transaction (IF-7, IF-12).
- [ ] The items SHALL run on a bounded pool of 4–16 workers, each item under its own balance locks and its own DB transaction, so the pool never exceeds the JDBC pool guard (IF-12, 04 §9).
- [ ] WHEN `PUT /transactions/inflight/{txID}` is called with a `bulk_…` ID THE SYSTEM SHALL commit or void every INFLIGHT leg whose `parent_transaction` is that batch ID, each with the same per-leg rules as a single action (IF-10). Behaviour for an `amount` sent with a bulk ID follows Jblink's `transaction_inflight.go`; port its test.
- [ ] Each successful item SHALL produce the same child row, outbox rows and `ledger.inflight.commit.total` / `.void.total` counts as a single commit or void (IF-5, 09 §2). Item IDs from another tenant SHALL come back as `NOT_FOUND`. `dry_run` previews are wired by 25: Dry run.
- [ ] Tests: integration tests for mixed batches (valid, already voided, already committed, unknown, not inflight, over-amount), a locked item returning `LOCKED` while others succeed, queued mode with `ALREADY_QUEUED`, and a bulk-parent commit and void after a `POST /transactions/bulk` with `inflight: true`; port Jblink's bulk inflight scenarios from `transaction_inflight*_test.go` and the matching API tests.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
