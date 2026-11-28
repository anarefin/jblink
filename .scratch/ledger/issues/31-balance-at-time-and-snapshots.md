# 31: Balance-at-time and daily snapshots job

**What to build:** An API consumer can ask what a balance was at any past instant with `GET /balances/{id}/at?timestamp=…`, and get the credit, debit and net balance as of that time, including the effect of backdated transactions (`effective_date`). To keep those reads fast, the system writes at most one snapshot per balance per UTC day, through a daily leader-elected job and on demand via `POST /balances-snapshots`, and the history query replays only the APPLIED transactions after the latest usable snapshot.

**Blocked by:** 11: Transaction get/list/filter and metadata updates

**Status:** ready-for-agent

- [ ] WHEN a client calls `GET /balances/{id}/at` with an RFC 3339 `timestamp` THE SYSTEM SHALL convert the timestamp to UTC and return 200 `{balance:{balance, credit_balance, debit_balance, currency, balance_id}, timestamp, from_source}` where `balance = credit_balance − debit_balance`; inflight values are not reconstructed (03 §12, 05 §3).
- [ ] WHEN `from_source=true` (or `1`) is sent, or no snapshot exists at or before `t`, THE SYSTEM SHALL start from zero with sequence 0 and replay every APPLIED transaction touching the balance whose `effective_date ≤ t`; otherwise it SHALL start from the latest snapshot with `snapshot_time ≤ t` and a non-null `last_tx_seq` (03 §12 step 1).
- [ ] WHEN replaying from a snapshot THE SYSTEM SHALL add rows with apply sequence greater than the snapshot's `last_tx_seq` and `effective_date ≤ t`, and subtract rows already in the snapshot whose `effective_date > t` (backdated after `t`), applying each amount to debit when the balance is the source and to credit when it is the destination (03 §12 step 2).
- [ ] The history read SHALL run in a read-only, REPEATABLE READ transaction with a 30 s timeout, under the caller's tenant (RLS) (03 §12, 10 §3).
- [ ] WHEN the timestamp is missing or not RFC 3339 THE SYSTEM SHALL return 400 `BAL_INVALID_TIMESTAMP`; WHEN the balance does not exist in the caller's tenant THE SYSTEM SHALL return 404 `BAL_NOT_FOUND` (03 §12 step 4, 06 §3).
- [ ] WHEN a client calls `POST /balances-snapshots?batch_size=N` (default 1000) THE SYSTEM SHALL start snapshotting asynchronously and return 200 `{message}`; the request needs `balances:write` scope (`balances-snapshots` maps to the balances resource) (05 §3, 07 §5).
- [ ] WHEN the daily snapshot job runs THE SYSTEM SHALL run it on one node only (scheduled and ShedLock-guarded, worker profile), processing balances in batches, and SHALL write at most one snapshot per balance per UTC day; a second run on the same day SHALL not create a duplicate or fail the batch (03 §12, 02 §2.9, 09 §5).
- [ ] Each snapshot SHALL hold all six balance fields, `snapshot_time = now()`, `last_tx_seq` = the highest apply sequence among APPLIED rows touching the balance and `last_tx_id` = that row's `transaction_id`, captured under the balance lock or in a REPEATABLE READ transaction so values and `last_tx_seq` agree (03 §12).
- [ ] WHEN anything other than `meta_data` on a snapshot row is updated THE SYSTEM SHALL reject the change via the snapshot immutability trigger (02 §2.9).
- [ ] Integration tests (Testcontainers PG 18) SHALL cover the historical replay SQL including backdated rows (a row applied after the snapshot but effective before `t`, and a row in the snapshot but effective after `t`), `from_source` returning the same result as the snapshot path, and snapshot uniqueness per UTC day (10 §4); port Blnk's balance-history scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
