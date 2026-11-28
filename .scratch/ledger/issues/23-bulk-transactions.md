# 23: Bulk transactions: serial sync, atomic rollback, non-atomic, run_async

**What to build:** An API consumer can submit up to 10,000 transactions in one `POST /transactions/bulk` call under a single `bulk_<uuid>` batch ID. By default the items are processed serially in order and the call answers 201 with the batch status. With `atomic: true`, a failure part-way through rolls back every item already processed (refund for APPLIED, void for INFLIGHT); without it, earlier items stay applied and the error says so. With `run_async: true` the call answers 202 immediately and the outcome arrives as a `bulk_transaction.*` webhook event.

**Blocked by:** 22: Refunds, including refund of a split

**Status:** done

- [ ] WHEN a bulk request has no items THE SYSTEM SHALL reject with 400 `TXN_BULK_EMPTY`; WHEN it has more than 10,000 THE SYSTEM SHALL reject with 400 `TXN_BULK_LIMIT_EXCEEDED`; in both cases nothing is written (BK-1, 06 §3).
- [ ] WHEN a bulk request is accepted THE SYSTEM SHALL generate a batch ID `bulk_<uuid>`, set it as every item's `parent_transaction`, and set each item's `meta_data.sequence = i+1` (BK-1).
- [ ] WHEN the top-level `inflight`, `skip_queue` or `atomic` flag is set THE SYSTEM SHALL apply it to every item, overriding the per-item value (BK-2).
- [ ] WHEN `run_async` is false THE SYSTEM SHALL process the items serially in request order and respond 201 `{batch_id, status: "applied"|"inflight", transaction_count}` (BK-3).
- [ ] WHEN an item fails in an atomic batch THE SYSTEM SHALL roll back every item already processed (APPLIED items by a refund, INFLIGHT items by a void), mark the batch failed under the Redis key `atomic-batch:<tenant>:<batch>`, and respond with an error `{error, batch_id, error_detail}` (BK-4, 04 §2).
- [ ] WHEN a worker or the recovery job picks up a queued item whose atomic batch is marked failed THE SYSTEM SHALL reject that item instead of applying it, and every balance SHALL end as it was before the batch (BK-4, 04 §6).
- [ ] WHEN an item fails in a non-atomic batch THE SYSTEM SHALL keep the earlier items applied, stop processing, and return an error whose message states that earlier items remain applied (BK-5).
- [ ] WHEN `run_async=true` THE SYSTEM SHALL respond 202 `{message, batch_id, status: "processing"}`, process the batch in the background, and on completion write a `bulk_transaction.applied`, `.inflight` or `.failed` webhook outbox row (BK-6, 08 §1).
- [ ] WHEN more than 100 async batches are already running on the node THE SYSTEM SHALL reject a new `run_async` request with 429 `GEN_RATE_LIMITED` (BK-6, 04 §9).
- [ ] Item references stay tenant-unique; a duplicate item reference fails that item under the batch's atomic or non-atomic rule. Idempotent replay (D-13) does not apply to `POST /transactions/bulk`, which keeps `batch_id` semantics (03 §3.1). `dry_run` previews are wired by 25: Dry run.
- [ ] Tests: integration tests for serial order, atomic rollback with mixed APPLIED and INFLIGHT items (balances back to the starting values, refund and void rows present), non-atomic partial success, async completion events, and the 101st concurrent async batch getting 429; the end-to-end "atomic bulk rollback" scenario (10 §4); port Jblink's `transaction_bulk*_test.go` scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
