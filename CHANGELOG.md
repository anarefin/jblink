# Changelog

All notable changes to Jblink are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Each change adds one line under the right heading of **Unreleased**. Moving from Blnk? Read [docs/migration-blnk-to-jblink.md](docs/migration-blnk-to-jblink.md).

## Unreleased

### Added
- Blnk to Jblink migration guide (`docs/migration-blnk-to-jblink.md`): the `jblink` rename table, removed features and the Blnk behaviour changes that Jblink keeps (D-16 to D-22).
- Usage patterns: clearing batch (salary run through `@clearing-<run>`) and FX paired legs (`@fx-<CCY>`), with Postman folder 20 scenarios (ticket 16).
- Postgres as the final guard (ticket 07, D-107): trigger `balances_guard_floor` refuses a balance update below its floor (0, or `-overdraft_limit`) and maps to `TXN_INSUFFICIENT_FUNDS`; the stream worker records a processed-message key (`processed_messages`) with each posting, so a redelivered message is skipped; the hash chain job also verifies each tenant's chain every `ledger.transaction.hashchain.verify-interval` (default 1h) and sets gauge `ledger.chain.verify_status` (1 OK, 0 mismatch), logging a mismatch at ERROR.
- Hot balances (ticket 14, D-114): `POST /balances` with `hot: {shard_count}` (8, 16, 32, 64; default 32) spreads postings over hidden shards, so concurrent credits and debits do not queue on one row; reads and the overdraft check use the aggregate, and the Postgres floor guard holds on it. See `docs/hot-balances.md` and Postman folder 21.

### Changed
- An unset date is now left out of every response instead of being sent as `0001-01-01T00:00:00Z` or `null`. This covers, for example, balance `inflight_expires_at`, API key `last_used_at` and reconciliation `started_at` / `completed_at`. Set dates are unchanged (D-23).

### Removed
