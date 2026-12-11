# 08: Integrations and Secondary Features

## 1. Webhooks
Port of `webhooks.go`.
- **Destination:** the tenant's `webhook_url`, with the tenant's `webhook_headers`. There is one global URL per tenant, as in Jblink. Balance-monitor callbacks also go to this URL.
- **Body:** `{"event": "<name>", "data": <entity JSON>}`. The signature is described in 07 §9.
- **Delivery:** outbox, then the `ledger:q:webhook` queue (concurrency 20), then an HTTP POST through Spring `RestClient` on the JDK `HttpClient` (connect timeout 5 s, read timeout 30 s).
  - Non-2xx and I/O errors are retried with exponential backoff (1 s → 1 h cap, 10 attempts). After that the delivery is dead-lettered and `ledger.webhook.failed` is counted.
- **Ordering:** best effort per aggregate (04 §8). Consumers MUST deduplicate on `data.transaction_id` + `event`.
- **Event catalogue:**

| Event | Trigger | Source |
|---|---|---|
| `transaction.queued` / `.scheduled` | Queued-path acceptance | `webhooks.go:52-56` |
| `transaction.applied` / `.inflight` / `.void` / `.rejected` | Row persisted with that status | `webhooks.go:54-62` |
| `transaction.unknown` | Fallback | `webhooks.go:64` |
| `bulk_transaction.applied` / `.inflight` / `.failed` | Bulk completion | `transaction_bulk.go:210` |
| `balance.created` | Balance created, including indicator auto-create | `balance.go:263` |
| `balance.monitor` | Monitor fired | `balance.go:138` |
| `ledger.created` | | `ledger.go:41` |
| `identity.created` | | `identity.go:42` |
| `ledger.metadata.updated`, `balance.metadata.updated`, `identity.metadata.updated`, `transaction.metadata.updated` | Metadata endpoint | `metadata.go:89-101` |

## 2. Hooks (pre and post transaction)
Port of `internal/hooks/`, with D-5 and D-12.
- **CRUD** goes through the `hooks` table (02 §2.12). The list of active hooks per (tenant, type) is cached in Redis (`RMapCache`, TTL 5 m, evicted on change).
- **Payload:** `{transaction_id, hook_type, timestamp, data:<transaction>}`.
- **Headers:** `X-Jblink-Signature`, `X-Jblink-Timestamp`, `X-Hook-ID`, `X-Hook-Type`.
- **Expected response:** `{success, message, data}`. The response does not change the transaction; it is used only to update `last_success`.
- **Execution:** outbox (`event_type=HOOK`), then the hook queue. Each hook uses its own `timeout` and `retry_count`. `last_run` and `last_success` are updated afterwards.
- **PRE_TRANSACTION** is enqueued at the start of execution and **does not block** the transaction, matching Jblink. An optional future mode `ledger.hooks.pre-blocking=true` would call pre-hooks synchronously with the timeout and reject on `success=false`. It is out of scope for v1, but the interface (`PreTransactionHook` SPI) must allow it.

## 3. Balance monitors
Port of `balance.go:79-172` and `database/balance.go:1469`.
- **Evaluation:** after each committed balance write, through the `MONITOR_EVAL` outbox events (D-2). Jblink evaluates in a goroutine with a pool of 32.
- The monitors for a balance are cached as `monitors:{tenant}:{balanceId}` (TTL 5 m) and evicted on monitor create, update or delete.
  - As built (ticket 28, ruling 9) the key is `ledger:{tenant}:monitors:{balanceId}`. Each `MONITOR_EVAL` row carries the balance's amounts and `version` as of the write (dedup key `<balanceId>:<version>`, aggregate type `balance_monitor`); the dispatcher runs at most `ledger.queue.monitor.concurrency` (32) evaluations at once.
- **Condition:** `compare(balance.<field>, precise_value, operator)`, evaluated on BigInteger values.
- **`level` trigger:** fires `balance.monitor` every time the condition holds.
- **`edge` trigger:** fires only on a false→true transition. This is a compare-and-swap:
```sql
UPDATE ledger.balance_monitors
SET condition_state = :newState, state_version = :balanceVersion, state_changed_at = now()
WHERE monitor_id = :id AND state_version < :balanceVersion
RETURNING condition_state_before   -- via CTE capturing old value
```
  Fire only when the update succeeded and the old state was false and the new state is true. Because webhooks are outboxed, the CAS and the webhook outbox row go in **one DB transaction**. This removes Jblink's "release the state if the enqueue fails" path.
- **Payload:** the monitor (without `call_back_url`), plus the balance snapshot that triggered it.

## 4. Search (Typesense) (removed)
> **Removed by jledger ticket 04 (D-104.1 search).** The routes answer 404 `GEN_NOT_FOUND`; no `INDEX` outbox events are written, and `--ledger.command=reindex` is refused at start-up. This section is kept as history.

Port of `internal/search/`, `index_task.go`, `cmd/server.go:110-269`.
- **Collections:** `ledgers`, `balances`, `transactions`, `identities`, `reconciliations`.
  - Each collection's schema mirrors the entity, plus a `tenant_id` string field (facet).
  - Big integers are indexed as **strings** plus an `int64`/`float` sort field where they fit; port Jblink's schema definitions exactly.
  - `created_at` is indexed as an int64 epoch.
- **Schema migration:** on start-up, the leader instance creates or patches the collections with 5 retries and exponential backoff from 2 s.
- **Indexing:** outbox `INDEX` events go to the `ledger:q:index` queue (concurrency shared with the webhook pool, weight 1:3).
  - The batch import uses `action=upsert`. For a transaction, its balances are indexed first, then the transaction.
  - **Refresh mode** (metadata updates): the task carries only `(collection, id)`, and the worker re-reads Postgres. Tasks are deduped by `index:refresh:{tenant}:{coll}:{id}`.
- **Memory backpressure:** a Typesense 503 or out-of-memory response becomes `SearchBackpressureException`. The task is retried every `backpressure-retry-interval` (5 s), and the retry does **not** count as an attempt.
- **Reindex:**
  - `POST /search/reindex` runs a background job (timeout 30 min, batch 1000) per tenant, or all tenants for a platform admin.
  - Progress is stored in Redis. A second start returns 409.
  - Start-up auto-reindex: if Postgres has data and Typesense is empty, run it once.
- **Disabled mode:** if `ledger.search.typesense.url` is empty, indexing is a no-op and the search endpoints return 503 `SRCH_FAILED`.

## 5. Reconciliation
Port of `reconciliation.go`, `api/reconciliation_api.go`.

### 5.1 Upload
- **CSV** requires the columns `amount, currency, reference, description, date`. **JSON** is an array of the same objects.
- Rows are stored in `external_transactions` with an `upload_id` (`upload_…`), using batched inserts of 1000.
- **URL upload:** SSRF-protected (07 §10) and streamed.
- Response: `{upload_id, record_count, source}`.

### 5.2 Matching rules
- **Criteria:** `field ∈ {amount, date, description, reference, currency}`, `operator ∈ {equals, greater_than, less_than, contains}`.
- **`allowable_drift`:**
  - For amount, a fraction 0–1, giving the range `|ext − int| ≤ drift × ext`.
  - For date, seconds.
  - For `contains` on strings, a Levenshtein similarity percentage (`partialMatch`, `reconciliation.go:1405`).
- A rule matches when **all** its criteria pass. A rule set matches when **any** rule matches (`reconciliation.go:275`).
- Validation (`:1256-1360`): name required, at least one criterion, a valid field, operator and drift.

### 5.3 Strategies
| Strategy | Behaviour |
|---|---|
| `one_to_one` | For each external transaction, find a single internal transaction (APPLIED) within bounds, using a pre-filter from `calculateMatchingBounds` (an amount range, a date range and the currency). The first match wins, and each internal transaction is matched at most once |
| `one_to_many` | One external transaction matches a **group** of internal transactions. Groups are built by `grouping_criteria`, a field such as `meta_data.batch_id`. The group's amount is the sum, its date is the earliest, and its currency is the dominant one |
| `many_to_one` | A group of external transactions, grouped by `grouping_criteria`, matches one internal transaction |

### 5.4 Run
- `POST /reconciliation/start` creates the reconciliation (`recon_…`, status `started`) and runs it asynchronously on a bounded executor. Status moves through `in_progress`, then `completed` or `failed`.
- Progress is checkpointed every `progress-interval` (100) to `reconciliation_progress`, so a restarted run can resume.
- Matches go to `matches` and misses to `unmatched`. Counts are updated at the end.
- Unless `dry_run`, matched internal transactions get these `meta_data` keys: `reconciled=true`, `reconciliation_id`, `reconciled_at`, `external_txn_id`, `reconciliation_amount`.
- **Instant reconciliation:** the external transactions come in the request (at most 10,000). They are stored under a generated `upload_id` and then processed the same way.
- Retries: `max-retries` (3) with `retry-delay` (5 s) for transient failures.

## 6. Fund lineage
Port of `lineage*.go`.
- **Scope:** balances with `track_fund_lineage=true`, which requires an identity. The provider comes from the transaction's `meta_data.JBLINK_LINEAGE_PROVIDER`.
- **Credit into a tracked balance:**
  - Ensure the shadow balance `@{provider}_{identityId}_lineage` and the aggregate balance `@{identityId}_lineage` exist, in the general ledger and the transaction's currency.
  - Upsert the `lineage_mappings` row.
  - Post a shadow transaction from shadow to aggregate, with `reference=<ref>_shadow_<provider>` and `meta_data:{_shadow_for:<txn_id>, _provider, …}`.
- **Debit from a tracked balance:**
  - Allocate the amount across the provider shadows by `allocation_strategy`:
    - **FIFO:** oldest mapping first.
    - **LIFO:** newest first.
    - **PROPORTIONAL:** pro-rata by available amount, capped at available, with the remainder going to the last provider.
  - Post release transactions from aggregate to shadow (`<ref>_release_<provider>`).
  - If the destination is also tracked, post receive transactions (`<ref>_receive_<provider>`).
  - Record `meta_data.JBLINK_FUND_ALLOCATION=[{provider, amount}]` on the original through a metadata update.
- **Inflight:** shadow transactions are created as inflight. When the parent is committed (including partial commits) or voided, the shadows follow (`shadow_commit` and `shadow_void`), keyed by `_shadow_for` with work ID `<parent>_<commitId>_<type>`.
- **Execution:** outbox `LINEAGE` events, written in the same DB transaction as the ledger write. They are processed by the lineage processor, which polls every 1 s, handles batches of 100, uses a 30 s lease and makes at most 5 attempts.
- **Queries:** see 05 §3 (`/balances/{id}/lineage`) and §5 (`/transactions/{id}/lineage`).

## 7. Identities
- CRUD and filtering as in 05 §7. Creation emits `identity.created`.
- Delete is a hard delete. It is blocked with `GEN_CONFLICT` if balances reference the identity. Jblink would fail on the foreign key.

## 8. Accounts and the account-number generator (removed)
> **Removed by jledger ticket 04 (D-104.2 accounts).** The routes answer 404 `GEN_NOT_FOUND`; `V104.1__drop_accounts_and_index_events.sql` drops the table. This section is kept as history.

Port of `account.go:39-160`, with D-7.
- **With `balance_id`:** load the balance and copy `ledger_id`, `identity_id` and `currency` from it, overriding the request.
- **Without it:** require `ledger_id`, `identity_id` and `currency`, and create a new balance first.
- **Name** defaults to the identity's `organization_name`, else `first_name + " " + last_name`.
- **Number and bank:** if they are not provided and `ledger.account-number-generation.enable-auto-generation=true`, call the configured HTTP service (`url`, `timeout`, `headers.Authorization`), which returns `{account_number, bank_name}`. On failure → `ACC_GENERATION_FAILED`.
- Duplicate number in the tenant → `ACC_DUPLICATE`.
- `GET /mocked-account` returns a random 10-digit number with `bank_name: "Jblink Bank"`.

## 9. Backups
- `GET /backup` and `GET /backup-s3` (platform admin only) run `pg_dump` as a subprocess (`ProcessBuilder`), using a `pg_dump` 18 binary in the image.
  - `/backup` writes to `ledger.backup.dir`.
  - `/backup-s3` streams the dump to S3 (AWS SDK v2 multipart, path-style when configured).
  - (ticket 39) The dump is plain SQL named `<yyyy-MM-dd>/<database>-<HHmmss>.sql` (UTC), under the directory or as the object key after `ledger.backup.s3.prefix`. `pg_dump` connects as `ledger_admin` through the libpq environment (`PGPASSWORD`), never command-line arguments. At most one part (`ledger.backup.s3.part-size`, default 8 MB) is held in memory, and a failure at any point, including a non-zero `pg_dump` exit after the last byte, aborts the multipart upload. `ledger.backup.s3.create-bucket` creates a missing bucket (compose turns it on, since the MinIO image has no `mc`). V39.1 grants `ledger_admin` SELECT on every existing table, including Flyway's history table.
  - Errors use the nested backup envelope: 500 `ADMIN_BACKUP_FAILED` `"error creating backup"`, with the cause logged (request ID, no credentials). Tenant credentials, including master keys, get 403 `AUTH_INSUFFICIENT_PERMISSIONS`. Every attempt writes audit event `backup` with `principal`, `target` (`dir`/`s3`), `outcome` and `duration_ms`.
- Production SHOULD rely on managed Postgres PITR. These endpoints exist for parity only.
