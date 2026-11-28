# 27: Hooks stored in Postgres, cached in Redis, pre (non-blocking) and post

**What to build:** A tenant administrator can register HTTP hooks with `POST /hooks` that the ledger calls before (`PRE_TRANSACTION`) or after (`POST_TRANSACTION`) each transaction, and manage them with get, list, update and delete. Hooks are stored in PostgreSQL and cached in Redis. Each call is signed like a webhook, retried up to the hook's own `retry_count` within its own `timeout`, and records `last_run` and `last_success`. As in Blnk, pre-transaction hooks do not block or change the transaction.

**Blocked by:** 26: Webhooks via outbox with per-tenant signing

**Status:** ready-for-agent

- [ ] WHEN a caller with the tenant master key, a `tenant_admin` JWT or the `hooks:*` scope calls `POST /hooks` with `{name, url, type, active, timeout, retry_count}` THE SYSTEM SHALL store the hook with a `hook_` ID and respond 201; defaults are `active=true`, `timeout=30`, `retry_count=3` (05 §12, 01 §3.9, D-5).
- [ ] WHEN any hook endpoint is called without master-key, `tenant_admin` or `hooks:*` rights THE SYSTEM SHALL respond 403 `AUTH_MASTER_KEY_REQUIRED` (07 §5, 06 §3).
- [ ] WHEN `name`, `url` or `type` is missing, `type` is not `PRE_TRANSACTION`/`POST_TRANSACTION`, or `retry_count` is outside 0–10 THE SYSTEM SHALL respond 400 `HOOK_INVALID`; an unknown hook → 404 `HOOK_NOT_FOUND`; hook errors use the bare `{code, message, details, error_detail}` shape (02 §2.12, 06 §1).
- [ ] `PUT /hooks/{id}`, `GET /hooks/{id}`, `GET /hooks?type=…` and `DELETE /hooks/{id}` (200 `{message: "hook deleted successfully"}`) SHALL behave as 05 §12 describes, and hook create, update and delete SHALL be written to the application audit log (07 §11).
- [ ] The active hooks per (tenant, type) SHALL be cached in Redis with a 5-minute TTL under a tenant-prefixed key, and the cache SHALL be evicted on every create, update and delete, so a change takes effect on the next transaction (08 §2, 07 §3).
- [ ] WHEN a transaction is applied THE SYSTEM SHALL enqueue the tenant's active `PRE_TRANSACTION` hooks at the start of execution without waiting for them, and SHALL write a `HOOK` outbox row for `POST_TRANSACTION` hooks in the same DB transaction as the ledger write; hook outcomes never change the transaction (D-12, 03 §4 steps 3 and 9, 08 §2).
- [ ] Each hook call SHALL POST `{transaction_id, hook_type, timestamp, data: <transaction>}` with `X-Blnk-Signature`, `X-Blnk-Timestamp` (tenant secret, as in 07 §9), `X-Hook-ID` and `X-Hook-Type`, honour the hook's `timeout`, retry up to its `retry_count`, and then update `last_run`, and `last_success` when the response is 2xx with `success: true` (08 §2).
- [ ] Pre-transaction dispatch SHALL go through a single pre-transaction hook interface so that a later blocking mode (`ledger.hooks.pre-blocking=true`) can call hooks synchronously and reject on `success=false`; that mode is out of scope here and the default matches Blnk (D-12).
- [ ] Inactive hooks SHALL never be called, and one tenant's hooks SHALL never fire for another tenant's transactions (07 §3).
- [ ] Tests: API-slice tests for the auth rule and validation; integration tests for CRUD, cache eviction and the RLS isolation of the hooks table; WireMock tests for signing headers, timeout, retry count and `last_success`; an end-to-end run where pre and post hooks fire for a queued transaction; port Blnk's `internal/hooks` test scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
