# 01: Walking skeleton

**What to build:** An operator can run `docker compose up` on a laptop and get a running ledger service backed by PostgreSQL 18, Redis 8, Typesense and MinIO, with the database schema created by Flyway before the API starts. `GET /` answers `"server running..."` and `GET /health` reports whether the service can reach its database. A developer can run `./gradlew check` and get a green build that already enforces the layering rules and runs an integration test against real containers. This is the first runnable app; every later ticket builds on it.

**Blocked by:** None (can start immediately)

**Status:** done

- [ ] WHEN an operator runs `docker compose up` THE SYSTEM SHALL start `postgres:18` (18.7), `redis:8` (8.12, AOF everysec), MinIO and the ledger app (api and worker profiles together), with Typesense 30.2 available under the `search` compose profile, and SHALL run a migration step (`--ledger.command=migrate`) that completes before the API accepts traffic (09 §5, 00 §6).
- [ ] WHEN a client calls `GET /` without credentials THE SYSTEM SHALL respond 200 with `"server running..."` (API-7).
- [ ] WHEN a client calls `GET /health` THE SYSTEM SHALL respond 200 `{"status":"UP"}` while the database is reachable, and 503 with status `DOWN` when it is not (09 §2, API-7).
- [ ] WHEN the app starts without a datasource URL or a Redis address THE SYSTEM SHALL fail start-up with a configuration validation error; settings bind under the `ledger` prefix to validated records, `server.port` defaults to 5001, and virtual threads are enabled (09 §1, A-10).
- [ ] WHEN legacy Jblink variables `JBLINK_SERVER_PORT`, `JBLINK_DATA_SOURCE_DNS` (a `postgres://` DSN) and `JBLINK_REDIS_DNS` are set THE SYSTEM SHALL map them onto the Spring properties, with native `LEDGER_…`/Spring names taking precedence (09 §1, §1.1). Later tickets add the mappings for their own properties.
- [ ] THE SYSTEM SHALL create, through the Flyway baseline, the `ledger` schema and the `ledger_owner` (runs Flyway), `ledger_app` (no `BYPASSRLS`, runtime role) and `ledger_admin` (`BYPASSRLS`) database roles; the app connects at runtime as `ledger_app`. Business tables are added by the tickets that own them, as new numbered migrations (02 §3, A-9).
- [ ] THE SYSTEM SHALL configure JSON as snake_case with `USE_BIG_DECIMAL_FOR_FLOATS` and `WRITE_BIGDECIMAL_AS_PLAIN`, and serialize timestamps as RFC 3339 UTC with `Z` (API-2, API-3, AM-6).
- [ ] A reusable Testcontainers fixture SHALL start `postgres:18` and `redis:8`, apply the migrations, and back at least one integration test that boots the app and checks `GET /` and `GET /health` end to end (10 §4).
- [ ] ArchUnit tests SHALL enforce the 10 §2 rules: dependencies point web → service → persistence → common; controllers never depend on repositories or entities; only service classes are `@Transactional`; the service domain package depends on no Spring, JPA or Redisson types; entities are never returned from controllers; no `double`/`float` fields or parameters in money paths (10 §2, §3).
- [ ] `./gradlew check` SHALL pass locally with Spotless (google-java-format), `-Xlint:all -Werror`, Error Prone with NullAway on `@NullMarked` packages, the ArchUnit tests and the JaCoCo report (10 §1). CI pipelines are out of scope (A-13).
- [ ] Definition of done (10 §6) met, adapted: no business tables exist yet, so no RLS test; start-up and health logs contain no secrets or connection passwords; the compose file and how to start it are documented in the repo README.
