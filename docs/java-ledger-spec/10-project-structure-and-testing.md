# 10: Project Structure, Conventions, Testing and Delivery Plan

## 1. Build
> CI pipelines are deferred (A-13). `./gradlew check` is the local quality gate.
- Gradle 9 with the Kotlin DSL and a version catalog (`gradle/libs.versions.toml`). The Spring Boot Gradle plugin and the Spring dependency-management BOM control versions.
- Java toolchain 25. Compile with `-parameters` and `-Xlint:all -Werror` (the warnings are curated).
- Quality gates in CI:
  - Spotless (google-java-format)
  - Error Prone plus NullAway, with JSpecify `@NullMarked` packages, aligned with Spring 7's null-safety
  - ArchUnit tests
  - JaCoCo: at least 85 % line coverage on `domain` and `application`
  - OWASP dependency-check or Dependabot
  - an OpenAPI diff against the contract

## 2. Module and package layout (layered, multi-module; A-12)
```
ledger-common/        enums/, exception/ (sealed LedgerException + ErrorCode), util/ (Ids, Money, hashing)
ledger-persistence/   entity/ (JPA @Entity), repository/ (Spring Data + native SQL), specification/ (filter DSL),
                      config/, resources/db/migration (Flyway)
ledger-service/       service/ (interfaces), service/impl/, domain/ (pure logic, no Spring/JPA), model/
ledger-security/      config/, filter/, service/, tokenization/, context/
ledger-queue/         config/, producer/, consumer/, lease/, outbox/, scheduler/, model/
ledger-integration/   webhook/, hook/, monitor/, search/, reconciliation/, lineage/, account/, backup/
ledger-web/           controller/, dto/request, dto/response, mapper/, validation/, advice/, filter/
ledger-app/           Spring Boot main, profile config (api|worker), runner/ (CLI), application*.yml
ledger-test-support/  Testcontainers fixtures, builders, Jblink contract fixtures
```
Base package `com.jblink.ledger`. Dependencies point down: web → service → persistence → common.

**ArchUnit rules:**
- Controllers depend only on services, DTOs and mappers, never on repositories or entities.
- Only service classes are `@Transactional`.
- `..service.domain..` depends on no Spring, JPA or Redisson types.
- Entities are not returned from controllers.
- No `double`/`float` fields or parameters in money paths.

## 3. Coding conventions
- Immutable records for DTOs and value objects. Sealed interfaces for results, for example `ApplyResult = Applied | Rejected | Duplicate`.
- Constructor injection only; no field `@Autowired`.
- `@Transactional` is set at the application-service boundary. Its isolation is the default (READ COMMITTED), except for the history reads, which use REPEATABLE READ and `readOnly = true`.
- No monetary arithmetic on `double`. Lint with an Error Prone custom check, or ArchUnit, that bans `double`/`float` in `ledger-core` money paths.
- Clocks: inject `java.time.Clock` everywhere, so tests are deterministic.
- IDs: an `IdGenerator` interface, with UUIDv7 in production and a deterministic sequence in tests.
- Problem visibility: every catch either rethrows as a `LedgerException`, or logs and counts the error. Swallowed exceptions are forbidden.
- Public API changes require updating `05-api-contract.md` and the contract tests in the same PR.

## 4. Testing strategy
| Level | Tooling | Must cover |
|---|---|---|
| Unit (core) | JUnit, AssertJ | Money and precision rounding (AM-4), funds and overdraft table (03 §6), inflight commit and void math, split algorithm cases ported from Jblink's `model/*_test.go` |
| Property-based | jqwik | SP-1 (sum of legs = total), BAL-1 and BAL-2 after random operation sequences, split determinism |
| Repository / integration | Testcontainers `postgres:18` | RLS isolation (tenant A cannot see tenant B), immutability triggers, optimistic-lock conflict, reference uniqueness, historical replay SQL including backdated rows, snapshot uniqueness per day |
| Concurrency | Testcontainers PG + Redis, many virtual threads | **No double spend**: N concurrent debits against one balance with limited funds give exactly floor(funds / amt) APPLIED rows, and the final balance ≥ 0. Deadlock freedom with crossing pairs A→B and B→A. Coalescing under contention. **Sync and queued on one source (D-14):** queued debits accepted first, then sync debits on the same source; no queued debit is rejected because of a later sync debit, and the final balance ≥ 0. **Concurrent replay (D-13):** N concurrent identical requests with one reference give exactly one row and one balance effect, and N−1 replays with `Idempotent-Replayed: true`; a different body gives `TXN_IDEMPOTENCY_MISMATCH`. **Hot destination:** N concurrent `skip_queue` credits into one balance give no lost updates, every 423 carries `Retry-After`, and the balance equals the sum of its APPLIED rows |
| Queue / resilience | Testcontainers Redis, Toxiproxy | Kill a worker mid-batch, so the lease moves and nothing is lost or applied twice. Redis restart, then the sweeper and recovery re-drive. Outbox delivers after a DB commit when the immediate publish failed |
| API slice | `@WebMvcTest`, MockMvcTester | Validation messages, the error envelope (06 §1) including the legacy `errors` key, the scope matrix, the omitempty rules |
| **Jblink contract tests** | JSON fixtures recorded from Jblink + RestAssured | For each endpoint in 05: same status code, same JSON field names and types, same error code. Fixtures are captured by running Jblink's own API tests (`api/*_test.go`) against a recording proxy, **or** written by hand from those tests |
| End-to-end | Full stack in compose (api + worker + PG + Redis + Typesense + WireMock for webhook/hook targets) | Queued lifecycle with webhook signature verification, inflight with auto-expiry, atomic bulk rollback, refund of a split, reconciliation run, lineage FIFO/LIFO/PROPORTIONAL, reindex |
| Performance | Gatling/k6 | SLOs in 09 §3, including the contended `skip_queue` scenario and the mixed load (sync P2P plus queued fee legs into one fee GL) |
| Security | OWASP ZAP baseline, unit tests | SSRF guard, scope escalation, cross-owner access, secure mode refused in prod, PII never in logs |

**Porting Jblink tests:** Jblink has extensive tests, for example `transaction_*_test.go`, `balance_monitor_*_test.go` and `api/*_test.go`. For each Go test file, create a matching JUnit test class with the same scenarios. Track coverage of the ported scenarios in `docs/java-ledger-spec/test-parity.md`, produced during implementation.

## 5. Delivery roadmap
Each phase ends with its acceptance criteria green in CI.

| Phase | Scope | Exit criteria |
|---|---|---|
| **0. Foundations** | Repo, build, version pinning, CI, Flyway baseline (02), tenants plus RLS, security filter chain (API keys, JWT, scopes), error handling (06), observability skeleton, compose. **Decisions:** Redisson reliable-queue choice (04 §3.1) and master-key format (07 §1) | RLS isolation test passes. Auth matrix tests pass. `/health` works |
| **1. Core ledger** | Ledgers, balances (including indicators and the general ledger), `skip_queue` transactions, funds and overdraft checks, currency check (D-1), splits, references and idempotency, metadata, GET and filter endpoints, idempotent replay (D-13), the sync-path queued-debit guard (D-14) | Core unit and property tests pass. The no-double-spend and concurrent-replay tests pass. Jblink contract tests pass for these endpoints |
| **2. Async engine** | Outbox, partitioned queues with leases, workers, retry and reject policy, rejection rows, scheduled transactions, recovery, sweeper, backpressure, coalescing, hot lane | Resilience tests pass. The sync-versus-queued ordering test (D-14) passes. Queued→APPLIED p99 ≤ 1 s, and ≤ 2 s under mixed load |
| **3. Inflight, refunds, bulk, dry-run** | 03 §7, §8, §10 and §11, including bulk inflight, auto-commit and auto-expiry, atomic rollback | Lifecycle E2E tests pass |
| **4. Events** | Webhooks (signing), hooks, balance monitors (edge and level) | Webhook E2E with signature verification passes. Edge-trigger CAS test passes |
| **5. Parties** | Identities (with tokenization and KeyProvider), accounts (with the generator), API key management endpoints | Tokenization round-trip passes. PII-in-logs scan is clean |
| **6. History** | Balance-at-time, snapshots job, hash chain plus `verify-chain` | Backdating replay tests pass. Chain verification passes after 1M rows |
| **7. Search** | Typesense collections, indexer, reindex, tenant-scoped search | The search contract tests pass. A cross-tenant leak test passes |
| **8. Reconciliation** | Upload (file and URL with the SSRF guard), rules, three strategies, instant reconciliation, progress resume | Ported Jblink reconciliation scenarios pass |
| **9. Lineage** | Shadow and aggregate balances, allocation strategies, inflight shadows, lineage endpoints | Ported lineage integration scenarios pass |
| **10. Hardening** | Performance tuning to the SLOs, Helm chart, runbooks, backup endpoints, security review, OpenAPI publishing | All SLOs met. Pen-test findings closed |

## 6. Definition of done (per feature)
1. Behaviour matches the cited Jblink source, or a deviation (00 §4) is documented.
2. Unit, integration and contract tests are green, and the Jblink test scenarios are ported.
3. Metrics, traces and logs are in place, with no PII.
4. RLS and tenant isolation are tested for any new table or key.
5. The spec files and the OpenAPI contract are updated.
