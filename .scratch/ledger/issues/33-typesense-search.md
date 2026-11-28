# 33: Typesense indexing via outbox and tenant-scoped search

**What to build:** Ledgers, balances and transactions written in Postgres show up in Typesense shortly after commit, delivered at least once through the transactional outbox, and metadata updates refresh the indexed document. An API consumer can query them with Jblink's `POST /search/{collection}` and `POST /multi-search`, and only ever sees documents of their own tenant, however they write `filter_by`. With no Typesense URL configured, indexing is a silent no-op and search endpoints say search is unavailable.

**Blocked by:** 11: Transaction get/list/filter and metadata updates, 13: Queued transaction accepted with outbox relay

**Status:** done

- [ ] WHEN the application starts with `ledger.search.typesense.url` set THE SYSTEM SHALL, on the leader instance only, create or patch the collections `ledgers`, `balances`, `transactions`, `identities` and `reconciliations`, retrying 5 times with exponential backoff from 2 s; each schema mirrors Jblink's, adds a `tenant_id` facet, indexes big integers as strings plus an int64/float sort field where they fit, and `created_at` as int64 epoch (08 §4).
- [ ] WHEN a ledger, balance or transaction is created or changed THE SYSTEM SHALL write an `INDEX` outbox event in the same DB transaction, and the relay SHALL deliver it to the `ledger:q:index` queue, whose consumer batch-imports with `action=upsert`, indexing a transaction's balances before the transaction itself (08 §4, 04 §8, D-2).
- [ ] WHEN entity metadata is updated THE SYSTEM SHALL enqueue a refresh task carrying only `(collection, id)`, deduplicated per tenant, collection and id, and the worker SHALL re-read the row from Postgres under that tenant before upserting (08 §4, 05 §9).
- [ ] WHEN Typesense answers 503 or out-of-memory THE SYSTEM SHALL retry the task every `ledger.search.backpressure-retry-interval` (5s) without counting an attempt, and increment `ledger.search.backpressure.retry.total` (08 §4, 09 §2).
- [ ] WHEN a client calls `POST /search/{collection}` with Typesense search parameters THE SYSTEM SHALL pass the Typesense response through with status 201, and `POST /multi-search` SHALL return 200; both need only `search:read` scope (05 §10, 07 §5).
- [ ] WHEN any search or multi-search request is executed THE SYSTEM SHALL combine the client's `filter_by` with `tenant_id:=<caller tenant>` so the client expression cannot widen it (for example a client `||` clause or its own `tenant_id` filter), and SHALL query with a Typesense scoped search key that embeds the same filter (05 §10, 07 §3).
- [ ] WHEN the collection is unknown or the search parameters are invalid THE SYSTEM SHALL return 400 `SRCH_QUERY_INVALID`; WHEN Typesense fails THE SYSTEM SHALL return `SRCH_FAILED` (06 §3).
- [ ] WHILE `ledger.search.typesense.url` is empty THE SYSTEM SHALL make indexing a no-op (outbox `INDEX` events complete without error) and search endpoints SHALL return 503 `SRCH_FAILED`; readiness SHALL include a `typesense` check only when search is enabled (08 §4, 09 §2).
- [ ] Identity and reconciliation documents SHALL be indexed by the same mechanism where those features exist; otherwise leave the event hook in place for tickets 29 and 35/36 to emit (08 §4).
- [ ] Tests: a cross-tenant leak test (10 §5 phase 7) where tenant B's search, with and without a hostile `filter_by`, never returns tenant A's documents; an outbox-to-Typesense E2E in compose showing a committed transaction becomes searchable; search contract tests against Jblink fixtures for status codes and response shape; port Jblink's `internal/search` and `index_task` scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
