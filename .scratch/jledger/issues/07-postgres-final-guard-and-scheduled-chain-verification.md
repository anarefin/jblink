# 07: Postgres as final guard and scheduled chain verification

**What to build:** Even if Redis locks or the app logic fail, Postgres rejects every write that would corrupt the ledger: a balance going below its floor, a duplicate reference, a lost version-checked update, or a stream message applied twice. Separately, the hash chain is verified on a schedule, and a mismatch shows up as a metric (source: Q7, Phase 2 items 3 and 6).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] Every update in the balance write repository is version-checked (`WHERE version = ?`), and zero rows updated is handled as a retryable conflict, never ignored. An audit note in the ticket's commit lists each update path checked.
- [ ] A DB CHECK or trigger rejects any balance update that leaves the available balance below 0 when overdraft is not allowed, or below `-overdraft_limit` when it is. The app maps this to the existing insufficient-funds error, not a 500.
- [ ] A `(tenant_id, reference)` unique constraint exists on transactions (added in a migration if missing), and a duplicate insert maps to the existing duplicate-reference / idempotent-replay behaviour.
- [ ] The stream worker records a processed-message key in the same DB transaction as the posting. WHEN the same stream message is delivered again THE SYSTEM SHALL skip it without changing state.
- [ ] The scheduled hash-chain job also runs chain verification per tenant. WHEN verification finds a mismatch THE SYSTEM SHALL set a chain-verify-status metric (per tenant) and log at ERROR, with no PII. A matching chain sets the metric to OK.
- [ ] Tests: ITs that bypass the app (direct SQL as `ledger_app`) and prove the floor check and unique constraint fire; an IT redelivering a stream message twice; an IT that tampers with a chain row and sees the metric flip.
- [ ] D-numbers for "Postgres is the final guard"; CHANGELOG lines.
- [ ] `./gradlew build` and Newman + coverage green.
