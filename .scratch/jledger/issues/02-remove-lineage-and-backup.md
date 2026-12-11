# 02: Remove lineage and backup

**What to build:** Fund lineage / allocation and the backup API no longer exist in Jblink. Their routes answer 404 `GEN_NOT_FOUND` JSON, their code, config, tests, Postman folders, frontend entries and docs are gone, and the database no longer holds lineage data. Split distribution, which lineage shared code with, keeps working, and MinIO stays in compose for the Phase 5 export (source: Q14/15, Phase 1 items 6–8).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] WHEN a caller calls any former lineage route (the lineage endpoints on balances and transactions) or any backup route THE SYSTEM SHALL respond 404 with the standard `GEN_NOT_FOUND` JSON envelope.
- [ ] Balance creation no longer accepts or returns lineage-tracking fields; a request that sends one is handled under the kept unknown-param rule (400) and that is documented.
- [ ] The lineage dispatcher, the LINEAGE outbox type and its lineage-only domain types are removed. The split-allocation helper is removed **only if** nothing but lineage uses it; split-distribution transactions still post correctly (existing split tests stay green).
- [ ] A new forward-only Flyway migration (next free `V40.x__drop_*`) drops `lineage_mappings` and any lineage columns, and revokes the V39.1 backup read grants. No applied V-file is edited or deleted.
- [ ] MinIO remains in `docker-compose.yaml`; only the backup client and its config go.
- [ ] Cleanup for these two features: scope-matrix entries, `application.yml` sections, contract JSON entries, the Postman folders and their `api-tests/folders.json` deps, frontend registry / OpenAPI / catalog / glossary entries, spec sections (02/05/07/08/09, test-parity) and `docs/documentation` pages.
- [ ] D-numbers record both removals; CHANGELOG "Removed" lines and migration-doc "Removed features" rows are added.
- [ ] `./gradlew build` green; Newman + coverage green; Playwright green; docs drift build green.
