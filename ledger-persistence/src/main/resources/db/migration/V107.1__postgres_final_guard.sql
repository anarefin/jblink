-- Jledger ticket 07 (Q7, D-107): Postgres is the final correctness guard; Redis locks and the
-- application checks are a performance layer only. Runs as ledger_owner.
--
-- (1) Balance floor. available = balance - inflight_debit_balance (FundsCheck). An UPDATE that
-- lowers available below 0 is refused unless the writing transaction declared a lower floor for
-- that balance in the transaction-local setting jblink.balance_floors, a JSON object
-- {"<balance_id>": "<floor in minor units>" | null}. null means unlimited (allow_overdraft with no
-- limit); "-500" means an overdraft limit of 500 minor units. A balance not named gets floor 0.
-- Writes that do not lower available (credits, hold commits, voids) always pass, so an overdrawn
-- balance can still be credited. The trigger applies to every role. It runs AFTER the row is
-- written, so the BAL-1..3 CHECK constraints report their own violations first.
CREATE FUNCTION ledger.balances_guard_floor() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  old_available NUMERIC := OLD.balance - OLD.inflight_debit_balance;
  new_available NUMERIC := NEW.balance - NEW.inflight_debit_balance;
  floors JSONB;
  declared JSONB;
  floor_amount NUMERIC := 0;
BEGIN
  IF new_available >= 0 OR new_available >= old_available THEN
    RETURN NEW;
  END IF;
  floors := NULLIF(current_setting('jblink.balance_floors', true), '')::jsonb;
  IF floors IS NOT NULL AND floors ? NEW.balance_id THEN
    declared := floors -> NEW.balance_id;
    IF jsonb_typeof(declared) = 'null' THEN
      RETURN NEW;
    END IF;
    floor_amount := (declared #>> '{}')::numeric;
  END IF;
  IF new_available < floor_amount THEN
    -- Worded as Postgres words a CHECK failure, so drivers and Hibernate extract the name.
    RAISE EXCEPTION 'new row for relation "balances" violates check constraint "bal_available_floor"'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_available_floor',
        DETAIL = format('balance %s would go below its floor', NEW.balance_id);
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balances_guard_floor
  AFTER UPDATE ON ledger.balances
  FOR EACH ROW EXECUTE FUNCTION ledger.balances_guard_floor();

-- (2) (tenant_id, reference) uniqueness already exists as uq_txn_reference (V8.1); nothing to add.

-- (3) Consumer-side dedupe: the stream worker records the message key (the queued parent
-- transaction id) in the same database transaction as the posting, so a redelivered message
-- finds its key and is skipped.
CREATE TABLE ledger.processed_messages (
  tenant_id      TEXT NOT NULL REFERENCES ledger.tenants,
  message_key    TEXT NOT NULL,
  transaction_id TEXT NOT NULL,
  processed_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT processed_messages_pkey PRIMARY KEY (tenant_id, message_key)
);
SELECT ledger.apply_tenant_rls('ledger.processed_messages');
GRANT SELECT, INSERT ON ledger.processed_messages TO ledger_app;
