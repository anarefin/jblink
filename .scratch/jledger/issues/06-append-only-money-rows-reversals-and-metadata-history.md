# 06: Append-only money rows, linked reversals and metadata history

**What to build:** Committed money can never be edited or deleted, even by the app's own DB role. The only way to correct a transaction is a linked reversal, which posts the opposite transaction and can happen once. Every metadata change on a ledger, balance or transaction is versioned and can be read back as a history (source: Q4, Phase 2 items 1–2).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] The existing immutability triggers on `transactions` and `balances` are extended in a new migration: WHEN an UPDATE changes a committed transaction's amount, precise amount, currency, source, destination or a final status THE SYSTEM SHALL raise an error. Allowed transitions (inflight → applied/void, queued → applied/rejected) still work.
- [ ] `DELETE` on money tables (transactions, journal/postings, balances) is revoked from `ledger_app`; a test as `ledger_app` shows DELETE fails.
- [ ] WHEN a caller requests a reversal of an applied transaction (a new endpoint or flag; the choice is recorded as a D-number) THE SYSTEM SHALL post a new transaction with source and destination swapped, the same amount and currency, `parent_transaction` = the original and `meta_data.reversal_of` = the original ID, and return it.
- [ ] WHEN a transaction already has a reversal, or the target is itself a reversal, not applied, or unknown THE SYSTEM SHALL reject the request with a documented error code (409 / 400 / 404), and concurrent double-reversal requests yield exactly one reversal.
- [ ] A new `metadata_history` table (tenant-scoped with RLS, append-only) gets a row from a DB trigger on every `meta_data` change of a ledger, balance or transaction: entity type and id, who (app user / key id from the session setting), when, old and new value.
- [ ] `GET /{ledgers|balances|transactions}/{id}/metadata/history` returns the entries oldest first with pagination, under the entity's read scope; it is tenant-isolated and returns 404 for an unknown entity.
- [ ] OpenAPI, Postman (reversal + history requests), frontend registry/console and documentation are updated; D-numbers and CHANGELOG lines added.
- [ ] Tests: trigger ITs for each immutable column; DELETE-revoked IT; reversal API + concurrency IT; metadata-history trigger and endpoint ITs, including an RLS isolation test.
- [ ] `./gradlew build`, Newman + coverage, Playwright and docs drift build green.
