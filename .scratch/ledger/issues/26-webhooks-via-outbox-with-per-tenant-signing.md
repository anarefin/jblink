# 26: Webhooks via outbox with per-tenant signing

**What to build:** A tenant that has configured a `webhook_url` receives a signed HTTP POST `{event, data}` for every ledger event in the catalogue (transaction status changes, balance and ledger creation, metadata updates), signed with that tenant's own webhook secret and carrying its custom headers. Events are written to the outbox in the same DB transaction as the ledger change, so none are lost if a process crashes, and failed deliveries are retried with backoff and dead-lettered after the last attempt. A consumer can verify each delivery's signature and deduplicate redeliveries.

**Blocked by:** 13: Queued transaction accepted with outbox relay

**Status:** ready-for-agent

- [ ] WHEN a ledger change that emits an event commits THE SYSTEM SHALL have written a `WEBHOOK` outbox row for it in the same DB transaction; a rollback SHALL leave no event (D-2, CG-3, 04 §8).
- [ ] WHEN the outbox relay dispatches a `WEBHOOK` row THE SYSTEM SHALL publish it to the `ledger:q:webhook` delivery queue (concurrency `ledger.queue.webhook-concurrency`, default 20), which POSTs `{"event": "<name>", "data": <entity JSON>}` to the tenant's `webhook_url` with connect timeout 5 s and read timeout 30 s (08 §1).
- [ ] Every delivery SHALL carry `X-Blnk-Timestamp = <unix seconds>` and `X-Blnk-Signature = hex(HMAC_SHA256(tenant.webhook_secret, timestamp + "." + body))`, plus the tenant's `webhook_headers` (D-11, 07 §9).
- [ ] WHEN tenant A's event is delivered THE SYSTEM SHALL use only tenant A's URL, headers and secret; no event of tenant A SHALL ever reach tenant B's URL (07 §3).
- [ ] WHEN a delivery gets a non-2xx response or an I/O error THE SYSTEM SHALL retry with exponential backoff from 1 s capped at 1 h, for up to 10 attempts, then dead-letter it and count it; `ledger.webhook.delivery.total` is tagged by outcome (08 §1, 09 §2).
- [ ] WHEN a tenant has no `webhook_url` THE SYSTEM SHALL complete the outbox row without an HTTP call and without counting a failure.
- [ ] The event names SHALL match the catalogue for every feature that exists: `transaction.queued` / `.scheduled` / `.applied` / `.inflight` / `.void` / `.rejected` (with `transaction.unknown` as fallback), `balance.created` (including indicator auto-create), `ledger.created`, and `<entity>.metadata.updated`; later features (bulk, monitors, identities) add their rows to the same pipeline (08 §1).
- [ ] The tenant's `webhook_secret` SHALL be stored encrypted at rest and never logged; delivery logs carry tenant ID, event name and outcome only (D-11, 02 §2.1, 09 §2).
- [ ] Events for the same aggregate SHALL be dispatched in outbox `id` order (best effort), and a redelivered event SHALL carry the same body, so consumers can deduplicate on `data.transaction_id` + `event` (04 §8, 08 §1).
- [ ] Tests: unit test of the signature against a known vector; integration test that the outbox delivers after a commit when the immediate publish failed (10 §4); WireMock tests for retry, dead-letter and per-tenant headers; the end-to-end "queued lifecycle with webhook signature verification" scenario in compose, where WireMock verifies the HMAC (10 §4, phase 4 exit); port Blnk's `webhooks_test.go` scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
