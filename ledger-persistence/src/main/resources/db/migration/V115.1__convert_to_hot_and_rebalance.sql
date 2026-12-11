-- Jledger ticket 15 (Q12, spec Phase 4 items 3-4; D-115.1, D-115.2): converting an existing balance
-- to hot, and the shard rebalancer's internal transfers. Runs as ledger_owner.

-- (1) Conversion. POST /balances/{id}/shard sets shard_count on a balance that has none and zeroes
-- the row's committed amounts in the same UPDATE; balances_create_shards (replaced below) then
-- creates the shards carrying exactly the row's old amounts, so the aggregate is unchanged.
-- V106.1's append-only guard refuses lowering credit_balance or debit_balance; it now lets that one
-- UPDATE through, and only when the balance has no inflight amount and every amount goes to 0.
CREATE OR REPLACE FUNCTION ledger.balances_guard_append_only() RETURNS trigger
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
  IF OLD.shard_count IS NULL AND NEW.shard_count IS NOT NULL THEN
    -- D-115.1: the conversion moves the row's amounts into the new shards.
    IF OLD.inflight_credit_balance <> 0 OR OLD.inflight_debit_balance <> 0 THEN
      RAISE EXCEPTION 'balance % has inflight funds and cannot be made hot', OLD.balance_id
        USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_convert_inflight';
    END IF;
    IF NEW.credit_balance <> 0 OR NEW.debit_balance <> 0 OR NEW.balance <> 0
       OR NEW.inflight_credit_balance <> 0 OR NEW.inflight_debit_balance <> 0
       OR NEW.inflight_balance <> 0 THEN
      RAISE EXCEPTION 'converting balance % to hot must move every amount into its shards',
        OLD.balance_id
        USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_convert_amounts';
    END IF;
    RETURN NEW;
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

-- The shards of a converted balance receive the row's old amounts: the available amount
-- (balance) is spread evenly, the remainder one minor unit at a time on the lowest shards, and
-- shard 0 also carries the old debit total (credit = debit + its share), so the shards' credit and
-- debit totals equal the row's old ones. An overdrawn row (balance <= 0) goes to shard 0 whole.
-- Shards are inserted, not updated, so the floor trigger does not fire: nothing is debited.
CREATE OR REPLACE FUNCTION ledger.balances_create_shards() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  share NUMERIC := 0;
  rest NUMERIC := 0;
BEGIN
  IF NEW.shard_count IS NULL THEN
    RETURN NULL;
  END IF;
  IF TG_OP = 'INSERT' THEN
    INSERT INTO ledger.balance_shards (tenant_id, balance_id, shard_no)
    SELECT NEW.tenant_id, NEW.balance_id, s FROM generate_series(0, NEW.shard_count - 1) s;
  ELSIF OLD.shard_count IS NULL THEN
    IF OLD.balance > 0 THEN
      share := div(OLD.balance, NEW.shard_count);
      rest := mod(OLD.balance, NEW.shard_count);
      INSERT INTO ledger.balance_shards
        (tenant_id, balance_id, shard_no, credit_balance, debit_balance, balance)
      SELECT NEW.tenant_id, NEW.balance_id, s,
             CASE WHEN s = 0 THEN OLD.debit_balance ELSE 0 END
               + share + CASE WHEN s < rest THEN 1 ELSE 0 END,
             CASE WHEN s = 0 THEN OLD.debit_balance ELSE 0 END,
             share + CASE WHEN s < rest THEN 1 ELSE 0 END
      FROM generate_series(0, NEW.shard_count - 1) s;
    ELSE
      INSERT INTO ledger.balance_shards
        (tenant_id, balance_id, shard_no, credit_balance, debit_balance, balance)
      SELECT NEW.tenant_id, NEW.balance_id, s,
             CASE WHEN s = 0 THEN OLD.credit_balance ELSE 0 END,
             CASE WHEN s = 0 THEN OLD.debit_balance ELSE 0 END,
             CASE WHEN s = 0 THEN OLD.balance ELSE 0 END
      FROM generate_series(0, NEW.shard_count - 1) s;
    END IF;
  END IF;
  RETURN NULL;
END
$$;

-- (2) Rebalance transfers. The rebalancer moves funds between the shards of one hot balance with
-- a transaction whose source and destination are that balance (D-115.2), so it is recorded,
-- journalled and hash-chained like any posting while the aggregate stays the same. TXN-2's
-- src_ne_dst admits exactly those rows: reference internal.rebalance.<...>. The API still refuses a
-- transaction with the same source and destination before it reaches the database.
ALTER TABLE ledger.transactions DROP CONSTRAINT src_ne_dst;
ALTER TABLE ledger.transactions ADD CONSTRAINT src_ne_dst
  CHECK (source IS DISTINCT FROM destination OR reference LIKE 'internal.rebalance.%');

-- The rebalancer's scan: the hot balances of the bound tenant.
CREATE INDEX balances_hot_idx ON ledger.balances (tenant_id, balance_id)
  WHERE shard_count IS NOT NULL;
