# 03: Remove hooks and webhooks

**What to build:** Jblink no longer pushes to tenant URLs. Hook and webhook routes and tenant webhook settings are gone from the API and the test console, and nothing signs or sends outbound HTTP. The code that used to write WEBHOOK outbox rows (transaction, bulk, inflight, queued batch, queued rejection and monitor events) temporarily emits nothing; ticket 10 rewires it to `ledger_events`. Hooks go in the same ticket because hook calls sign through the webhook signer (source: Q13, Phase 1 items 1, 2 and 8).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] WHEN a caller calls any `/hooks` route THE SYSTEM SHALL respond 404 `GEN_NOT_FOUND` JSON.
- [ ] WHEN a tenant is created, updated or read THE SYSTEM SHALL neither accept nor return `webhook_url` or `webhook_secret`; sending them follows the kept unknown-param rule, which is documented. The frontend admin tenant form no longer shows them.
- [ ] No transaction, bulk, inflight, queued or monitor path writes a WEBHOOK or HOOK outbox row, and no pre-transaction hook dispatch runs. Each former writer call site keeps a clearly marked seam (e.g. a no-op event sink) for ticket 10 to use.
- [ ] The WEBHOOK and HOOK outbox types, the hook/webhook queue consumers and config, the webhook signer/sender and the hook caller are removed. `AtRestCipher` stays because KMS still uses it (ticket 05 deletes it).
- [ ] A new forward-only `V40.x__drop_*` migration drops the `hooks` table and the tenant `webhook_url` / `webhook_secret` columns. Pending outbox rows of the removed types are deleted or marked dead in that migration, so no worker chokes on an unknown type.
- [ ] Cleanup: scopes, yml sections, contract JSON, Postman hooks/webhooks folders, the webhook fields in the tenant folder and `folders.json` deps (04→03 removed), frontend registry / OpenAPI / catalog / glossary, spec sections and documentation.
- [ ] D-numbers for both removals; CHANGELOG and migration-doc rows.
- [ ] `./gradlew build` green; Newman + coverage green; Playwright green; docs drift build green.
