# Ledger Service: Java / Spring Boot / PostgreSQL Specification

| | |
|---|---|
| Status | Draft v1.0 |
| Date | 2026-11-27 |
| Reference implementation | Blnk (Go), the upstream open-source ledger. Its source is the behavioural source of truth unless a [deviation](#4-deviations-from-blnk) says otherwise |
| Target stack | Java 25, Spring Boot 4.1.3, PostgreSQL 18.7, Redis 8.12 (Redisson 4.8). Typesense was removed by jledger ticket 04 (D-104.1) |

## 1. Purpose

This spec defines **Jblink**, a multi-tenant, double-entry ledger service written in Java/Spring Boot. It re-implements **Blnk**, an open-source ledger written in Go, and keeps Blnk's HTTP API contract: the same unversioned paths, snake_case JSON, error codes and error envelope. Jblink and Blnk are two different products. Headers and environment variables carry `jblink` names (`X-Jblink-Key`, `JBLINK_*`) with no Blnk aliases, and the behaviour changes listed in §4 are kept and documented (A-2). A Blnk client moves over by following [docs/migration-blnk-to-jblink.md](../migration-blnk-to-jblink.md).

**Naming note.** Files 01 to 11 were written before the products were told apart in the text. Where they say "Jblink" about Go source (a `file:line` such as `api/errors.go:140`, Gin, asynq, ozzo, `omitempty`, Go's zero time), they mean Blnk, the upstream product. Everywhere else "Jblink" means this Java service.

Each behavioural rule cites the Blnk source it came from, as `file:line`, so it can be traced and tested. Where this spec intentionally differs from Blnk, the text is marked **[DEVIATION D-n]**.

Normative keywords **MUST**, **SHOULD** and **MAY** follow RFC 2119. Acceptance criteria use EARS syntax (`WHEN <trigger> THE SYSTEM SHALL <response>`).

## 2. Document map

| # | File | Contents |
|---|---|---|
| 00 | `00-index.md` | This file: decisions, deviations, glossary, versions |
| 01 | [01-domain-model.md](01-domain-model.md) | Entities, IDs, the amount/precision model, invariants |
| 02 | [02-data-model.md](02-data-model.md) | PostgreSQL 18 schema (Flyway DDL), RLS, triggers |
| 03 | [03-transaction-engine.md](03-transaction-engine.md) | Transaction lifecycle, funds checks, splits, inflight, refunds, bulk, dry-run, historical balances, hash chain |
| 04 | [04-concurrency-and-queueing.md](04-concurrency-and-queueing.md) | Locks, optimistic concurrency, Redisson queues, ordering, coalescing, recovery, backpressure |
| 05 | [05-api-contract.md](05-api-contract.md) | Every HTTP endpoint, with request and response shapes, filters and pagination |
| 06 | [06-errors.md](06-errors.md) | Error envelope, error codes, exception hierarchy |
| 07 | [07-security-and-tenancy.md](07-security-and-tenancy.md) | Multi-tenancy (RLS), JWT, API keys, scopes, rate limiting (PII tokenization removed, D-105.1) |
| 08 | [08-integrations.md](08-integrations.md) | Ledger events, balance monitors, reconciliation (webhooks and hooks removed, D-103.1/D-103.2; search and account generator removed, D-104.1/D-104.2; fund lineage removed, D-102.2; identities removed, D-105.1) |
| 09 | [09-non-functional.md](09-non-functional.md) | Configuration, observability, performance, deployment |
| 10 | [10-project-structure-and-testing.md](10-project-structure-and-testing.md) | Code layout, conventions, testing strategy, delivery phases |
| 11 | [11-integration-profile.md](11-integration-profile.md) | Guidance for API consumers: choosing sync or async per flow, hold-then-commit, retries and idempotency, hot accounts, reconciliation |

## 3. Decision log

| ID | Topic | Decision | Rationale |
|---|---|---|---|
| A-1 | Scope | Full Blnk feature parity | The service replaces Blnk |
| A-2 | API | **Rewritten by jledger Q2.** Blnk's API contract is kept: paths, snake_case JSON, error codes and envelope. Headers and env vars use `jblink` names (`X-Jblink-Key`, `X-Jblink-Signature`, `JBLINK_*`) with no Blnk aliases. The existing drift from Blnk is kept and documented as deviations D-16 to D-22, and in `docs/migration-blnk-to-jblink.md`. Internals follow Spring/Java conventions | Blnk clients move over by following one rename table and drift list, rather than the service carrying aliases and old quirks |
| A-3 | Persistence | PostgreSQL 18 is the single system of record | ACID double-entry |
| A-4 | Async and locking | Redis 8 through **Redisson** (open source): distributed locks, **Redis Streams** partition queues, a ZSET delay scheduler, the cache and atomic-batch state. `RReliableQueue` is Redisson PRO only (ADR 0001) | Equivalent to Blnk's asynq plus Redis lock |
| A-5 | Tenancy | Shared schema with a `tenant_id` column on every table, enforced by PostgreSQL Row-Level Security | Scales to many tenants and keeps migrations simple |
| A-6 | AuthN | OAuth2/JWT resource server **and** tenant-scoped API keys (`X-Jblink-Key`) | Humans and services use JWT; machines use API keys, as in Blnk |
| A-7 | Search | ~~Typesense, fed through the transactional outbox~~ **Superseded by D-104.1** (search removed); use the `/filter` endpoints | Parity with Blnk |
| A-8 | Data access | **Spring Data JPA** entities and repositories. The transaction hot path (version-checked balance updates, queued-debit aggregates, coalescing batches, outbox claim, history replay) uses **native SQL** through `@Query(nativeQuery = true)` or `EntityManager`. Balances are not updated by Hibernate dirty checking. No jOOQ | Stakeholder choice; native SQL keeps the ledger SQL explicit |
| A-9 | Migrations | Flyway | Spring Boot native |
| A-10 | Concurrency model | Virtual threads (`spring.threads.virtual.enabled=true`) | I/O-bound workload |
| A-11 | Blnk defects | Fixed, and each fix recorded as a deviation | Requested by the stakeholder |
| A-12 | Structure | Traditional layered Spring MVC (controller, service, repository, entity, enums, exception, dto, mapper) inside a multi-module Gradle build. No Spring Modulith | Stakeholder choice |
| A-13 | Deferred | CI pipelines, Helm/Kubernetes, load tests and SLO verification are out of scope for v1. The target is a laptop deployment with docker compose | Stakeholder choice |
| A-14 | Master key | `X-Jblink-Key: mk_<tenant_id>_<secret>` (07 §1) | Routable without a lookup |

## 4. Deviations from Blnk

| ID | Blnk behaviour | Jblink | Spec section |
|---|---|---|---|
| D-1 | A transaction's currency is never checked against the source or destination balance currency (`transaction_dryrun.go:619` only warns) | **MUST reject** the transaction with `TXN_VALIDATION_ERROR` when its currency differs from either balance's currency. The one exception is an `@indicator` balance, which is auto-created in the transaction's currency | 03 §4 |
| D-2 | Webhooks, search indexing and hooks are fire-and-forget goroutines that run after commit, so they are lost if the process crashes (`transaction_execution.go:224-260`) | A **transactional outbox** (`outbox_events`) is written in the same DB transaction as the ledger change and delivered at least once. **Superseded by jledger tickets 1, 2 and 3** (webhooks, hooks and search removed); the outbox stays for internal work | 04 §8, 08 |
| D-3 | Error codes are chosen by matching substrings of the error message (`api/errors.go:198-274`) | A typed `LedgerException` hierarchy, with each subclass carrying its code | 06 |
| D-4 | Queue partitions have no ordering guarantee, because several workers can pull from the same partition (`cmd/workers.go:358-374`) | **Strict FIFO per partition**: each partition has exactly one consumer, guaranteed by a lease | 04 §4 |
| D-5 | Hooks are stored in Redis (`internal/hooks/manager.go:34`) | Hooks are stored in PostgreSQL (`hooks` table) and cached in Redis. **Superseded by jledger ticket 03** (hooks removed, D-103.2) | 02, 08 |
| D-6 | Coalescing cannot be disabled (`config/config.go:440`), and the hot-pair TTL is multiplied twice (`:497`) | Both settings honour their configured values. Durations use Spring `Duration` | 09 |
| D-7 | Account creation looks up a balance even when `balance_id` is empty (`account.go:136`) | Looks up the balance only when `balance_id` is given. **Superseded by jledger ticket 5** (accounts removed, D-104.2) | 08 §8 |
| D-8 | Single tenant, with one global master key | Multi-tenant. The master key is **per tenant**, and a platform-admin role manages tenants | 07 |
| D-9 | Execution flags (`inflight`, `atomic`, `allow_overdraft`, `overdraft_limit`) live only in `meta_data` | Stored as real columns **and** mirrored into `meta_data` for API compatibility | 02 |
| D-10 | Unique constraint `UNIQUE(indicator, currency)` is global | `UNIQUE(tenant_id, indicator, currency)`. Every uniqueness constraint is scoped to the tenant | 02 |
| D-11 | Webhooks are signed with the server master secret | Signed with a per-tenant webhook secret, using the same algorithm and headers. **Superseded by jledger ticket 03** (webhooks removed, D-103.1) | 08 §1 |
| D-12 | Pre-transaction hooks are queued and do not block the transaction (`internal/hooks/manager.go:300`) | Behaviour kept (non-blocking). Blocking pre-hooks MAY be added later behind `ledger.hooks.pre-blocking=true`. **The default matches Blnk**. **Superseded by jledger ticket 03** (hooks removed, D-103.2) | 08 §2 |
| D-13 | Repeating a `reference` always gives 409 `TXN_DUPLICATE_REFERENCE` (`api/transactions.go:187-192`), so a client that timed out cannot safely retry | **Idempotent replay**: if the request fingerprint matches the stored row, respond **200** with that row and `Idempotent-Replayed: true`. If it differs, respond 409 `TXN_IDEMPOTENCY_MISMATCH`. Controlled by `ledger.transaction.idempotent-replay` (default `true`; `false` restores Blnk behaviour) | 03 §3.1 |
| D-15 | Balances have no precision. `POST /balances` accepts `precision` (`api/model/balance.go:22`) and drops it, so transactions with different precisions mix incompatible minor units in one balance | `balances.precision` is fixed at creation, or by the first transaction (under the balance lock). A transaction with a different precision is rejected with `TXN_VALIDATION_ERROR`. An auto-created indicator takes the transaction's precision (ADR 0003) | 02 §2.4, 03 §4 |
| D-14 | The `skip_queue` funds check ignores queued debits unless `enable_queued_checks` is on (`transaction_queue.go:107-120`, `model/model.go:160-212`), so a sync debit can overtake earlier queued debits on the same balance and make them fail | On the sync path the funds check **always** subtracts the source's queued debits, whatever `enable_queued_checks` says. The worker path is unchanged | 03 §6 |
| D-16 | Unknown query parameters are ignored (`internal/filter/parser.go:75-80`) | **Kept drift (Q2).** A query parameter that is neither reserved nor `<field>_<op>` is rejected with 400 `GEN_VALIDATION_ERROR`, so `?foo=bar` fails instead of being silently ignored | 05 |
| D-17 | `limit` above 100 is quietly reset to 20 (`database/ledger.go:85-87`) | **Kept drift (Q2).** `limit` above 100 is rejected with 400 "Invalid limit value" | 05 |
| D-18 | The legacy `errors` key holds one flat string (the ozzo message); bulk items read `transactions[i]: msg` (`api/errors.go:184-193`) | **Kept drift (Q2).** `errors` is a map of field to message, also copied into `error_detail.details`; bulk keys look like `transactions[i].<field>` | 06 |
| D-19 | `error_detail.details` is left out when empty (`omitempty`, `internal/apierror/apierror.go:45`) | **Kept drift (Q2).** `details` is always present, `null` when empty | 06 |
| D-20 | Amount and negative-split failures both return `TXN_VALIDATION_ERROR` (`transactions.go:148`, `api/model/model.go:113`) | **Kept drift (Q2).** They return `TXN_INVALID_AMOUNT` and `TXN_INVALID_DISTRIBUTION` | 03, 06 |
| D-21 | `bulk_…` IDs on `POST /:id/metadata` are treated as transactions (`metadata.go:75`) | **Kept drift (Q2).** Only `txn`, `ldg`, `bln` and `idt` IDs are accepted; `bulk_…` returns 400 `META_UNSUPPORTED_ENTITY` | 05 |
| D-22 | `GET …/detokenize/{field}` needs `identities:read` | **Kept drift (Q2) while identities exist:** both detokenize routes need `identities:write`. **Superseded by jledger ticket 05** (identities and tokenization removed, D-105.1): the drift is gone | 07 |
| D-23 | An unset date is sent as Go's zero time `0001-01-01T00:00:00Z` (`model/transaction.go:82-84`) | **jledger Q17.** An unset date is left out of every response (balance `inflight_expires_at`, transaction `scheduled_for` / `inflight_expiry_date` / `inflight_commit_date`, API key `last_used_at`, reconciliation `started_at` / `completed_at` and the rest; identity `dob` went with identities, D-105.1). A set date is written unchanged, as RFC 3339 UTC | 05 |
| D-106 | A committed transaction can only be undone by a refund (`POST /refund-transaction/{id}`); the app role may delete rows | **jledger Q4.** Money rows are append-only, enforced by PostgreSQL: the transaction trigger names any change to `amount`, `precise_amount`, `precision`, `currency`, `source`, `destination` or `status`; balance identity columns never change and `credit_balance` / `debit_balance` never shrink; balances, transactions and the journal cannot be deleted or truncated, and `DELETE`/`TRUNCATE` are revoked from `ledger_app` and `ledger_admin` (V106.1). The correction is a **linked reversal**: `POST /transactions/{id}/reverse` (an endpoint, not a flag) posts the opposite of an APPLIED transaction at once (reference `<id>_reversal`, `parent_transaction` = original, `meta_data.reversal_of` = original id, `allow_overdraft` as for a refund). A transaction is corrected once, by a reversal or a refund, under the refund lock: 409 `TXN_ALREADY_REVERSED`; not APPLIED, a reversal itself or a split/bulk parent: 400 `TXN_INVALID_STATUS_ACTION`; unknown: 404 `TXN_NOT_FOUND` | 02, 03 §8, 05, 06 |
| D-106b | `meta_data` updates overwrite in place; the old value is lost | **jledger Q4.** Every `meta_data` change of a ledger, balance or transaction is written by a trigger to the append-only, RLS-scoped `metadata_history` table (who = `app.actor`: API key id, JWT subject or `master_key`, else the DB role; when; old; new) (V106.2). Read with `GET /{ledgers\|balances\|transactions}/{id}/metadata/history`, oldest first, `limit` 1–100 (default 20) and `offset`, under the entity's read scope; unknown entity 404 `LGR_NOT_FOUND` / `BAL_NOT_FOUND` / `TXN_NOT_FOUND` | 02, 05 |
| D-107 | Funds, overdraft and once-only delivery are enforced only in application code guarded by Redis locks | **Postgres is the final guard** (jledger Q7): (1) every balance write is version-checked (`WHERE version = ?`) and zero rows is a retryable `GEN_CONFLICT`; (2) trigger `balances_guard_floor` (V107.1) refuses any update that lowers available (`balance - inflight_debit_balance`) below its floor: 0, or `-overdraft_limit`, or none, as declared per balance in the transaction-local setting `jblink.balance_floors`; a refusal maps to `TXN_INSUFFICIENT_FUNDS`; (3) `uq_txn_reference (tenant_id, reference)` (V8.1) backs duplicate reference and idempotent replay; (4) the stream worker records the QUEUED parent id in `processed_messages` in the posting's own DB transaction, and a redelivered message finds it and is acknowledged as already processed; (5) the hash chain job verifies every tenant's chain each `ledger.transaction.hashchain.verify-interval` (default 1h), sets gauge `ledger.chain.verify_status` (1 OK, 0 mismatch) and logs a mismatch at ERROR with ids only | jledger spec Phase 2 items 3, 6 |
| D-104.1 | Typesense search: `POST /search/:collection`, `POST /multi-search`, reindex, and search indexing after every write | **jledger Q14/15, ticket 04: removed.** The routes answer 404 `GEN_NOT_FOUND`. No `INDEX` outbox events are written and pending ones are deleted (V104.1); `--ledger.command=reindex` is refused at start-up; compose has no `typesense` service; the `search` API-key scope and the `SRCH_*` codes are gone. Use the `/filter` endpoints | 05 §10, 08 §4 |
| D-104.2 | Accounts (`/accounts`, `/accounts/:id`, `/accounts/filter`) and the account-number generator (`GET /mocked-account`, `account_number_generation`) | **jledger Q14/15, ticket 04: removed.** The routes answer 404 `GEN_NOT_FOUND`. V104.1 drops the `accounts` table with its foreign keys; the `accounts` API-key scope, the `ACC_*` codes and `ledger.account-number-generation.*` are gone. Keep bank details in balance `meta_data` | 02 §2.5, 05 §8, 08 §8 |
| D-102.1 | `GET /backup` and `GET /backup-s3` run `pg_dump` for the server admin, to disk or to S3 (`api/admin.go`, `internal/pg-backups`) | **Removed (jledger Q14/15, ticket 02).** Both routes answer 404 `GEN_NOT_FOUND`; `ADMIN_BACKUP_FAILED`, the nested error envelope, the `backup` scope resource and the `JBLINK_BACKUP_DIR` / `JBLINK_S3_*` / `JBLINK_AWS_*` mappings are gone. V102.1 revokes V39.1's read grant. Back up with the database platform (managed PostgreSQL PITR or an operator-run `pg_dump`). MinIO stays in compose for the bulk export (Q11) | 08 §9 |
| D-102.2 | Fund lineage: `track_fund_lineage` / `allocation_strategy` on balances, shadow balances fed by `JBLINK_LINEAGE_PROVIDER`, `GET /balances/{id}/lineage`, `GET /transactions/{id}/lineage` (`lineage*.go`) | **Removed (jledger Q14/15, ticket 02).** Both routes answer 404 `GEN_NOT_FOUND`. `POST /balances` treats `track_fund_lineage` and `allocation_strategy` as unknown parameters (400 `BAL_VALIDATION_ERROR`, in line with D-16), and balance responses no longer carry them. V102.1 drops `lineage_mappings`, both balance columns and pending `LINEAGE` outbox events; existing shadow and aggregate balances stay as ordinary balances. Split distribution is unchanged | 08 §6 |
| D-103.1 | Webhooks: each tenant event is POSTed, signed, to the tenant's webhook URL (`internal/webhook`); tenants carry `webhook_url` and `webhook_secret` | **Removed (jledger Q13, ticket 03).** Jblink pushes nothing to tenant URLs. Tenants have no webhook settings: `webhook_url`, `webhook_secret` and `webhook_headers` sent to `/admin/tenants` are ignored, like any unknown JSON body field, and responses no longer carry them. The events are still produced in the commit transaction; since ticket 10 they go to the `ledger_events` log and its pull feed (D-110.1). Migration V103.1 drops the tenant columns and deletes undelivered WEBHOOK outbox rows | 05, 08 §1 |
| D-105.1 | Identities (`/identities`, filter, tokenize/detokenize, tokenized-fields), PII tokenization with the local and AWS KMS key providers, and `PUT /balances/{id}/identity` | **jledger Q8, Q14/15, ticket 05: removed.** The routes answer 404 `GEN_NOT_FOUND` (an API key gets 403 `AUTH_UNKNOWN_RESOURCE`); `identity_id` on `POST /balances` is an unknown parameter (400 `BAL_VALIDATION_ERROR`, D-16) and balances no longer return it; `idt_` metadata ids are 400 `META_UNSUPPORTED_ENTITY`; the `identities` scope, the 7 `IDT_*` codes, `ledger.tokenization.*`, `JBLINK_TOKENIZATION_SECRET`, `AtRestCipher` and `ledger.tenancy.at-rest-encryption-key` are gone. V105.1 drops `balances.identity_id` (and its FK and indexes), `ledger.identity` and `tenants.tokenization_key_ref`. Products own PII: no PII in `meta_data` (Q8) | 01 §3.6, 02 §2.3, 05 §7, 07 §8, 08 §7 |
| D-110.1 | Events are pushed as webhooks; nothing is kept once delivered | **jledger Q13, ticket 10.** Every ledger event is appended to the immutable `ledger_events` log in the DB transaction of the change: monthly partitions (V110.1, `ensure_ledger_events_partitions` at start-up and daily, plus a default partition), RLS, append-only trigger, no DELETE. `seq` is per tenant and gap-free: the tenant's `ledger_event_counters` row is locked just before commit, so seq order is commit order and a rollback uses no seq; a writer's dedup key is recorded once in `ledger_event_keys`. Read with `GET /events?after=<seq>&limit=&type=` (`limit` 1-100, default 20; `next_cursor`), scope `events:read`. A transaction event's `payload.data` is the transaction as committed | 02 §2.17, 05, 07 §5, 08 §1 |
| D-103.2 | Hooks: `/hooks` registers URLs called before and after each transaction (`internal/hooks`) | **Removed (jledger Q13, ticket 03).** Every `/hooks` route answers 404 `GEN_NOT_FOUND` (an API key gets 403 `AUTH_UNKNOWN_RESOURCE`, as for any unknown resource). The `hooks` scope resource and the codes `AUTH_MASTER_KEY_REQUIRED`, `HOOK_NOT_FOUND`, `HOOK_INVALID` and `HOOK_OPERATION_FAILED` are gone. V103.1 drops the `hooks` table and deletes undelivered HOOK outbox rows | 05, 08 §2 |
| D-114 | Every posting locks the one balance row, so a hot balance (fee pool, merchant, settlement) serializes all its postings | **Hot balances** (jledger Q12): `POST /balances` accepts `hot: {shard_count}` (8, 16, 32 or 64; `hot: {}` = 32; anything else 400 `BAL_VALIDATION_ERROR` under `errors.hot`); `shard_count` is shown in the response and immutable (trigger, V114.1). Amounts live in `balance_shards`: a credit goes to shard `hash(txn_id) % n`, a debit tries `h`, then `h+1`, then locks all shards in shard order and drains them. Every read returns the aggregate in one statement; shards are never exposed. Funds and overdraft are checked on the aggregate, and trigger `balance_shards_guard_floor` keeps the sum of negative shard parts above the ticket 07 floor. Redis lock keys are per shard (`…:lock:balance:{id}:shard:{h}`) on every path that writes a hot balance; queued batches touching a hot balance are not coalesced, so each posting declares its own floor. See `docs/hot-balances.md` | jledger spec Phase 4 items 1-3, 7 |
| D-115.1 | A balance's hotness is fixed at creation; a balance that becomes busy later cannot be sharded | **Convert to hot** (jledger Q12, ticket 15): `POST /balances/{id}/shard` `{shard_count}` (8/16/32/64, default 32), tenant admin only (master key or `tenant_admin` token; an API key gets 403 `AUTH_INSUFFICIENT_PERMISSIONS`). 409 `BAL_ALREADY_HOT`, 409 `BAL_HAS_INFLIGHT`, 404 `BAL_NOT_FOUND`. One UPDATE sets `shard_count` and zeroes the row; trigger `balances_create_shards` (V115.1) gives the new shards exactly the row's old amounts (available spread evenly), so the aggregate, credit and debit totals are unchanged. The append-only guard allows that one UPDATE only, and refuses it with inflight funds. Takes the ordinary balance key of `HotBalanceLocks` (the key every posting to the not-yet-hot balance takes) and the row lock, bumps the row version, then `forget`s the cached shard count. See `docs/hot-balances.md` | jledger spec Phase 4 item 3 |
| D-115.2 | Shard funds drift apart, so hot-balance debits hit the slow lock-all path | **Shard rebalancer** (jledger Q12, ticket 15): leader-elected job `ledger:lock:job:shard-rebalancer` (worker profile; `ledger.hot-balances.rebalance.{enabled,interval=30s,skew-threshold=0.5,batch-size}`). For each hot balance with skew `(max-min)/mean` of shard funds at or above the threshold, it takes the balance's `HotBalanceLocks` key, declares the zero floor (ticket 07), locks all shards in order, levels them (donors debited, receivers credited, none below its target) and records one transfer with source = destination = the balance, reference `internal.rebalance.<txn id>`, amount = funds moved, `meta_data.shard_moves`. Aggregate balance unchanged; credit and debit totals each rise by the amount moved. V115.1 relaxes `src_ne_dst` for that reference only. Journalled, hash-chained and sent to `ledger_events` like any posting; left out of `GET /transactions` and `/transactions/filter` unless a `reference` filter names `internal.rebalance.` (e.g. `reference_like=internal.rebalance.%`). Gauge `ledger.balance.shard.skew{balance_id}` | jledger spec Phase 4 item 4 |

## 5. Glossary

| Term | Meaning |
|---|---|
| **Ledger** | A named grouping of balances. The system ledger `general_ledger_id` holds the indicator balances |
| **Balance** | An account-like container of value in one currency. It holds credit, debit and inflight sums |
| **Indicator** | A human-readable alias such as `@World` that names a system balance, unique per (tenant, indicator, currency) |
| **Transaction** | An immutable row that moves `precise_amount` from a source balance to a destination balance. A logical transfer can produce several rows |
| **Precise amount** | An integer amount in minor units: `amount × precision` |
| **Precision** | A scale factor such as 100 for cents. It is **not** a number of decimal places |
| **Inflight** | A two-phase hold. The funds are reserved now and committed or voided later |
| **Queue copy** | The worker-applied child row (`<ref>_q`) of a QUEUED parent |
| **Leg** | One child of a split (multi-source or multi-destination) transaction |
| **Snapshot** | A daily copy of a balance's state, used to speed up balance-at-time queries |
| **Monitor** | A threshold rule on a balance field; it records when its condition becomes true |
| **Tenant** | An isolated customer of the platform. Every row belongs to exactly one tenant |

## 6. Version matrix
Verified on 2026-11-28 against Maven Central, Docker Hub and GitHub releases. Pinned in `gradle/libs.versions.toml`.

| Component | Version | Notes |
|---|---|---|
| Java | 25 (Temurin `25.0.5.1_2`) | Virtual threads, records, sealed types, `ScopedValue` |
| Spring Boot | 4.1.3 | Stakeholder choice over 4.2.0 so that the Redisson starter is officially supported |
| Gradle | 9.9.3 (wrapper) | Kotlin DSL and a version catalog |
| PostgreSQL | 18.7 | Native `uuidv7()` |
| Hibernate / Spring Data JPA | Boot-managed | |
| Flyway | Boot-managed (`flyway-database-postgresql`) | |
| Redis | 8.12.0 | AOF everysec locally |
| Redisson | 4.8.0 (`redisson-spring-boot-starter`) | Open-source edition |
| Bucket4j | 8.x (`bucket4j_jdk17-redisson`) | |
| ShedLock | 7.x (`shedlock-provider-redis-spring`) | |
| springdoc-openapi | newest 3.x compatible with Boot 4.1 | |
| MapStruct | latest | |
| Testcontainers | 2.x | |
| JUnit, AssertJ | Boot-managed | |
| ArchUnit, jqwik | 1.5.x, 1.10.x | |
| AWS SDK v2 (S3) | latest | Kept for the planned bulk export (MinIO locally); the backup API is removed (D-102.1) |
