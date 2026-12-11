# Jledger spec: making Jblink a production-grade ledger

Audience: engineers cutting tickets from this spec and implementing them. Each phase lists its tickets and the gate that must pass before the phase is done. Decisions come from the design review on 2026-12-11 and build on `docs/blnk-vs-jblink.html`.

## Context
`docs/blnk-vs-jblink.html` shows Jblink at engine parity with Blnk, plus outbox, strict FIFO and idempotent replay. To make it a production-grade ledger for SaaS lending and MFS/wallets, the design review on 2026-12-11 decided to trim it to a core engine, make Postgres the binding correctness guard, replace push integrations with an immutable event log, and scale hot accounts to 3K TPS. Deployment target is K8s + managed PG/Redis later; **this spec targets laptop docker-compose for development and demos**. Tickets are cut from this spec, one per numbered item.

> Note (2026-12-11): ADR 0005 later made Jblink single-tenant, with callers identified only by mTLS (a client certificate whose SPIFFE ID maps to the roles `poster`, `reader`, `ops_recon` and `admin`). Decisions and tickets below are updated to that rule; the ones it replaced are marked "Superseded by ADR 0005".

## Decisions (record each new one as a D-number in `docs/java-ledger-spec/00-index.md` §4)
| # | Decision |
|---|---|
| Q1 | **Superseded by ADR 0005.** Single-tenant: one ledger per deployment, no tenant concept anywhere. Callers are authenticated only by mTLS |
| Q2 | Blnk API contract kept; `jblink` names for headers and env vars. Existing drift is **kept and documented** (unknown params 400, limit>100 400, `errors` map shape, `details:null`, TXN_INVALID_AMOUNT/DISTRIBUTION, bulk_ metadata rejected, detokenize scope gone with identities). Rewrite A-2 |
| Q3 | Engine only; no GL, chart of accounts or periods |
| Q4 | Strict append-only: no UPDATE or DELETE of committed money rows; corrections are linked reversals; metadata edits versioned; scheduled hash-chain verify with alert |
| Q5/Q12a | 3K TPS sustained and 6K burst across the ledger; sync p99 < 150 ms; queued end-to-end p99 < 2 s |
| Q7 | Postgres is the final correctness guard; Redis is a performance layer only |
| Q8 | Bangladesh Bank audit trail (≥7 y retention, immutable) and data protection. Maker-checker is the products' job. Identities dropped, so products own PII; document "no PII in meta_data" |
| Q9 | Build Grafana dashboards, Prometheus alert rules and pool/queue env mapping (the bootstrap env vars are superseded by ADR 0005: the only business setting is `JBLINK_TIMEZONE`). Formally drop Slack appender, cloud DSN, SSL/telemetry vars |
| Q10 | FX = atomic paired single-currency legs through per-currency `@fx-<CCY>` position balances, with the rate in metadata. Documented pattern; no engine conversion |
| Q11 | EOD snapshots in the business timezone `JBLINK_TIMEZONE` (default `UTC`; the per-tenant timezone is superseded by ADR 0005) that are immutable, followed by an integrity check (Σ balances per currency = 0, chain verified), plus a bulk export job (CSV to MinIO/S3) |
| Q12 | Hot accounts: opt-in per balance, fixed `shard_count` ∈ {8,16,32,64} (default 32), immutable. Credits spread by hash. Debits pick a shard, then another, then a slow path that locks all shards in sorted order. Background rebalancer posts auditable zero-sum transfers. Overdraft checked on the aggregate. Batch-through-`@clearing` pattern for disbursements |
| Q13 | **Webhooks and hooks removed.** New immutable `ledger_events` log written in the commit tx. Delivery: pull feed `GET /events?after=<cursor>` and Debezium (outbox event router) → **Kafka** in compose profile `cdc` |
| Q14/15 | **Removed:** Typesense `/search`, identities + tokenization + KMS, accounts (+ mocked + generator), backup API, **lineage / fund allocation**. **Kept:** reconciliation, balance monitors (emit events) |
| Q16 | Proof gates: invariant property tests, chaos tests, 3K TPS load test (laptop baseline), daily self-reconciliation with a **configurable schedule** (cron property) |
| Q17 | Unset dates are omitted from every response |
| Q18 | Unversioned Blnk paths; removed routes return 404 `GEN_NOT_FOUND`; CHANGELOG plus Blnk→Jblink migration doc |
| Q19 | Phase order: Trim → Correctness → Events → Scale → Ops |

Path prefixes below: `svc/`=ledger-service/…/service, `q/`=ledger-queue/…/queue, `int/`=ledger-integration/…/integration, `web/`=ledger-web/…/web, `per/`=ledger-persistence/…/persistence, `mig/`=ledger-persistence/src/main/resources/db/migration.

**Flyway rule:** migrations are forward-only, so never delete an applied V-file. Removals happen through a new `V40.x__drop_*.sql`. The latest migration is `V39.1`.

---

## Phase 1: Trim to the core engine
Goal: remove the dropped features end to end (code, tests, config, migrations, frontend, Postman, docs).

Tickets (one per feature; each must leave the build green):
1. **Remove webhooks**: `int/webhook/`, `q/webhook/`, `q/config/QueueWebhook*`, `svc/Webhook*`, `svc/domain/WebhookEvents`, `svc/impl/WebhookBodiesImpl`, `svc/model/WebhookTarget`. Drop the `webhook_url` and `webhook_secret` settings from the admin API, its DTOs and `frontend/src/features/admin.ts`. Remove `AtRestCipher` if nothing else uses it. The WEBHOOK outbox writers (TransactionEvents, BulkEventWriter, InflightActionWriter, QueuedBatchWriter, QueuedRejectionWriter, MonitorEvents, OutboxWrites) **temporarily** stop emitting; Phase 3 rewires them to `ledger_events`.
2. **Remove hooks**: `svc/Hook*`, `svc/PreTransactionHooks`, `QueuedPreTransactionHooks`, `q/hook/`, `int/hook/`, `web/controller/HooksController` plus DTOs and mapper; migration drops the `hooks` table (from V27.1).
3. **Remove search**: `int/search/`, `q/index/`, `svc/Search*`, `SearchIndexEvents`, Search controllers, `ReindexCommandConfiguration`, `TypesenseHealthIndicator`, `TypesenseTestContainer`, the compose `typesense` service, and the `--ledger.command=reindex` mode.
4. **Remove identities, tokenization and KMS**: `svc/Identity*`, `Tokenization*`, `KeyProvider`, `PiiTokenizer`, `int/kms/`, IdentityController and DTOs, `PUT /balances/{id}/identity`, the tokenization key reference. Migration drops `identities` and the identity FK/column on balances (check V7.1).
5. **Remove accounts**: `svc/Account*`, `int/account/`, Account/MockedAccount controllers, validators. Migration drops `accounts`.
6. **Remove backup**: `int/backup/`, `svc/BackupService`, `BackupController`; revoke V39.1 grants in the new migration. Keep MinIO, which the Phase 5 export needs.
7. **Remove lineage**: `svc/Lineage*`, `svc/domain/Lineage*`, `SplitAllocation` (only if used by lineage alone; split distribution must stay), `q/producer/LineageDispatcher`, LineageController. Migration drops `lineage_mappings`.
8. **Cross-cutting cleanup**: remove the outbox types WEBHOOK, INDEX, HOOK and LINEAGE from `svc/outbox/OutboxEventType`; ScopeMatrix plus test; `application.yml` sections; `ledger-app/src/test/resources/contract/jblink-contract.json`; Postman folders 03/12/15/17 and webhook fields in 18; `api-tests/folders.json` deps (04→03, 19→15); frontend `registry.ts`, `openapi/jblink-openapi.json`, `catalog.generated.json`, glossary; spec 02/05/07/08/09, `test-parity.md`, `docs/documentation/*` (its build checks drift against OpenAPI and ErrorCode).
9. **Docs**: rewrite A-2; add D-numbers for every removal and for each kept drift; mark D-2, D-5, D-7, D-11 and D-12 superseded; add `CHANGELOG.md` and `docs/migration-blnk-to-jblink.md` (rename table + removed features + drift list). Fix the "Jblink means Blnk" naming trap in 00-index.md and RedissonBalanceLocker.

**Gate:** `./gradlew build` green (85% coverage, ArchUnit, NullAway); Newman suite and `api-tests/coverage.mjs` green; frontend Playwright green; removed routes return 404 JSON.

## Phase 2: Correctness & immutability
1. **Append-only enforcement**: extend the existing `transactions_guard_immutable` (V8.1) and `balances_guard_immutable` (V7.1) triggers so committed amount, currency, source, destination and status-after-final are immutable. `REVOKE DELETE` on money tables from `ledger_app`. Add a reversal endpoint or flag that posts a linked opposite transaction (`parent_transaction`, `meta_data.reversal_of`); a second reversal is rejected.
2. **Versioned metadata**: a new `metadata_history` table written by trigger on every `meta_data` change (who, when, old, new); `GET /{entity}/{id}/metadata/history`.
3. **Postgres as final guard**: audit `BalanceWriteRepository` version-checked updates. Add a DB `CHECK` / trigger preventing a non-overdraft balance from going below 0 (or below `-overdraft_limit`). Ensure the unique constraint on `reference` exists (global since ADR 0005). Add consumer-side dedupe (processed-message key) in the stream worker.
4. **Invariant property tests** (jqwik + concurrent Testcontainers): Σ balances per currency = 0; no balance below its limit; replaying any message N times gives the same state; balances equal a recomputation from transactions. Reuse the patterns in `svc` test `domain/BalanceAmountsTest` and the `ledger-test-support` `LedgerContainers`.
5. **Chaos tests** (extend the Toxiproxy setup in `q` tests `OutboxRedisOutageIT` and `RedisRestartRecoveryIT`): Redis killed or partitioned mid-post; lock lease expiry while a post is in flight; worker restart; duplicated stream delivery. Assert the invariants above.
6. **Scheduled hash-chain verify**: `q/scheduler/HashChainJob` also runs `ChainVerificationService`; a mismatch emits a metric and alert.
7. **Daily self-reconciliation job**: recompute every balance from transactions and compare to stored; drift goes to a metric plus a `ledger_events` alert event. Schedule property `ledger.self-recon.cron` (default `0 30 0 * * *`, in `JBLINK_TIMEZONE`), overridable to e.g. every minute for tests and demos; also `POST /admin/self-recon/run`.
8. **Null dates**: remove `GO_ZERO_TIME` in `web/mapper/BalanceMapper.java:20,70`; Jackson `NON_NULL` for dates; D-number.

**Gate:** property and chaos suites green in CI profile; coverage gate holds.

## Phase 3: Event log, feed, CDC
1. **`ledger_events` table** (V4x): `id BIGINT identity`, `event_id UUID`, `seq` (one monotonic, gap-free sequence for the whole ledger via a single counter row updated in the same tx), `type`, `aggregate_type/id`, `payload JSONB` (**snapshot at commit**), `occurred_at`. Append-only trigger; retention ≥7 years (partition by month; no deletes).
2. **Writers**: rewire the former WEBHOOK writers (TransactionEvents, BulkEventWriter, InflightActionWriter, QueuedBatchWriter, QueuedRejectionWriter, MonitorEvents) to insert `ledger_events` in the same transaction. Keep the Blnk event names (`transaction.applied`, `balance.monitor`, …). Outbox stays for internal work (ENQUEUE, MONITOR_EVAL, INFLIGHT_TIMER).
3. **Pull feed**: `GET /events?after=<seq>&limit=&type=` for role `reader`; returns `next_cursor`; OpenAPI, Postman folder and a frontend "Events" page that explains cursor polling.
4. **CDC profile `cdc`** in `docker-compose.yaml`: Kafka (KRaft single node), Debezium Server (or Kafka Connect + Debezium) with the **Outbox Event Router** on `ledger.ledger_events`; one topic `jblink.events`. Postgres `wal_level=logical`, plus a replication role and publication limited to `ledger_events` via a migration and `ops/postgres/init`. Consumers dedupe on `event_id` (delivery is at least once).
5. **Tests**: feed has no gaps or duplicates under concurrency; a payload equals state at commit, not later; a CDC IT with Testcontainers Kafka + Debezium checks the event arrives exactly once per event_id (consumer dedupe).

**Gate:** chaos test killing Kafka or Debezium leaves the feed intact, and CDC catches up without loss.

## Phase 4: Hot-account scale (3K sustained / 6K burst)
1. **Schema**: `balances.shard_count` (nullable, immutable via trigger); a new `balance_shards(balance_id, shard_no, balance, credit, debit, inflight_*, version)` table. The parent balance row becomes the aggregate view; read paths sum the shards in one query, so reads are consistent.
2. **Write routing** in `TransactionWriter` / `BalanceWriteRepository`: credit goes to shard `hash(txn_id) % n`. A debit tries shard `h`, then `h+1`, and falls back to `lockAll(sorted)` across shards. Overdraft is checked on the aggregate. Integrates with `RedissonBalanceLocker` (lock key per shard) and `BalanceLockKeys`.
3. **API**: `POST /balances` accepts `hot: {shard_count}`; `POST /balances/{id}/shard` (role `admin`) only when the balance has no inflight. The response shows `shard_count`; shards are never exposed.
4. **Rebalancer**: leader-elected job (`q/scheduler/LeaderElectedJob` pattern) that levels shard funds with internal zero-sum transfers carrying an `internal.rebalance` reference; excluded from user listings by default but visible in the audit trail.
5. **Clearing-batch pattern**: documented and demoed in a Postman scenario: a salary run debits the source once per chunk into `@clearing-<run>`, then fans out with bulk. Verify it with the existing coalescing and hot lane (`q/hotlane/`).
6. **Load test**: new `load-tests/` (k6) scenarios: P2P, cash-in, fee hot account (all credits), salary batch, mixed 3K TPS; compose profile `loadtest`; record a laptop baseline in `docs/perf-baseline.md`. Target SLOs are proven later on K8s.
7. **Tests**: property test that the aggregate equals the sum of postings under concurrent random credits and debits; overdraft is never breached across shards.

**Gate:** load test shows that sharded hot accounts remove the single-row bottleneck (≥5× throughput on hot-account scenarios versus unsharded); invariants hold under load.

## Phase 5: Operability & reporting
1. **EOD snapshots**: extend `q/scheduler/BalanceSnapshotJob` and `svc/impl/BalanceSnapshotServiceImpl` to the business timezone `JBLINK_TIMEZONE` (default `UTC`; replaces the per-tenant timezone, ADR 0005) and configurable cron. After each snapshot: integrity check (Σ per currency = 0, chain verify), with the result stored and emitted as an event.
2. **Export job**: `POST /admin/exports` (and a scheduled EOD run) streams transactions and balance snapshots for a date range as CSV to MinIO/S3 (`ledger.export.*`). Status via `GET /admin/exports/{id}`.
3. **Grafana dashboards + Prometheus alert rules** in `ops/grafana/dashboards/` and `ops/prometheus/alerts.yml`, plus Alertmanager in profile `monitoring`. Panels: TPS, p99, queue lag, DLQ size, outbox and CDC lag, lock contention, shard skew, self-recon drift, chain verify status. Uses `LedgerMetrics`.
4. **Env mapping** in `JblinkEnvironmentPostProcessor` (+ test): DB and Redis pool sizes, QUEUE_* sizing, and `JBLINK_TIMEZONE`. Formally drop the rest (D-number).
5. **FX guide**: `docs/fx-paired-legs.md` plus a Postman scenario using an atomic bulk with two single-currency legs through `@fx-USD` / `@fx-BDT`.
6. **Retention policy doc**: ≥7-year retention for transactions, journal, ledger_events and metadata_history; no deletes, monthly partitions.

**Gate:** demo on the laptop: post traffic, view dashboards, trigger an alert, run EOD with an integrity pass, export to MinIO.

---

## Verification (all phases)
- `./gradlew build` (unit, IT with Testcontainers, ArchUnit, NullAway, JaCoCo 85%).
- `node api-tests/run.mjs` + `api-tests/coverage.mjs` (Newman against `docker compose up`).
- `frontend`: `npm run test:e2e` (Playwright).
- `docs/documentation/build.mjs` (fails on drift from OpenAPI or ErrorCode).
- Phase-specific gates above; the k6 run in `load-tests/` with its results committed.

## Out of scope (recorded)
GL/chart of accounts and periods, maker-checker, Helm/K8s/CI, PCI and SOC 2, webhooks, hooks, search, identities, accounts, backup API, lineage, Slack appender, cloud DSN, `/v1` versioning.
