# Ledger Service: Java / Spring Boot / PostgreSQL Specification

| | |
|---|---|
| Status | Draft v1.0 |
| Date | 2026-11-27 |
| Reference implementation | Jblink (Go). This repository is the behavioural source of truth unless a [deviation](#4-deviations-from-jblink) says otherwise |
| Target stack | Java 25, Spring Boot 4.1.3, PostgreSQL 18.7, Redis 8.12 (Redisson 4.8), Typesense 30.2 |

## 1. Purpose

This spec defines a multi-tenant, double-entry ledger service. It is a Java/Spring Boot re-implementation with full feature parity with Jblink, and keeps Jblink's HTTP API contract: the same paths, snake_case JSON, the `X-Jblink-Key` header, the error codes and the error envelope. Existing Jblink clients and SDKs must work against it unchanged.

Each behavioural rule cites the Jblink source it came from, as `file:line`, so it can be traced and tested. Where this spec intentionally differs from Jblink, the text is marked **[DEVIATION D-n]**.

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
| 07 | [07-security-and-tenancy.md](07-security-and-tenancy.md) | Multi-tenancy (RLS), JWT, API keys, scopes, PII tokenization, rate limiting |
| 08 | [08-integrations.md](08-integrations.md) | Webhooks, hooks, balance monitors, Typesense search, reconciliation, fund lineage, account generator |
| 09 | [09-non-functional.md](09-non-functional.md) | Configuration, observability, performance, backup, deployment |
| 10 | [10-project-structure-and-testing.md](10-project-structure-and-testing.md) | Code layout, conventions, testing strategy, delivery phases |
| 11 | [11-integration-profile.md](11-integration-profile.md) | Guidance for API consumers: choosing sync or async per flow, hold-then-commit, retries and idempotency, hot accounts, reconciliation |

## 3. Decision log

| ID | Topic | Decision | Rationale |
|---|---|---|---|
| A-1 | Scope | Full Jblink feature parity | The service replaces Jblink |
| A-2 | API | Jblink-compatible contract. Internals follow Spring/Java conventions | Existing clients keep working |
| A-3 | Persistence | PostgreSQL 18 is the single system of record | ACID double-entry |
| A-4 | Async and locking | Redis 8 through **Redisson** (open source): distributed locks, **Redis Streams** partition queues, a ZSET delay scheduler, the cache and atomic-batch state. `RReliableQueue` is Redisson PRO only (ADR 0001) | Equivalent to Jblink's asynq plus Redis lock |
| A-5 | Tenancy | Shared schema with a `tenant_id` column on every table, enforced by PostgreSQL Row-Level Security | Scales to many tenants and keeps migrations simple |
| A-6 | AuthN | OAuth2/JWT resource server **and** tenant-scoped API keys (`X-Jblink-Key`) | Humans and services use JWT; machines use API keys, as in Jblink |
| A-7 | Search | Typesense, fed through the transactional outbox | Parity with Jblink |
| A-8 | Data access | **Spring Data JPA** entities and repositories. The transaction hot path (version-checked balance updates, queued-debit aggregates, coalescing batches, outbox claim, history replay) uses **native SQL** through `@Query(nativeQuery = true)` or `EntityManager`. Balances are not updated by Hibernate dirty checking. No jOOQ | Stakeholder choice; native SQL keeps the ledger SQL explicit |
| A-9 | Migrations | Flyway | Spring Boot native |
| A-10 | Concurrency model | Virtual threads (`spring.threads.virtual.enabled=true`) | I/O-bound workload |
| A-11 | Jblink defects | Fixed, and each fix recorded as a deviation | Requested by the stakeholder |
| A-12 | Structure | Traditional layered Spring MVC (controller, service, repository, entity, enums, exception, dto, mapper) inside a multi-module Gradle build. No Spring Modulith | Stakeholder choice |
| A-13 | Deferred | CI pipelines, Helm/Kubernetes, load tests and SLO verification are out of scope for v1. The target is a laptop deployment with docker compose | Stakeholder choice |
| A-14 | Master key | `X-Jblink-Key: mk_<tenant_id>_<secret>` (07 §1) | Routable without a lookup |

## 4. Deviations from Jblink

| ID | Jblink behaviour | This service | Spec section |
|---|---|---|---|
| D-1 | A transaction's currency is never checked against the source or destination balance currency (`transaction_dryrun.go:619` only warns) | **MUST reject** the transaction with `TXN_VALIDATION_ERROR` when its currency differs from either balance's currency. The one exception is an `@indicator` balance, which is auto-created in the transaction's currency | 03 §4 |
| D-2 | Webhooks, search indexing and hooks are fire-and-forget goroutines that run after commit, so they are lost if the process crashes (`transaction_execution.go:224-260`) | A **transactional outbox** (`outbox_events`) is written in the same DB transaction as the ledger change and delivered at least once | 04 §8, 08 |
| D-3 | Error codes are chosen by matching substrings of the error message (`api/errors.go:198-274`) | A typed `LedgerException` hierarchy, with each subclass carrying its code | 06 |
| D-4 | Queue partitions have no ordering guarantee, because several workers can pull from the same partition (`cmd/workers.go:358-374`) | **Strict FIFO per partition**: each partition has exactly one consumer, guaranteed by a lease | 04 §4 |
| D-5 | Hooks are stored in Redis (`internal/hooks/manager.go:34`) | Hooks are stored in PostgreSQL (`hooks` table) and cached in Redis | 02, 08 |
| D-6 | Coalescing cannot be disabled (`config/config.go:440`), and the hot-pair TTL is multiplied twice (`:497`) | Both settings honour their configured values. Durations use Spring `Duration` | 09 |
| D-7 | Account creation looks up a balance even when `balance_id` is empty (`account.go:136`) | Looks up the balance only when `balance_id` is given | 08 §8 |
| D-8 | Single tenant, with one global master key | Multi-tenant. The master key is **per tenant**, and a platform-admin role manages tenants | 07 |
| D-9 | Execution flags (`inflight`, `atomic`, `allow_overdraft`, `overdraft_limit`) live only in `meta_data` | Stored as real columns **and** mirrored into `meta_data` for API compatibility | 02 |
| D-10 | Unique constraint `UNIQUE(indicator, currency)` is global | `UNIQUE(tenant_id, indicator, currency)`. Every uniqueness constraint is scoped to the tenant | 02 |
| D-11 | Webhooks are signed with the server master secret | Signed with a per-tenant webhook secret, using the same algorithm and headers | 08 §1 |
| D-12 | Pre-transaction hooks are queued and do not block the transaction (`internal/hooks/manager.go:300`) | Behaviour kept (non-blocking). Blocking pre-hooks MAY be added later behind `ledger.hooks.pre-blocking=true`. **The default matches Jblink** | 08 §2 |
| D-13 | Repeating a `reference` always gives 409 `TXN_DUPLICATE_REFERENCE` (`api/transactions.go:187-192`), so a client that timed out cannot safely retry | **Idempotent replay**: if the request fingerprint matches the stored row, respond **200** with that row and `Idempotent-Replayed: true`. If it differs, respond 409 `TXN_IDEMPOTENCY_MISMATCH`. Controlled by `ledger.transaction.idempotent-replay` (default `true`; `false` restores Jblink behaviour) | 03 §3.1 |
| D-15 | Balances have no precision. `POST /balances` accepts `precision` (`api/model/balance.go:22`) and drops it, so transactions with different precisions mix incompatible minor units in one balance | `balances.precision` is fixed at creation, or by the first transaction (under the balance lock). A transaction with a different precision is rejected with `TXN_VALIDATION_ERROR`. An auto-created indicator takes the transaction's precision (ADR 0003) | 02 §2.4, 03 §4 |
| D-14 | The `skip_queue` funds check ignores queued debits unless `enable_queued_checks` is on (`transaction_queue.go:107-120`, `model/model.go:160-212`), so a sync debit can overtake earlier queued debits on the same balance and make them fail | On the sync path the funds check **always** subtracts the source's queued debits, whatever `enable_queued_checks` says. The worker path is unchanged | 03 §6 |
| D-107 | Funds, overdraft and once-only delivery are enforced only in application code guarded by Redis locks | **Postgres is the final guard** (jledger Q7): (1) every balance write is version-checked (`WHERE version = ?`) and zero rows is a retryable `GEN_CONFLICT`; (2) trigger `balances_guard_floor` (V107.1) refuses any update that lowers available (`balance - inflight_debit_balance`) below its floor: 0, or `-overdraft_limit`, or none, as declared per balance in the transaction-local setting `jblink.balance_floors`; a refusal maps to `TXN_INSUFFICIENT_FUNDS`; (3) `uq_txn_reference (tenant_id, reference)` (V8.1) backs duplicate reference and idempotent replay; (4) the stream worker records the QUEUED parent id in `processed_messages` in the posting's own DB transaction, and a redelivered message finds it and is acknowledged as already processed; (5) the hash chain job verifies every tenant's chain each `ledger.transaction.hashchain.verify-interval` (default 1h), sets gauge `ledger.chain.verify_status` (1 OK, 0 mismatch) and logs a mismatch at ERROR with ids only | jledger spec Phase 2 items 3, 6 |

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
| **Monitor** | A threshold rule on a balance field that fires a webhook |
| **Hook** | A tenant-registered HTTP callback that runs before or after a transaction |
| **Lineage** | Tracking of which funding provider's money sits in a balance, through shadow balances |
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
| Typesense | 30.2 server, `typesense-java` 2.1.0 | |
| Bucket4j | 8.x (`bucket4j_jdk17-redisson`) | |
| ShedLock | 7.x (`shedlock-provider-redis-spring`) | |
| springdoc-openapi | newest 3.x compatible with Boot 4.1 | |
| MapStruct | latest | |
| Testcontainers | 2.x | |
| JUnit, AssertJ | Boot-managed | |
| ArchUnit, jqwik | 1.5.x, 1.10.x | |
| AWS SDK v2 (S3) | latest | Backups (MinIO locally) |
