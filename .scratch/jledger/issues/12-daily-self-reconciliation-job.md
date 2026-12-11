# 12: Daily self-reconciliation job

**What to build:** Every day, by default at 00:30 in each tenant's timezone, the ledger recomputes every balance from its transactions and compares it to the stored balance. Any drift shows up as a metric and as an alert event in the feed. Operators can change the schedule (e.g. every minute for demos) or trigger a run on demand (source: Q16, Phase 2 item 7).

**Blocked by:** 09: Tenant timezone, default-tenant bootstrap and env mapping; 10: `ledger_events` log, transaction events, pull feed and Events page

**Status:** ready-for-agent

- [ ] Property `ledger.self-recon.cron` (default `0 30 0 * * *`) is evaluated in each tenant's timezone. The job runs once per tenant per schedule fire across workers (ShedLock or leader election, following the existing scheduler patterns).
- [ ] For each balance, the job recomputes credit, debit, balance and inflight amounts from transactions and compares them with the stored values.
- [ ] WHEN drift is found THE SYSTEM SHALL increment a drift metric (per tenant, no PII) and write a `ledger_events` alert event (e.g. `ledger.self_recon.drift`) listing the drifting balance IDs and amounts. A clean run records a `ledger.self_recon.completed` event with counts.
- [ ] `POST /admin/self-recon/run` (admin / master-key only) triggers a run for the caller's tenant and returns the run result.
- [ ] The env-var mapping and README document the cron override (e.g. every minute for demos).
- [ ] OpenAPI, Postman, frontend registry and documentation are updated; CHANGELOG line.
- [ ] Tests: IT with an artificially drifted balance (direct SQL as owner) → metric + event; clean IT → completed event; cron in a non-UTC timezone resolves correctly.
- [ ] `./gradlew build`, Newman + coverage and docs drift build green.
