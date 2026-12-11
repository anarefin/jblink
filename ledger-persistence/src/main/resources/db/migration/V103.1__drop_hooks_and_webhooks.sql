-- jledger ticket 03 (Q13, D-103.1, D-103.2): webhooks and hooks are removed. Runs as ledger_owner.
-- Forward-only: the hooks table (V27.1) and the tenant webhook settings (V3.1) are dropped.

DROP TABLE ledger.hooks;

ALTER TABLE ledger.tenants
  DROP COLUMN webhook_url,
  DROP COLUMN webhook_secret,
  DROP COLUMN webhook_headers;

-- Nothing delivers WEBHOOK or HOOK events any more, so a relay must never claim one. They are
-- delivery bookkeeping, not ledger records, so every such row goes, whatever its status.
-- The outbox_event_type CHECK keeps its values (see V21.1): sibling tickets re-create it.
DELETE FROM ledger.outbox_events WHERE event_type IN ('WEBHOOK', 'HOOK');
