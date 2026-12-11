-- Jledger ticket 06 (Q4, spec Phase 2 item 1): committed money rows are append-only. A correction
-- is a linked reversal (POST /transactions/{id}/reverse), never an UPDATE or DELETE. Runs as
-- ledger_owner.

-- Transactions (extends V8.1): name the committed money column that a change touches. Every other
-- column except meta_data and the chain columns stays immutable through the catch-all, as before.
-- A status never changes on a row: inflight commit/void and queued apply/reject write new rows.
CREATE OR REPLACE FUNCTION ledger.transactions_guard_immutable() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  money_column TEXT;
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'transaction % cannot be deleted', OLD.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  money_column := CASE
    WHEN NEW.amount IS DISTINCT FROM OLD.amount THEN 'amount'
    WHEN NEW.precise_amount IS DISTINCT FROM OLD.precise_amount THEN 'precise_amount'
    WHEN NEW.precision IS DISTINCT FROM OLD.precision THEN 'precision'
    WHEN NEW.currency IS DISTINCT FROM OLD.currency THEN 'currency'
    WHEN NEW.source IS DISTINCT FROM OLD.source THEN 'source'
    WHEN NEW.destination IS DISTINCT FROM OLD.destination THEN 'destination'
    WHEN NEW.status IS DISTINCT FROM OLD.status THEN 'status'
  END;
  IF money_column IS NOT NULL THEN
    RAISE EXCEPTION
      'transaction % is immutable: % cannot change (only meta_data and the chain columns can change)',
      OLD.transaction_id, money_column
      USING ERRCODE = 'check_violation';
  END IF;
  IF (to_jsonb(NEW) - ARRAY['meta_data', 'chain_seq', 'chain_prev_hash', 'chain_hash'])
       IS DISTINCT FROM
     (to_jsonb(OLD) - ARRAY['meta_data', 'chain_seq', 'chain_prev_hash', 'chain_hash']) THEN
    RAISE EXCEPTION
      'transaction % is immutable: only meta_data and the chain columns can change',
      OLD.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;

-- Balances (alongside V7.1's currency/precision guard, as a separate trigger so later guards on
-- balances can be added without replacing this one): the identity columns never change, and the
-- committed totals credit_balance and debit_balance only grow. Money leaves a balance by a new
-- posting, never by rewriting a total. A balance row is never deleted.
CREATE FUNCTION ledger.balances_guard_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'balance % cannot be deleted', OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.balance_id IS DISTINCT FROM OLD.balance_id
     OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
     OR NEW.ledger_id IS DISTINCT FROM OLD.ledger_id
     OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
    RAISE EXCEPTION 'balance % identity (balance_id, tenant_id, ledger_id, created_at) cannot change',
      OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  -- A negative total is left to the bal_*_nonneg CHECKs (V7.1), which name the constraint.
  IF NEW.credit_balance < OLD.credit_balance AND NEW.credit_balance >= 0 THEN
    RAISE EXCEPTION 'balance % credit_balance cannot decrease (% to %)',
      OLD.balance_id, OLD.credit_balance, NEW.credit_balance
      USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.debit_balance < OLD.debit_balance AND NEW.debit_balance >= 0 THEN
    RAISE EXCEPTION 'balance % debit_balance cannot decrease (% to %)',
      OLD.balance_id, OLD.debit_balance, NEW.debit_balance
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balances_guard_append_only
  BEFORE UPDATE OR DELETE ON ledger.balances
  FOR EACH ROW EXECUTE FUNCTION ledger.balances_guard_append_only();

-- The transaction journal (V8.1) is an audit trail: rows are only ever inserted.
CREATE FUNCTION ledger.guard_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only: % is not allowed', TG_TABLE_NAME, TG_OP
    USING ERRCODE = 'check_violation';
END
$$;
CREATE TRIGGER transaction_journal_append_only
  BEFORE UPDATE OR DELETE ON ledger.transaction_journal
  FOR EACH ROW EXECUTE FUNCTION ledger.guard_append_only();

-- TRUNCATE skips row triggers, so refuse it per statement on every money table.
CREATE TRIGGER transactions_no_truncate
  BEFORE TRUNCATE ON ledger.transactions
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER balances_no_truncate
  BEFORE TRUNCATE ON ledger.balances
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
CREATE TRIGGER transaction_journal_no_truncate
  BEFORE TRUNCATE ON ledger.transaction_journal
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();

-- Neither runtime role may delete money rows, whatever an earlier grant said.
REVOKE DELETE, TRUNCATE ON ledger.transactions, ledger.balances, ledger.transaction_journal,
  ledger.balance_snapshots FROM ledger_app, ledger_admin;
REVOKE UPDATE ON ledger.transaction_journal FROM ledger_app, ledger_admin;
