# 34: Reindex

**What to build:** An API consumer or operator can rebuild a tenant's search index from Postgres with `POST /search/reindex`, watch progress with `GET /search/reindex`, and is told when a reindex is already running. A platform admin can reindex all tenants, the same job is available as the `reindex` CLI command, and a fresh Typesense with existing ledger data is filled automatically once at start-up.

**Blocked by:** 33: Typesense indexing via outbox and tenant-scoped search

**Status:** ready-for-agent

- [ ] WHEN a tenant caller sends `POST /search/reindex` with `{batch_size}` (default 1000) THE SYSTEM SHALL start a background job for that tenant only and return 202 `{message, progress}` (05 §10, 08 §4).
- [ ] WHEN a platform admin starts a reindex THE SYSTEM SHALL reindex every tenant, each tenant's documents read under that tenant's context so RLS still applies per tenant (08 §4, 07 §1–§2).
- [ ] WHILE a reindex for the same scope is running THE SYSTEM SHALL answer a second `POST /search/reindex` with 409 `SRCH_REINDEX_IN_PROGRESS` and the current `progress` (05 §10, 06 §3).
- [ ] WHEN a client calls `GET /search/reindex` THE SYSTEM SHALL return 200 with the progress of the caller's latest reindex, or 404 `SRCH_REINDEX_NOT_STARTED` if none was started (05 §10).
- [ ] Reindex progress SHALL be stored in Redis under tenant-prefixed keys, so one tenant can never read or block another tenant's reindex (08 §4, 07 §3).
- [ ] The job SHALL walk ledgers, balances, transactions, identities and reconciliations in batches of `batch_size`, upsert into the existing collections, and stop with a failed status after a 30 min timeout (08 §4).
- [ ] WHEN the application starts with search enabled and Postgres has data but the Typesense collections are empty THE SYSTEM SHALL run one reindex automatically on the leader instance (08 §4).
- [ ] WHEN an operator runs `--ledger.command=reindex [--tenant=<id>]` THE SYSTEM SHALL run the same job for that tenant (or all tenants), wait for it, and exit 0 on success or non-zero on failure (09 §5).
- [ ] WHILE search is disabled THE SYSTEM SHALL return 503 `SRCH_FAILED` from both reindex endpoints (08 §4).
- [ ] Tests: the reindex E2E from 10 §4 (drop the Typesense collections, reindex, documents searchable again with identical content); two concurrent starts give one 202 and one 409; tenant A's reindex does not touch tenant B's documents or progress; port Blnk's reindex API scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
