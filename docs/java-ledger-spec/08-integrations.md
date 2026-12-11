# 08: Integrations and Secondary Features

## 1. Ledger events
Webhooks were removed by jledger ticket 03 (D-103.1). Since jledger ticket 10 (D-110.1) the writers hand the events below to `LedgerEventSink`, whose implementation `LedgerEventLog` appends each one to the immutable `ledger_events` log (02 §2.17) just before the change's DB transaction commits, with the tenant's next gap-free `seq`. Nothing is sent over HTTP: consumers read `GET /events?after=<seq>&limit=&type=` (05, scope `events:read`) by cursor; see `docs/events.md`. A transaction event's `payload.data` is the transaction as committed. Since jledger ticket 11 (D-111.1) every family carries its aggregate as committed in `payload.data` (inflight commit and void children, REJECTED copies from the single and coalesced paths, ledgers, balances, bulk batches, monitors); `docs/events.md` lists each type with an example payload. Bulk events are written in their own transaction once the batch finishes (D-111.2). The outbox carries internal work only (`ENQUEUE`, `MONITOR_EVAL`, `INFLIGHT_TIMER`), guarded by `OutboxEventTypeTest`.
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
| `ledger.metadata.updated`, `balance.metadata.updated`, `transaction.metadata.updated` | Metadata endpoint | `metadata.go:89-101` |

`identity.created` and `identity.metadata.updated` went with identities (jledger ticket 05, D-105.1).

## 2. Hooks (pre and post transaction)
Removed by jledger ticket 03 (D-103.1/D-103.2). Jblink has no hooks and no pre-transaction hook step.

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
  Fire only when the update succeeded and the old state was false and the new state is true. The CAS and the `balance.monitor` ledger event go in **one DB transaction**; the event goes to `LedgerEventSink`, a no-op until jledger ticket 10, so today a monitor only records its edge state. This removes Jblink's "release the state if the enqueue fails" path.
- **Payload:** the monitor (without `call_back_url`), plus the balance snapshot that triggered it.

## 4. Search (Typesense) (removed)
> **Removed by jledger ticket 04 (D-104.1 search).** The routes answer 404 `GEN_NOT_FOUND`; no `INDEX` outbox events are written, and `--ledger.command=reindex` is refused at start-up. This section is kept as history.

Port of `internal/search/`, `index_task.go`, `cmd/server.go:110-269`.
- **Collections:** `ledgers`, `balances`, `transactions`, `identities`, `reconciliations`.
  - Each collection's schema mirrors the entity, plus a `tenant_id` string field (facet).
  - Big integers are indexed as **strings** plus an `int64`/`float` sort field where they fit; port Jblink's schema definitions exactly.
  - `created_at` is indexed as an int64 epoch.
- **Schema migration:** on start-up, the leader instance creates or patches the collections with 5 retries and exponential backoff from 2 s.
- **Indexing:** outbox `INDEX` events go to the `ledger:q:index` queue (its own concurrency setting).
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
Removed by jledger ticket 02 (Q14/15, D-102.2): fund lineage and fund allocation are no longer part of Jblink. The routes `GET /balances/{id}/lineage` and `GET /transactions/{id}/lineage` answer 404 `GEN_NOT_FOUND`, and `POST /balances` refuses `track_fund_lineage` and `allocation_strategy` as unknown parameters (400 `BAL_VALIDATION_ERROR`, D-16).

## 7. Identities
Removed by jledger ticket 05 (Q8, Q14/15, D-105.1): identities, PII tokenization and the KMS key provider are no longer part of Jblink. Every `/identities` route and `PUT /balances/{id}/identity` answer 404 `GEN_NOT_FOUND`; V105.1 drops `ledger.identity`. Products own PII. No PII in `meta_data` (Q8): products own personal data; Jblink stores no identities.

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
Removed by jledger ticket 02 (Q14/15, D-102.1): the backup API is gone. Use the database platform's own backups (managed PostgreSQL point-in-time recovery, or `pg_dump` run by the operator). `GET /backup` and `GET /backup-s3` answer 404 `GEN_NOT_FOUND`. MinIO stays in `docker-compose.yaml` for the planned bulk export (Q11).
