# 10: `ledger_events` log, transaction events, pull feed and Events page

**What to build:** Every applied transaction leaves an immutable event in a per-tenant, gap-free log written in the same DB transaction as the posting. A product reads the log by polling `GET /events?after=<cursor>`, and the test console has an Events page that teaches cursor polling. This is the replacement for webhooks; the other event writers follow in ticket 11 (source: Q13, Phase 3 items 1–3 and 5).

**Blocked by:** 03: Remove hooks and webhooks

**Status:** ready-for-agent

Schema decided in the spec (kept here because it is the decision):

```
ledger_events(
  id BIGINT GENERATED ALWAYS AS IDENTITY,
  event_id UUID, tenant_id, seq BIGINT,   -- seq: per-tenant monotonic, gap-free via a per-tenant counter row updated in the same tx
  type TEXT, aggregate_type TEXT, aggregate_id TEXT,
  payload JSONB,                          -- snapshot at commit
  occurred_at TIMESTAMPTZ)                -- partitioned by month; RLS; append-only trigger; no deletes
```

- [ ] A migration creates `ledger_events` as above, partitioned by month (with a mechanism to create future partitions), covered by RLS, with an append-only trigger and DELETE revoked, plus the per-tenant counter table.
- [ ] WHEN a transaction is applied (sync or queued) THE SYSTEM SHALL insert a `transaction.applied` event (Blnk event name) in the same DB transaction, with `seq` = the next per-tenant value and `payload` = the transaction as committed. A rolled-back posting leaves no event and no seq gap.
- [ ] `GET /events?after=<seq>&limit=&type=` (scope `events:read`, tenant-scoped) returns events in `seq` order after the cursor, plus `next_cursor`. `limit` follows the kept limit rules (max 100), and `type` filters by event type.
- [ ] The scope `events:read` is added to the scope matrix and to the API-key / JWT docs.
- [ ] OpenAPI, the contract JSON, a new Postman "Events" folder (post a transaction, then poll the feed), the frontend registry and a new console **Events** page (explains cursor polling step by step, with a "fetch next page" button), and documentation are added.
- [ ] Tests: concurrent posts across threads give a feed with no gaps and no duplicates per tenant; the payload equals the state at commit even after a later metadata update; RLS isolation between tenants; append-only trigger IT; Playwright test for the Events page.
- [ ] D-number for the event-log decision; CHANGELOG lines.
- [ ] `./gradlew build`, Newman + coverage, Playwright and docs drift build green.
