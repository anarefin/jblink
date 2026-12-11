# 05: Remove identities, tokenization and KMS

**What to build:** Jblink no longer stores people. Identities, PII tokenization and the key provider / KMS are gone, balances no longer link to an identity, and products own all PII. This is the last removal, so it also closes Phase 1: every removed route answers 404 and every suite is green on the trimmed engine (source: Q8, Q14/15, Phase 1 items 4, 8 and the Phase 1 gate).

**Blocked by:** 02: Remove lineage and backup; 03: Remove hooks and webhooks; 04: Remove search and accounts

**Status:** ready-for-agent

- [ ] WHEN a caller calls any `/identities` route, a tokenize/detokenize route or `PUT /balances/{id}/identity` THE SYSTEM SHALL respond 404 `GEN_NOT_FOUND` JSON.
- [ ] Balance create/read no longer accept or return `identity_id`; sending it follows the kept unknown-param rule (documented).
- [ ] Identity, tokenization, key-provider, PII-tokenizer and KMS code is removed. `AtRestCipher` and the `ledger.tenancy.at-rest-encryption-key` property are deleted now that nothing uses them.
- [ ] A new forward-only `V40.x__drop_*` migration drops the identity FK/column on `balances` (see V7.1), the `identity` table and `tenants.tokenization_key_ref`.
- [ ] The docs say "no PII in `meta_data`" (Q8) in the API docs for every metadata field and in the migration doc.
- [ ] Cleanup: scopes (detokenize scope gone), yml, contract JSON, Postman folders, frontend registry / OpenAPI / catalog / glossary ("Identity" entry), spec sections and documentation; D-numbers; CHANGELOG and migration-doc rows.
- [ ] **Phase 1 gate:** a single API test (Newman or IT) asserts that every route removed by tickets 02–05 returns 404 `GEN_NOT_FOUND` JSON.
- [ ] **Phase 1 gate:** `./gradlew build` green (85% coverage, ArchUnit, NullAway); `node api-tests/run.mjs` and `api-tests/coverage.mjs` green; frontend `npm run test:e2e` green; `docs/documentation/build.mjs` green.
