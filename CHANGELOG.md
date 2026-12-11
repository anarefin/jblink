# Changelog

All notable changes to Jblink are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Each change adds one line under the right heading of **Unreleased**. Moving from Blnk? Read [docs/migration-blnk-to-jblink.md](docs/migration-blnk-to-jblink.md).

## Unreleased

### Added
- Blnk to Jblink migration guide (`docs/migration-blnk-to-jblink.md`): the `jblink` rename table, removed features and the Blnk behaviour changes that Jblink keeps (D-16 to D-22).
- Usage patterns: clearing batch (salary run through `@clearing-<run>`) and FX paired legs (`@fx-<CCY>`), with Postman folder 20 scenarios (ticket 16).
- `POST /transactions/{id}/reverse`: a linked reversal, the one way to correct posted money; a transaction is corrected once (409 `TXN_ALREADY_REVERSED`) (D-24, ticket 06).
- `GET /{ledgers|balances|transactions}/{id}/metadata/history`: every `meta_data` change, with who, when, old and new value, from the new append-only `metadata_history` table (D-25, ticket 06).

### Changed
- Money rows are append-only in PostgreSQL: committed transaction amounts, currency, source, destination and status, balance identity and committed totals cannot change, and balances, transactions and the journal cannot be deleted, even by the app's own role (D-24, ticket 06).
- An unset date is now left out of every response instead of being sent as `0001-01-01T00:00:00Z` or `null`. This covers, for example, balance `inflight_expires_at`, API key `last_used_at` and reconciliation `started_at` / `completed_at`. Set dates are unchanged (D-23).

### Removed
