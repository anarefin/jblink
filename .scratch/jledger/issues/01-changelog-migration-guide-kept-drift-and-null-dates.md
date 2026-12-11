# 01: Changelog, migration guide, kept drift and null dates

**What to build:** A reader can learn from `CHANGELOG.md` and a new Blnk→Jblink migration guide exactly how Jblink differs from the Blnk contract: the `jblink` renames, every kept drift and, later, every removed feature. Separately, an API caller no longer gets zero-time placeholder dates; a date that is unset is left out of the response. This ticket creates the shared docs that every later ticket appends to (source: `docs/jledger-spec.md` Q2, Q17, Q18, Phase 1 item 9, Phase 2 item 8).

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [ ] `CHANGELOG.md` exists at the repo root with an "Unreleased" section, and later tickets add one line each under Added / Changed / Removed.
- [ ] `docs/migration-blnk-to-jblink.md` exists with three sections: a rename table (headers and env vars → `jblink` names), "Removed features" (empty for now, one row per removal ticket) and "Kept drift" listing every Q2 item: unknown params → 400, limit>100 → 400, the `errors` map shape, `details: null`, TXN_INVALID_AMOUNT / TXN_INVALID_DISTRIBUTION, `bulk_` metadata rejected, detokenize scope gone.
- [ ] Spec A-2 is rewritten to Q2: Blnk API contract kept, `jblink` names for headers and env vars, drift kept and documented.
- [ ] Each kept-drift item, and the Q17 null-date rule, is recorded as a new D-number in the decision log (spec 00-index §4). D-2, D-5, D-7, D-11 and D-12 are marked "superseded by" the matching new decision, or the later removal ticket that supersedes one is named.
- [ ] The "Jblink means Blnk" naming trap is fixed in the 00-index text and in the Redisson balance-locker Javadoc, so neither says the two names are interchangeable.
- [ ] WHEN any balance, transaction, ledger or other response has a date field that was never set THE SYSTEM SHALL omit the field rather than returning a Go zero time (`0001-01-01T00:00:00Z`); the `GO_ZERO_TIME` placeholder is removed from the balance mapper.
- [ ] WHEN a date field is set THE SYSTEM SHALL serialize it unchanged (same format as today).
- [ ] OpenAPI, the contract JSON, the Postman tests that asserted zero times, and the frontend console are updated to match, and the docs drift build passes.
- [ ] Tests: mapper/API-slice tests for omitted and present dates on at least balance and transaction responses.
- [ ] `./gradlew build` green (coverage, ArchUnit, NullAway); Newman suite and `api-tests/coverage.mjs` green; Playwright green.
