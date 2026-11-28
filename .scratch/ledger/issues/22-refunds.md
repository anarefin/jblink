# 22: Refunds, including refund of a split

**What to build:** An API consumer can call `POST /refund-transaction/{id}` to reverse an APPLIED (or VOID) transaction: the ledger records a new transaction with source and destination swapped, reference `<original_txn_id>_refund`, and overdraft allowed, and runs it through the normal sync or queued lifecycle. Refunding a split parent refunds every leg, skipping legs already refunded. A transaction can be refunded only once, and concurrent refund calls for the same transaction are serialized so the money moves back exactly once.

**Blocked by:** 10: Split transactions (multi-source / multi-destination), 20: Inflight hold, commit (partial/full), void, sync and queued, action idempotency

**Status:** done

- [ ] WHEN a client refunds an APPLIED transaction THE SYSTEM SHALL create a refund transaction with a new `txn_` ID, `reference = <original_txn_id>_refund`, `parent_transaction` = the original, source and destination swapped, `allow_overdraft = true`, and the status reset so it follows the normal record flow (queued unless `skip_queue`), and SHALL respond 201 with the refund (03 §8, 05 §5).
- [ ] WHEN the original's status is VOID THE SYSTEM SHALL create the refund as an inflight transaction (03 §8).
- [ ] WHEN the original's status is anything other than APPLIED or VOID THE SYSTEM SHALL reject with 400 `TXN_INVALID_STATUS_ACTION` and write nothing (03 §8, 06 §3).
- [ ] WHEN the original has already been refunded (a child with the same parent and swapped source and destination exists) THE SYSTEM SHALL reject with 409 `TXN_ALREADY_REFUNDED` and the message `"transaction <id> has already been refunded"` (03 §8, 06 §4).
- [ ] WHEN N refund requests for the same transaction arrive concurrently THE SYSTEM SHALL serialize them on the `refund:{tenant}:{txnId}` lock, so exactly one refund row is created and every other request gets `TXN_ALREADY_REFUNDED` (03 §8, 04 §2).
- [ ] WHEN the body carries `description` THE SYSTEM SHALL use it in place of the original's; WHEN it carries `meta_data` THE SYSTEM SHALL shallow-merge it over the original's, with new keys winning; server-owned flags stay server-owned (03 §8, D-9).
- [ ] WHEN the target is a split parent (or any parent with child legs) THE SYSTEM SHALL refund every child leg, skip legs that were already refunded, and succeed if at least one leg was refunded or all were already refunded (03 §8). Bulk-parent refunds use the same rule and are exercised by 23.
- [ ] WHEN the original is still QUEUED THE SYSTEM SHALL accept the refund and place it on the queue behind the original (same source partition), so the worker applies the original first (03 §8, CG-4).
- [ ] The refund SHALL go through the same currency (D-1), precision (D-15) and lock/version checks as any transaction, and write the same outbox rows (03 §4). The `dry_run` option is wired by 25: Dry run; this ticket leaves the hook.
- [ ] Unknown transaction ID (including another tenant's) → 404 `TXN_NOT_FOUND`; the endpoint maps to the `transactions` resource and needs `transactions:write` (07 §5).
- [ ] Tests: unit tests for refund construction (swap, reference, flags, metadata merge); integration tests for APPLIED, VOID, QUEUED and already-refunded originals, and the concurrent-refund test; the end-to-end "refund of a split" scenario (10 §4); port Jblink's `transaction_refunds_test.go` scenarios and the refund API tests.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
