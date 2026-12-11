# Changelog

All notable changes to Jblink are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Each change adds one line under the right heading of **Unreleased**. Moving from Blnk? Read [docs/migration-blnk-to-jblink.md](docs/migration-blnk-to-jblink.md).

## Unreleased

### Added
- Blnk to Jblink migration guide (`docs/migration-blnk-to-jblink.md`): the `jblink` rename table, removed features and the Blnk behaviour changes that Jblink keeps (D-16 to D-22).
- Usage patterns: clearing batch (salary run through `@clearing-<run>`) and FX paired legs (`@fx-<CCY>`), with Postman folder 20 scenarios (ticket 16).
- `POST /transactions/{id}/reverse`: a linked reversal, the one way to correct posted money; a transaction is corrected once (409 `TXN_ALREADY_REVERSED`) (D-106, ticket 06).
- `GET /{ledgers|balances|transactions}/{id}/metadata/history`: every `meta_data` change, with who, when, old and new value, from the new append-only `metadata_history` table (D-106b, ticket 06).
- Postgres as the final guard (ticket 07, D-107): trigger `balances_guard_floor` refuses a balance update below its floor (0, or `-overdraft_limit`) and maps to `TXN_INSUFFICIENT_FUNDS`; the stream worker records a processed-message key (`processed_messages`) with each posting, so a redelivered message is skipped; the hash chain job also verifies each tenant's chain every `ledger.transaction.hashchain.verify-interval` (default 1h) and sets gauge `ledger.chain.verify_status` (1 OK, 0 mismatch), logging a mismatch at ERROR.
- Invariant property tests and chaos tests (ticket 08): `./gradlew invariantTest` runs jqwik properties (random concurrent posts; replaying a message N times) and chaos tests (Redis killed or partitioned mid-post, lock lease expiry, worker restart, duplicated stream delivery). Each run checks with `InvariantChecker` that balances sum to 0 per currency, stay above their floors, match a recomputation from transactions, and that the hash chain verifies. See the run-and-test guide.

### Changed
- Money rows are append-only in PostgreSQL: committed transaction amounts, currency, source, destination and status, balance identity and committed totals cannot change, and balances, transactions and the journal cannot be deleted, even by the app's own role (D-106, ticket 06).
- An unset date is now left out of every response instead of being sent as `0001-01-01T00:00:00Z` or `null`. This covers, for example, balance `inflight_expires_at`, API key `last_used_at` and reconciliation `started_at` / `completed_at`. Set dates are unchanged (D-23).

### Removed
- Typesense search: `POST /search/{collection}`, `POST /multi-search`, `POST`/`GET /search/reindex`, the `INDEX` outbox events, the `--ledger.command=reindex` mode, the `typesense` readiness check, `ledger.search.*`, the `JBLINK_TYPESENSE_*` variables and the compose `typesense` service. The routes answer 404 `GEN_NOT_FOUND`; `reindex` is refused at start-up. Pending `INDEX` outbox rows are deleted (D-104.1).
- Accounts and the account-number generator: `/accounts`, `/accounts/{id}`, `/accounts/filter`, `GET /mocked-account`, `ledger.account-number-generation.*`, the `ACC_*` and `SRCH_*` error codes and the `accounts` / `search` API-key scopes. The routes answer 404 `GEN_NOT_FOUND`; migration V104.1 drops the `accounts` table (D-104.2).
