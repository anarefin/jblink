# Changelog

All notable changes to Jblink are recorded here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Each change adds one line under the right heading of **Unreleased**. Moving from Blnk? Read [docs/migration-blnk-to-jblink.md](docs/migration-blnk-to-jblink.md).

## Unreleased

### Added
- Blnk to Jblink migration guide (`docs/migration-blnk-to-jblink.md`): the `jblink` rename table, removed features and the Blnk behaviour changes that Jblink keeps (D-16 to D-22).
- Usage patterns: clearing batch (salary run through `@clearing-<run>`) and FX paired legs (`@fx-<CCY>`), with Postman folder 20 scenarios (ticket 16).

### Changed
- An unset date is now left out of every response instead of being sent as `0001-01-01T00:00:00Z` or `null`. This covers, for example, balance `inflight_expires_at`, API key `last_used_at` and reconciliation `started_at` / `completed_at`. Set dates are unchanged (D-23).

### Removed
- Webhooks (D-30) and hooks (D-31), jledger ticket 03: `/hooks` routes answer 404 `GEN_NOT_FOUND`, tenants no longer take or return `webhook_url`, `webhook_secret` or `webhook_headers`, and nothing is sent to tenant URLs. Migration V103.1 drops the `hooks` table and the tenant webhook columns and deletes their pending outbox rows.
