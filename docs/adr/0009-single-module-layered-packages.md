# One Gradle project with layered packages

Status: accepted, 2026-12-15. Supersedes the multi-module layout of A-12 (`docs/java-ledger-spec/10-project-structure-and-testing.md` §2 before this date).

## Context

Jblink was built as nine Gradle modules: `ledger-common → ledger-persistence → ledger-service → ledger-queue → ledger-security → ledger-integration → ledger-web → ledger-app`, plus `ledger-test-support`. The architecture review of 2026-12-15 (`docs/architecture-review-2026-12.md`, section A) found that the modules cost more than they returned:

- **One deployable, no other consumer.** Every module ends up in one Spring Boot jar, and no other service uses any of them. Modules were never a reusable contract.
- **No isolation in practice.** Every edge was `api(...)`, so `web` could see the repositories in `persistence`. The ArchUnit rules already enforced the real layering.
- **A bogus edge.** `ledger-security` declared `ledger-queue` but imported nothing from it.
- **Cost.** Each change crossed several build units, and each module needed its own test application, test classpath and Testcontainers instance.

## Decision

1. **One Spring Boot project at the repository root** (`src/main`, `src/test`, one `build.gradle.kts`). The `buildSrc` convention plugin is inlined into the root build, with the same quality gates: Error Prone, NullAway, Spotless, `-Werror`, JaCoCo 85 % on `service.domain` and `service.impl`, and the `slowTest` and `invariantTest` tasks.
2. **The packages stay layered and unchanged**: `com.jblink.ledger.{common, persistence, service, queue, security, integration, web, app}`. No class moved package. We do not package by feature and we do not use Spring Modulith (a stakeholder choice; A-12 keeps the traditional layered style).
3. **ArchUnit now enforces the layer order** the modules used to enforce (`LedgerArchitectureRules.layersFollowTheModuleOrder`). A layer may be used only by the layers measured at the merge, as listed below. In addition, the top-level packages must have no cycles. This is stricter than the old module graph: `queue` does not touch `persistence`, and `security` does not touch `queue`.

   | Layer | May be used by |
   |---|---|
   | common | every layer |
   | persistence | service |
   | service | queue, security, integration, web, app |
   | queue | integration, app |
   | security | app |
   | integration | web, app |
   | web | app |
   | app | nothing |

4. **`ledger-test-support` becomes the test package `com.jblink.ledger.testsupport`.** The slice test applications (persistence, service, queue) are marked `@SliceTestApplication`. That marker keeps them and their in-process fakes out of the full application's component scan, and it keeps `application.yml` out of their context, just as when each module had its own test classpath.

## Consequences

- One build unit: no inter-module wiring, and one test JVM with one Postgres and one Redis container. A test that writes state other tests read (hand-written chain columns, event seqs far above the counter) runs in a database of its own (`IsolatedDatabase`, or `LedgerContainers.createMigratedDatabase`).
- The boundaries are checked when `./gradlew check` runs the ArchUnit tests, not when the code compiles. A wrong import compiles, and the architecture test then fails.
- Restructuring `service.impl` (review A.4) is a separate decision. The layered packages make it possible later without touching the build.
- Paths in tooling and docs moved: `build/libs/ledger.jar`, `./gradlew loadTestInvariants`, and `src/main/resources/db/migration`.
