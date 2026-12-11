# 02: Data Model (PostgreSQL 18)

This is the final-state schema. It ports Jblink's 41 migrations in `sql/` to a single Flyway baseline (`V1__baseline.sql`), with every change after that as a new numbered migration. The schema is `ledger`. Jblink is single-tenant (ADR 0005): there is no `tenants` table, no `tenant_id` column and no row-level security. One database holds one ledger.

## 1. Conventions
- **Numbers:** monetary columns use `NUMERIC(78,0)` (minor units, up to 256-bit). Jblink uses unbounded `NUMERIC` (`sql/1741885443.sql`).
- **Timestamps:** `TIMESTAMPTZ`, always written in UTC. Jblink uses `TIMESTAMP` holding UTC wall-clock time (`database/balance.go:1766` comment). The API serializes them as RFC 3339 with an offset, so clients see the same values.
- **Keys:** an internal `id BIGINT GENERATED ALWAYS AS IDENTITY` primary key. Public IDs are `TEXT UNIQUE`. Public IDs are globally unique UUIDs, so foreign keys reference the public ID column alone.
- **Business uniqueness is global (D-10):** `reference`, `(indicator, currency)`, the hash chain's `chain_seq`, `eod_runs.business_date`, the outbox dedup key and the event dedup key are each unique across the whole database.
- **JSON:** `meta_data` is `JSONB NOT NULL DEFAULT '{}'`.

## 2. Tables

### 2.1 tenants (removed)
Removed by ADR 0005 (single tenant, mTLS). Settings that used to live on a tenant row are now application configuration (for example the business timezone, `JBLINK_TIMEZONE`, 09).

### 2.2 ledgers (`sql/1708676327.sql`)
```sql
CREATE TABLE ledger.ledgers (
  id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  ledger_id  TEXT NOT NULL UNIQUE,
  name       TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data  JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX ON ledger.ledgers (created_at DESC);
```
`general_ledger_id` is a reserved ledger. It is stored as `ledger_id = 'general_ledger_id'` and is inserted by the migration that creates the table (`V3.1__ledgers.sql`), so it exists from the start.

### 2.3 identity (removed)
> **Removed by jledger ticket 05 (D-105.1 identities).** The routes answer 404 `GEN_NOT_FOUND`; `V105.1__drop_identity_and_tokenization.sql` drops the table. This section is kept as history. It also drops `balances.identity_id` with `balances_identity_id_fkey` and its two indexes. No PII in `meta_data` (Q8): products own personal data; Jblink stores no identities.

```sql
CREATE TABLE ledger.identity (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  identity_id TEXT NOT NULL UNIQUE,
  identity_type TEXT, first_name TEXT, last_name TEXT, other_names TEXT, gender TEXT,
  dob DATE, email_address TEXT, phone_number TEXT, nationality TEXT, organization_name TEXT,
  category TEXT, street TEXT, country TEXT, state TEXT, post_code TEXT, city TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX ON ledger.identity (created_at DESC);
CREATE INDEX ON ledger.identity (country, created_at DESC);
```
Jblink declares `first_name` and `last_name` NOT NULL but never validates them on the API, so this schema makes them nullable to allow organisation identities. Tokenized values are stored in the same columns as `TEXT`.
- As built (`V29.1__identity.sql`, ticket 29): the table above, `ledger_app` may DELETE (hard delete, 08 §7), and `balances_identity_id_fkey` ties `balances.identity_id` to it (ruling 3).

### 2.4 balances
```sql
CREATE TABLE ledger.balances (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  balance_id TEXT NOT NULL UNIQUE,
  ledger_id TEXT NOT NULL REFERENCES ledger.ledgers(ledger_id),
  indicator TEXT,
  currency TEXT NOT NULL,
  precision BIGINT CHECK (precision >= 1),               -- D-15; NULL until fixed by creation or first transaction
  balance                 NUMERIC(78,0) NOT NULL DEFAULT 0,
  credit_balance          NUMERIC(78,0) NOT NULL DEFAULT 0 CHECK (credit_balance >= 0),
  debit_balance           NUMERIC(78,0) NOT NULL DEFAULT 0 CHECK (debit_balance >= 0),
  inflight_balance        NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_credit_balance NUMERIC(78,0) NOT NULL DEFAULT 0 CHECK (inflight_credit_balance >= 0),
  inflight_debit_balance  NUMERIC(78,0) NOT NULL DEFAULT 0 CHECK (inflight_debit_balance >= 0),
  version BIGINT NOT NULL DEFAULT 1,
  inflight_expires_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data JSONB NOT NULL DEFAULT '{}',
  CONSTRAINT bal_eq    CHECK (balance = credit_balance - debit_balance),
  CONSTRAINT bal_if_eq CHECK (inflight_balance = inflight_credit_balance - inflight_debit_balance),
  CONSTRAINT uq_indicator_currency UNIQUE (indicator, currency)
);
CREATE INDEX ON ledger.balances (created_at DESC);
CREATE INDEX ON ledger.balances (ledger_id);
CREATE INDEX ON ledger.balances (currency);
```
- The `bal_eq` and `bal_if_eq` CHECK constraints are new, and enforce BAL-1 and BAL-2 in the database.
- As built (`V7.1__balances.sql`, ticket 07): the non-negative and precision CHECKs are named (`bal_credit_nonneg`, `bal_debit_nonneg`, `bal_inflight_credit_nonneg`, `bal_inflight_debit_nonneg`, `bal_precision_positive`; `bal_allocation_strategy` went with its column in V102.1). `identity_id` (with no foreign key until ticket 29) was dropped by V105.1 (D-105.1). A `BEFORE UPDATE` trigger `balances_guard_immutable` refuses any change of `currency`, and any change of a `precision` once it is set (D-15); NULL → value stays allowed for the first transaction. `ledger_app` gets no DELETE. The reconcile trigger below needs `transactions`; ticket 08 created that table but left the trigger out, because it is not on the apply path (it is an admin reconciliation; it comes with the reconciliation tickets).
- **Reconcile trigger** (port of `sql/1742101752.sql`): `BEFORE UPDATE`. When `NEW.meta_data->>'JBLINK_RUN_RECONCILIATION' = 'SOURCE'`, it recomputes `debit_balance`, `credit_balance` and `balance` from `SUM(COALESCE(precise_amount, amount))` over **APPLIED** transactions. It then removes the flag and writes `meta_data.JBLINK_RECONCILIATION_RESULT`. The trigger is kept for parity, and the same logic is exposed as an admin operation.

### 2.5 accounts (removed)
> **Removed by jledger ticket 04 (D-104.2 accounts).** The routes answer 404 `GEN_NOT_FOUND`; `V104.1__drop_accounts_and_index_events.sql` drops the table. This section is kept as history.

```sql
CREATE TABLE ledger.accounts (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  account_id TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL, number TEXT NOT NULL, bank_name TEXT NOT NULL, currency TEXT NOT NULL,
  ledger_id TEXT NOT NULL REFERENCES ledger.ledgers(ledger_id),
  identity_id TEXT NOT NULL REFERENCES ledger.identity(identity_id),
  balance_id TEXT NOT NULL REFERENCES ledger.balances(balance_id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data JSONB NOT NULL DEFAULT '{}',
  UNIQUE (number)
);
```

### 2.6 balance_monitors (`sql/1713790634.sql`, `1715045770`, `1788542465`, `1788542466`)
```sql
CREATE TABLE ledger.balance_monitors (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  monitor_id TEXT NOT NULL UNIQUE,
  balance_id TEXT NOT NULL REFERENCES ledger.balances(balance_id),
  field TEXT NOT NULL CHECK (field IN ('debit_balance','credit_balance','balance',
        'inflight_debit_balance','inflight_credit_balance','inflight_balance')),
  operator TEXT NOT NULL CHECK (operator IN ('>','<','>=','<=','=','!=')),
  value NUMERIC NOT NULL,                       -- Jblink: DOUBLE PRECISION
  precision BIGINT NOT NULL DEFAULT 1,
  precise_value NUMERIC(78,0) NOT NULL,
  description TEXT,
  call_back_url TEXT,
  trigger_type TEXT NOT NULL DEFAULT 'edge' CHECK (trigger_type IN ('edge','level')),
  condition_state BOOLEAN NOT NULL DEFAULT FALSE,
  state_version BIGINT NOT NULL DEFAULT 0,
  state_changed_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ON ledger.balance_monitors (balance_id);
```

### 2.7 transactions
```sql
CREATE TABLE ledger.transactions (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,           -- apply order (ID-5)
  transaction_id TEXT NOT NULL UNIQUE,
  parent_transaction TEXT,                                      -- no FK (Jblink parity; may reference bulk_ ids)
  source TEXT REFERENCES ledger.balances(balance_id),
  destination TEXT REFERENCES ledger.balances(balance_id),
  reference TEXT NOT NULL,
  amount NUMERIC NOT NULL,
  precise_amount NUMERIC(78,0) NOT NULL,
  precision BIGINT NOT NULL DEFAULT 1,
  currency TEXT NOT NULL,
  description TEXT,
  status TEXT NOT NULL CHECK (status IN ('QUEUED','SCHEDULED','APPLIED','INFLIGHT','VOID','REJECTED')),
  hash TEXT,
  allow_overdraft BOOLEAN NOT NULL DEFAULT FALSE,               -- D-9
  overdraft_limit NUMERIC,                                      -- D-9
  inflight BOOLEAN NOT NULL DEFAULT FALSE,                      -- D-9
  atomic BOOLEAN NOT NULL DEFAULT FALSE,                        -- D-9
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  effective_date TIMESTAMPTZ NOT NULL,
  scheduled_for TIMESTAMPTZ,
  inflight_expiry_date TIMESTAMPTZ,
  inflight_commit_date TIMESTAMPTZ,
  meta_data JSONB NOT NULL DEFAULT '{}',
  chain_seq BIGINT, chain_prev_hash CHAR(64), chain_hash CHAR(64),
  request_fingerprint BYTEA,                                    -- D-13; SHA-256 of the request (03 §3.1). Null on derived rows and rows created before the migration
  CONSTRAINT uq_txn_reference UNIQUE (reference),
  CONSTRAINT src_ne_dst CHECK (source IS DISTINCT FROM destination)
);
```
Indexes (ported from `sql/1768315575.sql`, `1780963200`, `1781162329`, `1770611011`):
```sql
CREATE INDEX ON ledger.transactions (parent_transaction, status);
CREATE INDEX ON ledger.transactions (parent_transaction, created_at DESC);
CREATE INDEX ON ledger.transactions (status);
CREATE INDEX ON ledger.transactions (source, created_at);
CREATE INDEX ON ledger.transactions (destination, created_at);
CREATE INDEX ON ledger.transactions (currency, created_at DESC) INCLUDE (precision);
CREATE INDEX ON ledger.transactions (created_at DESC) WHERE status <> 'QUEUED';
CREATE INDEX ON ledger.transactions (created_at) WHERE status = 'QUEUED';
CREATE INDEX ON ledger.transactions (source, currency, created_at) WHERE status = 'QUEUED';
CREATE INDEX ON ledger.transactions (destination, currency, created_at) WHERE status = 'QUEUED';
CREATE INDEX ON ledger.transactions (source, id) WHERE status = 'APPLIED';       -- balance replay
CREATE INDEX ON ledger.transactions (destination, id) WHERE status = 'APPLIED';  -- balance replay
CREATE INDEX ON ledger.transactions USING GIN (meta_data jsonb_path_ops);
CREATE INDEX ON ledger.transactions ((meta_data->>'QUEUED_PARENT_TRANSACTION'));
CREATE INDEX ON ledger.transactions ((meta_data->>'_shadow_for'));
CREATE UNIQUE INDEX ON ledger.transactions (chain_seq) WHERE chain_seq IS NOT NULL;
CREATE INDEX ON ledger.transactions (id) WHERE chain_seq IS NULL;
```
**Immutability trigger** (port of `prevent_transaction_update`, `sql/1781162328.sql`): `BEFORE UPDATE`, which raises `check_violation` if any column other than `meta_data`, `chain_seq`, `chain_prev_hash` or `chain_hash` changes (using `IS DISTINCT FROM`). `BEFORE DELETE` always raises.

### 2.8 transaction_journal (audit; `sql/1742100059.sql`)
```sql
CREATE TABLE ledger.transaction_journal (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  transaction_id TEXT NOT NULL,
  action_type TEXT NOT NULL CHECK (action_type IN ('INSERT','UPDATE','DELETE')),
  client_addr INET, backend_pid INT,
  timestamp TIMESTAMPTZ NOT NULL DEFAULT now(),
  old_data JSONB, new_data JSONB, succeeded BOOLEAN
);
```
This table is filled by an `AFTER INSERT OR UPDATE` trigger on `transactions`.

- As built (`V8.1__transactions_and_journal.sql`, ticket 08): `request_fingerprint` exists from the start (ticket 09 fills it). Extra named CHECKs `txn_status` and `txn_precision_positive`. The immutability trigger `transactions_guard_immutable` compares the whole row minus `meta_data` and the chain columns (`to_jsonb(NEW) - … IS DISTINCT FROM to_jsonb(OLD) - …`), so a column added later is protected without editing it; it is `BEFORE UPDATE OR DELETE`, and a DELETE always raises, even for the superuser. The journal trigger `transactions_journal` runs as the writing role; `ledger_app` gets SELECT and INSERT only on `transaction_journal`. The caller's SPIFFE ID (the identity from its mTLS certificate, ADR 0005) is recorded as the actor in the audit trail. `ledger_app` gets SELECT, INSERT and UPDATE (for `meta_data`) on `transactions`, never DELETE. Balance amounts are written only by `BalanceWriteRepository`'s version-checked native UPDATE, whose SET clause never names `currency` or another key column.

### 2.9 balance_snapshots (`sql/1740373196.sql`, `1793212597.sql`)
```sql
CREATE TABLE ledger.balance_snapshots (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  balance_id TEXT NOT NULL REFERENCES ledger.balances(balance_id),
  ledger_id TEXT NOT NULL REFERENCES ledger.ledgers(ledger_id),
  balance NUMERIC(78,0) NOT NULL, credit_balance NUMERIC(78,0) NOT NULL, debit_balance NUMERIC(78,0) NOT NULL,
  inflight_balance NUMERIC(78,0) NOT NULL, inflight_credit_balance NUMERIC(78,0) NOT NULL, inflight_debit_balance NUMERIC(78,0) NOT NULL,
  currency TEXT NOT NULL,
  snapshot_time TIMESTAMPTZ NOT NULL,
  last_tx_id TEXT, last_tx_seq BIGINT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  meta_data JSONB NOT NULL DEFAULT '{}'
);
CREATE UNIQUE INDEX uq_snapshot_balance_day ON ledger.balance_snapshots (balance_id, ((snapshot_time AT TIME ZONE 'UTC')::date));  -- one per balance per UTC day
CREATE INDEX ON ledger.balance_snapshots (balance_id, snapshot_time DESC);
CREATE INDEX ON ledger.balance_snapshots (ledger_id, snapshot_time);
```
- An immutability trigger allows only `meta_data` to change.
- The snapshot routine (port of `take_daily_balance_snapshots_batched(batch_size)`) is implemented in Java (03 §11). It MAY stay a SQL function.

### 2.10 chain_state (`sql/1781162328.sql`)
```sql
CREATE TABLE ledger.chain_state (
  chain_key TEXT NOT NULL DEFAULT 'global',
  last_seq BIGINT NOT NULL DEFAULT 0,
  head_hash CHAR(64) NOT NULL DEFAULT repeat('0',64),
  genesis_hash CHAR(64) NOT NULL DEFAULT repeat('0',64),
  genesis_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (chain_key)
);
```
There is one chain for the whole ledger, `chain_key = 'global'`, seeded by `V32.1__chain_state.sql`. This matches Blnk's single global chain.

### 2.11 api_keys (removed)
Removed by ADR 0005 (single tenant, mTLS). Jblink stores no caller credentials: callers are identified by their mTLS client certificate (07).

### 2.12 hooks
The table was dropped by V103.1. Removed by jledger ticket 03 (D-103.1/D-103.2).

### 2.13 Reconciliation tables (`sql/1721922047.sql`, `1765154909.sql`)
```sql
CREATE TABLE ledger.reconciliations (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  reconciliation_id TEXT NOT NULL UNIQUE, upload_id TEXT NOT NULL, status TEXT NOT NULL,
  matched_transactions INT NOT NULL DEFAULT 0, unmatched_transactions INT NOT NULL DEFAULT 0,
  is_dry_run BOOLEAN NOT NULL DEFAULT FALSE, started_at TIMESTAMPTZ, completed_at TIMESTAMPTZ);
CREATE TABLE ledger.external_transactions (id TEXT PRIMARY KEY,
  amount NUMERIC NOT NULL, reference VARCHAR(255), currency TEXT, description TEXT,
  date TIMESTAMPTZ, source VARCHAR(255), upload_id TEXT NOT NULL);
CREATE TABLE ledger.matches (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  external_transaction_id TEXT NOT NULL, internal_transaction_id TEXT NOT NULL,
  reconciliation_id TEXT NOT NULL, amount NUMERIC NOT NULL, date TIMESTAMPTZ);
CREATE TABLE ledger.unmatched (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  external_transaction_id TEXT NOT NULL, reconciliation_id TEXT NOT NULL, date TIMESTAMPTZ);
CREATE TABLE ledger.reconciliation_progress (reconciliation_id TEXT PRIMARY KEY,
  processed_count BIGINT NOT NULL DEFAULT 0, last_processed_external_txn_id TEXT);
CREATE TABLE ledger.matching_rules (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  rule_id TEXT NOT NULL UNIQUE, name VARCHAR(255) NOT NULL, description TEXT, criteria JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now());
CREATE INDEX ON ledger.external_transactions (upload_id);
CREATE INDEX ON ledger.reconciliations (upload_id);
CREATE INDEX ON ledger.matches (reconciliation_id);
```
Jblink uses `NUMERIC(12,2)` for `matches.amount`. This service uses unbounded `NUMERIC`.
As built (ticket 35, `V35.1__reconciliation.sql`): `external_transactions.id` is the statement's own id (or a generated `ext_<uuidv7>`), so its key is `PRIMARY KEY (upload_id, id)` instead of a global `id`; a repeated id within one upload fails that upload. `reconciliations.status` has a CHECK on the four statuses.

As built (ticket 36, `V36.1__reconciliation_runs.sql`): `reconciliations` gains `strategy` (CHECK on the three strategies), `grouping_criteria` and `matching_rules` JSONB (a snapshot of the rules' criteria taken at start, so a resumed run matches as the first attempt did), plus a partial index on open runs for the worker poll. `matches` is unique on `(reconciliation_id, internal_transaction_id, external_transaction_id)` and `unmatched` on `(reconciliation_id, external_transaction_id)`. `reconciliation_progress.last_processed_external_txn_id` is the last external id (`one_to_one`, `one_to_many`) or external group key (`many_to_one`), in `COLLATE "C"` order, committed with the step it covers.

### 2.14 lineage_mappings
Removed by jledger ticket 02 (Q14/15, D-102.2): fund lineage and fund allocation are no longer part of Jblink. `V102.1__drop_lineage_and_backup.sql` drops the table (created by V37.1), the outbox index for pending LINEAGE events, any undelivered LINEAGE events and the balance columns `track_fund_lineage` and `allocation_strategy`.

### 2.15 outbox_events (new, D-2; replaces and generalizes Jblink's `lineage_outbox`)
```sql
CREATE TABLE ledger.outbox_events (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  event_type TEXT NOT NULL,        -- ENQUEUE | MONITOR_EVAL (INDEX removed, D-104.1; LINEAGE removed, D-102.2; WEBHOOK and HOOK removed, D-103.1/D-103.2)
  aggregate_type TEXT NOT NULL,    -- transaction | balance | ledger | reconciliation | bulk (identity removed, D-105.1)
  aggregate_id TEXT NOT NULL,
  dedup_key TEXT,                  -- e.g. lineage: transaction_id
  payload JSONB NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','completed','failed')),
  attempts INT NOT NULL DEFAULT 0,
  max_attempts INT NOT NULL DEFAULT 5,
  next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  locked_until TIMESTAMPTZ,
  last_error TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  processed_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX ON ledger.outbox_events (event_type, dedup_key) WHERE dedup_key IS NOT NULL AND status <> 'completed';
CREATE INDEX ON ledger.outbox_events (next_attempt_at, id) WHERE status IN ('pending','processing');
CREATE INDEX ON ledger.outbox_events (status) WHERE status = 'failed';
```
- Completed rows are purged after `ledger.outbox.retention` (default 7 days).
- As built (`V13.1__outbox_events.sql`, ticket 13): named CHECKs `outbox_event_type`, `outbox_status` and `outbox_attempts`, the indexes are named (`outbox_events_dedup_idx`, `_due_idx`, `_failed_idx`) plus `outbox_events_completed_idx` on `processed_at` for the purge. Requests write events in their own transaction and the relay delivers them, both as `ledger_app`. ENQUEUE rows use `aggregate_type = 'balance'` and `aggregate_id` = the source balance, so the relay's per-aggregate order is the partition order; `dedup_key` and `payload.transaction_id` are the queue copy's id, and `payload` adds `source_balance_id` to the task fields.

### 2.16 Platform tables
- **`ledger.queue_partition_leases`** (04 §4): `(partition INT PRIMARY KEY, owner TEXT, lease_until TIMESTAMPTZ)`. This is optional; it is used only if leases live in Postgres instead of Redis.
- **`ledger.flyway_schema_history`**: managed by Flyway.

### 2.17 ledger_events (jledger ticket 10, D-110.1)
`V110.1__ledger_events.sql`. The immutable event log that replaced webhooks:
```sql
ledger_events(id BIGINT GENERATED ALWAYS AS IDENTITY, event_id UUID,
  seq BIGINT, type TEXT, aggregate_type TEXT, aggregate_id TEXT, payload JSONB, occurred_at TIMESTAMPTZ,
  PRIMARY KEY (id, occurred_at)) PARTITION BY RANGE (occurred_at);
ledger_event_counters(last_seq BIGINT);                                    -- exactly one row for the whole ledger
ledger_event_keys(dedup_key, seq, PRIMARY KEY (dedup_key), UNIQUE (seq));
```
Monthly partitions `ledger_events_YYYY_MM` are created by `ledger.ensure_ledger_events_partitions(months_ahead)` (SECURITY DEFINER; run by the migration for 12 months and by the app at start-up and daily for 3), with `ledger_events_default` catching any month without one. `ledger_events` and `ledger_event_keys` are append-only (trigger for every role, UPDATE/DELETE/TRUNCATE revoked from `ledger_app`). `seq` is one gap-free sequence for the whole ledger. A partitioned table cannot carry a unique index without its partition key, so `ledger_event_keys` holds the global uniqueness of `seq` and of the writer's dedup key. Retention is at least seven years: no deletes.

## 3. Database roles
Jblink has no row-level security: one database holds one ledger, so there are no rows to hide from the application (ADR 0005).
- `ledger_owner` owns the schema and runs Flyway.
- `ledger_app` is the runtime role for the API and workers. It gets explicit per-table grants in the migration that creates each table, and never gets DELETE or TRUNCATE on money tables (D-106).
- `jblink_cdc` is the replication role used by Debezium for change data capture (`V113.1__cdc_publication.sql`, 08).

There is one connection pool, as `ledger_app`. The caller's identity (its SPIFFE ID, from the mTLS client certificate) is set as the transaction-local setting `app.actor`, so audit triggers such as `metadata_history` can record who made a change.

## 4. Seed data
The migrations insert the fixed rows once: the general ledger (`ledger_id = 'general_ledger_id'`, `name = 'General Ledger'`, `V3.1`), the one `chain_state` row (`chain_key = 'global'`, `V32.1`) and the one `ledger_event_counters` row (`V110.1`).
