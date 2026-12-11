# 04: Remove search and accounts

**What to build:** Typesense search and the account / account-number generator features are gone. `/search` and the account and mocked-account routes answer 404, compose no longer starts Typesense, and the app no longer has a `reindex` command mode. They are removed together because the search indexer reads accounts (and identities, which ticket 05 removes next) (source: Q14/15, Phase 1 items 3, 5 and 8).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] WHEN a caller calls `/search/...`, any `/accounts` route or the mocked-account route THE SYSTEM SHALL respond 404 `GEN_NOT_FOUND` JSON.
- [ ] Transactions, balances, ledgers and identities are no longer indexed: the INDEX outbox type, the index queue consumer, the search integration, the Typesense health indicator and test container, and the `--ledger.command=reindex` mode are removed. Starting the app with that command fails fast with a clear message.
- [ ] The `typesense` service and its volume and env vars are removed from `docker-compose.yaml`, and the app starts with no Typesense config.
- [ ] Account services, integration, controllers and validators are removed.
- [ ] A new forward-only `V40.x__drop_*` migration drops `accounts` (and its identity FK with it). Pending INDEX outbox rows are cleared.
- [ ] Cleanup: scopes, yml sections, contract JSON, Postman folders and `folders.json` deps (19→15 removed), frontend registry / OpenAPI / catalog / glossary (the glossary "Account" entry is removed or marked removed), spec sections and documentation.
- [ ] D-numbers; CHANGELOG and migration-doc rows.
- [ ] `./gradlew build` green; Newman + coverage green; Playwright green; docs drift build green.
