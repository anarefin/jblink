-- jledger ticket 04 (Q14/15, D-104.1, D-104.2): accounts and Typesense search are removed.
-- Forward only; runs as ledger_owner (BYPASSRLS), so it sees every tenant's rows.
-- Dropping the table drops its foreign keys to ledgers, identity and balances with it.
DROP TABLE IF EXISTS ledger.accounts;

-- Nothing consumes INDEX events any more. The event_type CHECK still lists INDEX so that this
-- migration does not race the sibling removals rewriting the same constraint.
DELETE FROM ledger.outbox_events WHERE event_type = 'INDEX';
