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

## 2. Package layout (layered, one Gradle project; A-12, ADR 0009)
One Spring Boot project at the repository root. The layers are packages under `com.jblink.ledger`, not Gradle modules:
```
src/main/java/com/jblink/ledger/
  common/        enums/, exception/ (sealed LedgerException + ErrorCode), util/ (Ids, Money, hashing), filter/
  persistence/   entity/ (JPA @Entity), repository/ (Spring Data + native SQL), specification/ (filter DSL), config/
  service/       service interfaces and ports, impl/, domain/ (pure logic, no Spring/JPA), model/, config/
  queue/         config/, producer/, consumer/, lease/, lock/, outbox/, scheduler/, hotlane/
  security/      config/, filter/, service/, context/
  integration/   export/, net/, reconciliation/
  web/           controller/, dto/request, dto/response, mapper/, validation/, advice/, filter/
  app/           profile config (api|worker), observability/, runner/ (CLI); LedgerApplication is in the base package
src/main/resources/  application.yml, db/migration (Flyway)
src/test/java/com/jblink/ledger/testsupport/  Testcontainers fixtures, IsolatedDatabase, invariant checker, slice-test support
src/test/resources/  test config, Jblink contract baseline and fixtures
```
Dependencies point down: `common <- persistence <- service <- queue / security <- integration <- web <- app`. A layer may use only the layers to its left, and `queue` and `security` do not use each other. Before ADR 0009 these were nine Gradle modules (`ledger-common` ... `ledger-app`, `ledger-test-support`), merged without moving a package.

**ArchUnit rules:**
- The layer order above, and no cycle between top-level packages (ADR 0009: this replaces the boundaries the Gradle modules enforced).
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
| Repository / integration | Testcontainers `postgres:18` | Immutability triggers, optimistic-lock conflict, reference uniqueness, historical replay SQL including backdated rows, snapshot uniqueness per day |
| Concurrency | Testcontainers PG + Redis, many virtual threads | **No double spend**: N concurrent debits against one balance with limited funds give exactly floor(funds / amt) APPLIED rows, and the final balance ≥ 0. Deadlock freedom with crossing pairs A→B and B→A. Coalescing under contention. **Sync and queued on one source (D-14):** queued debits accepted first, then sync debits on the same source; no queued debit is rejected because of a later sync debit, and the final balance ≥ 0. **Concurrent replay (D-13):** N concurrent identical requests with one reference give exactly one row and one balance effect, and N−1 replays with `Idempotent-Replayed: true`; a different body gives `TXN_IDEMPOTENCY_MISMATCH`. **Hot destination:** N concurrent `skip_queue` credits into one balance give no lost updates, every 423 carries `Retry-After`, and the balance equals the sum of its APPLIED rows |
| Queue / resilience | Testcontainers Redis, Toxiproxy | Kill a worker mid-batch, so the lease moves and nothing is lost or applied twice. Redis restart, then the sweeper and recovery re-drive. Outbox delivers after a DB commit when the immediate publish failed |
| API slice | `@WebMvcTest`, MockMvcTester | Validation messages, the error envelope (06 §1) including the legacy `errors` key, the role route table (07 §4), the omitempty rules |
| **Jblink contract tests** | JSON fixtures recorded from Jblink + RestAssured | For each endpoint in 05: same status code, same JSON field names and types, same error code. Fixtures are captured by running Jblink's own API tests (`api/*_test.go`) against a recording proxy, **or** written by hand from those tests |
| End-to-end | Full stack in compose (Envoy mTLS on 8443 + api + worker + PG + Redis) | Queued lifecycle, inflight with auto-expiry, atomic bulk rollback, refund of a split, reconciliation run |
| Performance | Gatling/k6 | SLOs in 09 §3, including the contended `skip_queue` scenario and the mixed load (sync P2P plus queued fee legs into one fee GL) |
| Security | OWASP ZAP baseline, unit tests | SSRF guard, XFCC trust rules (untrusted address, missing header, closest hop; 07 §2), caller-to-role mapping and 401/403 (07 §3 to §5), secure mode refused in prod, PII never in logs |

**Porting Jblink tests:** Jblink has extensive tests, for example `transaction_*_test.go`, `balance_monitor_*_test.go` and `api/*_test.go`. For each Go test file, create a matching JUnit test class with the same scenarios. Track coverage of the ported scenarios in `docs/java-ledger-spec/test-parity.md`, produced during implementation.

## 5. Delivery roadmap
Each phase ends with its acceptance criteria green in CI.

> Note (2026-12-11): this roadmap was written when Jblink was multi-tenant with API keys; tenancy and API keys were removed by ADR 0005 and phases 0 and 5 are restated for the current design.

| Phase | Scope | Exit criteria |
|---|---|---|
| **0. Foundations** | Repo, build, version pinning, CI, Flyway baseline (02), mTLS caller identity (Envoy in compose, XFCC, `ledger.security.callers` roles; 07), error handling (06), observability skeleton, compose. **Decision:** Redisson reliable-queue choice (04 §3.1) | Caller identity and role matrix tests pass. `/health` works |
| **1. Core ledger** | Ledgers, balances (including indicators and the general ledger), `skip_queue` transactions, funds and overdraft checks, currency check (D-1), splits, references and idempotency, metadata, GET and filter endpoints, idempotent replay (D-13), the sync-path queued-debit guard (D-14) | Core unit and property tests pass. The no-double-spend and concurrent-replay tests pass. Jblink contract tests pass for these endpoints |
| **2. Async engine** | Outbox, partitioned queues with leases, workers, retry and reject policy, rejection rows, scheduled transactions, recovery, sweeper, backpressure, coalescing, hot lane | Resilience tests pass. The sync-versus-queued ordering test (D-14) passes. Queued→APPLIED p99 ≤ 1 s, and ≤ 2 s under mixed load |
| **3. Inflight, refunds, bulk, dry-run** | 03 §7, §8, §10 and §11, including bulk inflight, auto-commit and auto-expiry, atomic rollback | Lifecycle E2E tests pass |
| **4. Events** | Balance monitors (edge and level); webhooks and hooks removed by jledger ticket 03 (D-103.1/D-103.2) | Edge-trigger CAS test passes |
| **5. Parties** | Removed: accounts by jledger ticket 04; identities, tokenization and KeyProvider by ticket 05 (D-105.1) | PII-in-logs scan is clean |
| **6. History** | Balance-at-time, snapshots job, hash chain plus `verify-chain` | Backdating replay tests pass. Chain verification passes after 1M rows |
| **7. Search** | Removed by jledger ticket 04 (D-104.1) | — |
| **8. Reconciliation** | Upload (file and URL with the SSRF guard), rules, three strategies, instant reconciliation, progress resume | Ported Jblink reconciliation scenarios pass |
| **9. Lineage** (removed, D-102.2) | Shadow and aggregate balances, allocation strategies, inflight shadows, lineage endpoints | Ported lineage integration scenarios pass |
| **10. Hardening** | Performance tuning to the SLOs, Helm chart, runbooks, security review, OpenAPI publishing | All SLOs met. Pen-test findings closed |

## 6. Definition of done (per feature)
1. Behaviour matches the cited Jblink source, or a deviation (00 §4) is documented.
2. Unit, integration and contract tests are green, and the Jblink test scenarios are ported.
3. Metrics, traces and logs are in place, with no PII.
4. Any new route has its required role in the route table (07 §4), with a 403 test for a caller without it.
5. The spec files and the OpenAPI contract are updated.
