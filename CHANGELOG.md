# Changelog

All notable changes to Jblink are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Each change adds one line under the right heading of **Unreleased**. Moving from Blnk? Read [docs/migration-blnk-to-jblink.md](docs/migration-blnk-to-jblink.md).

## Unreleased

### Added
- Blnk to Jblink migration guide (`docs/migration-blnk-to-jblink.md`): the `jblink` rename table, removed features and the Blnk behaviour changes that Jblink keeps (D-16 to D-22).
- Usage patterns: clearing batch (salary run through `@clearing-<run>`) and FX paired legs (`@fx-<CCY>`), with Postman folder 20 scenarios (ticket 16).
- `POST /transactions/{id}/reverse`: a linked reversal, the one way to correct posted money; a transaction is corrected once (409 `TXN_ALREADY_REVERSED`) (D-106, ticket 06).
- `GET /{ledgers|balances|transactions}/{id}/metadata/history`: every `meta_data` change, with who, when, old and new value, from the new append-only `metadata_history` table (D-106b, ticket 06).
- Postgres as the final guard (ticket 07, D-107): trigger `balances_guard_floor` refuses a balance update below its floor (0, or `-overdraft_limit`) and maps to `TXN_INSUFFICIENT_FUNDS`; the stream worker records a processed-message key (`processed_messages`) with each posting, so a redelivered message is skipped; the hash chain job also verifies each tenant's chain every `ledger.transaction.hashchain.verify-interval` (default 1h) and sets gauge `ledger.chain.verify_status` (1 OK, 0 mismatch), logging a mismatch at ERROR.
- Hot balances (ticket 14, D-114): `POST /balances` with `hot: {shard_count}` (8, 16, 32, 64; default 32) spreads postings over hidden shards, so concurrent credits and debits do not queue on one row; reads and the overdraft check use the aggregate, and the Postgres floor guard holds on it. See `docs/hot-balances.md` and Postman folder 21.
- Convert to hot and shard rebalancer (ticket 15, D-115.1, D-115.2): `POST /balances/{id}/shard` (tenant admin only; 409 `BAL_ALREADY_HOT` / `BAL_HAS_INFLIGHT`) makes an existing balance hot with its amounts unchanged; a leader-elected rebalancer (`ledger.hot-balances.rebalance.*`) levels skewed shards with zero-sum `internal.rebalance.*` transfers, hidden from transaction listings unless filtered for (`reference_like=internal.rebalance.%`), and gauge `ledger.balance.shard.skew` shows the skew per hot balance. See `docs/hot-balances.md` and Postman folder 21.

### Changed
- Money rows are append-only in PostgreSQL: committed transaction amounts, currency, source, destination and status, balance identity and committed totals cannot change, and balances, transactions and the journal cannot be deleted, even by the app's own role (D-106, ticket 06).
- An unset date is now left out of every response instead of being sent as `0001-01-01T00:00:00Z` or `null`. This covers, for example, balance `inflight_expires_at`, API key `last_used_at` and reconciliation `started_at` / `completed_at`. Set dates are unchanged (D-23).

### Removed
- Typesense search: `POST /search/{collection}`, `POST /multi-search`, `POST`/`GET /search/reindex`, the `INDEX` outbox events, the `--ledger.command=reindex` mode, the `typesense` readiness check, `ledger.search.*`, the `JBLINK_TYPESENSE_*` variables and the compose `typesense` service. The routes answer 404 `GEN_NOT_FOUND`; `reindex` is refused at start-up. Pending `INDEX` outbox rows are deleted (D-104.1).
- Accounts and the account-number generator: `/accounts`, `/accounts/{id}`, `/accounts/filter`, `GET /mocked-account`, `ledger.account-number-generation.*`, the `ACC_*` and `SRCH_*` error codes and the `accounts` / `search` API-key scopes. The routes answer 404 `GEN_NOT_FOUND`; migration V104.1 drops the `accounts` table (D-104.2).
- Backup API: `GET /backup` and `GET /backup-s3` now answer 404 `GEN_NOT_FOUND`. `ADMIN_BACKUP_FAILED`, the `backup` API-key scope and the `JBLINK_BACKUP_DIR` / `JBLINK_S3_*` / `JBLINK_AWS_*` settings are gone. MinIO stays in docker-compose for the planned export (D-102.1, ticket 02).
- Fund lineage: `GET /balances/{id}/lineage` and `GET /transactions/{id}/lineage` now answer 404 `GEN_NOT_FOUND`. `POST /balances` refuses `track_fund_lineage` and `allocation_strategy` with 400 `BAL_VALIDATION_ERROR`, and balances no longer return them. Migration V102.1 drops `lineage_mappings` and the two balance columns (D-102.2, ticket 02).
- Webhooks (D-103.1) and hooks (D-103.2), jledger ticket 03: `/hooks` routes answer 404 `GEN_NOT_FOUND`, tenants no longer take or return `webhook_url`, `webhook_secret` or `webhook_headers`, and nothing is sent to tenant URLs. Migration V103.1 drops the `hooks` table and the tenant webhook columns and deletes their pending outbox rows.
