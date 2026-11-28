# 25: Dry run

**What to build:** An API consumer can send `dry_run: true` on a transaction request and see exactly what would happen (whether it would apply, the resulting balances, the split legs, and the rejection code a real call would return) without anything being written, locked or emitted. A dry run always answers 200, so a projected failure is data in the preview, not an error. This ticket builds the preview engine and wires it into `POST /transactions`, including splits.

**Blocked by:** 16: Sync-path queued-debit guard and queued balances, 24: Bulk inflight commit/void and bulk-parent commit

**Status:** done

- [ ] WHEN `POST /transactions` carries `dry_run: true` THE SYSTEM SHALL run validation, indicator resolution, the split algorithm, the currency check (D-1), the precision check (D-15) and the funds and overdraft check, and respond 200 with the preview (03 §10, 03 §3 step 4).
- [ ] WHEN a dry run is performed THE SYSTEM SHALL persist no transaction or balance row, write no outbox row (so no webhook, hook, index or monitor event), take no distributed lock, and change no balance `version` (03 §10).
- [ ] WHEN an `@indicator` in a dry run does not exist THE SYSTEM SHALL treat it as a virtual balance in the transaction's currency and precision, mark it `virtual: true` in the preview, and SHALL NOT create it (03 §10).
- [ ] WHEN the real call would fail THE SYSTEM SHALL still respond 200 with `would_apply: false` and `rejection: {code, reason, message}`, where `code` is the code the real call would return (for example `TXN_INSUFFICIENT_FUNDS`, `TXN_VALIDATION_ERROR`, `TXN_INVALID_DISTRIBUTION`) (03 §10).
- [ ] The preview SHALL have the shape `{dry_run: true, would_apply, rejection, operation, status, reference, currency, amount, precise_amount, precision, balances: [{balance_id, role, currency, virtual, current_*, resulting_*}], legs: [...], notes: [...]}`, with integer amounts as JSON numbers (03 §10, API-4).
- [ ] WHEN the request is a split THE SYSTEM SHALL list every leg with its computed amount, and the leg amounts SHALL sum to the total exactly as the real split would (SP-1, 03 §5).
- [ ] The funds check in a dry run SHALL use the same available-funds rule as the path the request would take (subtracting queued debits for `skip_queue`, D-14), so the projection agrees with the real outcome (03 §6).
- [ ] WHEN `dry_run: true` is sent to refund (`POST /refund-transaction/{id}`), inflight update (`PUT /transactions/inflight/{id}`), bulk (`POST /transactions/bulk`, with the `{cumulative, atomic, results}` view that applies items in order against projected balances) or bulk inflight THE SYSTEM SHALL return the same kind of preview with no side effects (03 §10).
- [ ] Tests: unit tests for preview construction; an integration test asserting row counts, outbox counts, balance versions and Redis lock keys are unchanged after dry runs of a sync debit, a queued debit, a split and a failing overdraft; a contract test for the preview shape; port Jblink's `transaction_dryrun*_test.go` scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
