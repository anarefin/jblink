-- jledger ticket 05 (Q8, Q14/15, D-105.1): identities, PII tokenization and KMS are removed.
-- Products own PII; Jblink stores none. Forward only; runs as ledger_owner (BYPASSRLS).

-- The balances -> identity foreign key (V29.1) and the identity column with its indexes (V7.1).
-- Dropping the column drops balances_identity_id_idx and balances_tenant_currency_identity_idx.
ALTER TABLE ledger.balances DROP CONSTRAINT IF EXISTS balances_identity_id_fkey;
ALTER TABLE ledger.balances DROP COLUMN IF EXISTS identity_id;

-- The identity table (V29.1); its RLS policies, indexes and sequence go with it.
DROP TABLE IF EXISTS ledger.identity;

-- The tenant's wrapped tokenization data key (V3.1).
ALTER TABLE ledger.tenants DROP COLUMN IF EXISTS tokenization_key_ref;
