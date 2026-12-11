# 17: Per-tenant EOD snapshots, integrity check, CSV export and retention policy

**What to build:** At end of day in each tenant's timezone, the ledger takes immutable balance snapshots and immediately checks integrity (Σ balances per currency = 0, hash chain verified). It stores the result and emits it as an event. Operators can export transactions and snapshots for a date range as CSV to MinIO/S3, on demand or after each EOD run. The retention policy is written down (source: Q4, Q8, Q11, Phase 5 items 1, 2 and 6).

**Blocked by:** 06: Append-only money rows, linked reversals and metadata history; 07: Postgres as final guard and scheduled chain verification; 09: Tenant timezone, default-tenant bootstrap and env mapping; 10: `ledger_events` log, transaction events, pull feed and Events page

**Status:** ready-for-agent

- [ ] The balance snapshot job runs per tenant on a configurable cron (`ledger.snapshots.cron`) in the tenant's timezone, instead of fixed UTC. Snapshots are immutable (append-only trigger).
- [ ] After each tenant's snapshot THE SYSTEM SHALL run an integrity check (Σ per currency = 0 over the snapshot; chain verification), store the result (tenant, business date, pass/fail, details) and emit `ledger.eod.completed` or `ledger.eod.integrity_failed` to `ledger_events`.
- [ ] `POST /admin/exports` (admin only) with `{from, to, kinds: [transactions, balance_snapshots]}` starts an async export that streams CSV to MinIO/S3 under `ledger.export.*` config, and returns an export ID. `GET /admin/exports/{id}` returns status (pending/running/done/failed), object keys and row counts.
- [ ] When enabled, a scheduled export runs after each successful EOD for that business date.
- [ ] Exports stream (constant memory) and are tenant-scoped.
- [ ] `docs/retention-policy.md` states ≥7-year retention for transactions, journal, `ledger_events` and `metadata_history`, no deletes, monthly partitions and how partitions are kept (Bangladesh Bank audit trail, Q8).
- [ ] OpenAPI, Postman, frontend registry and documentation are updated; CHANGELOG lines.
- [ ] Tests: EOD IT in a non-UTC tenant timezone (pass and forced-fail cases, events emitted); export IT against a MinIO Testcontainer (CSV content, status transitions, tenant isolation).
- [ ] `./gradlew build`, Newman + coverage and docs drift build green.
