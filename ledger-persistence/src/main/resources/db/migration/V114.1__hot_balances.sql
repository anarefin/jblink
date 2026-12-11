-- Jledger ticket 14 (Q12, spec Phase 4 items 1-3 and 7; D-114): hot balances. Runs as ledger_owner.
--
-- A hot balance spreads its amounts over shard_count rows of ledger.balance_shards, so concurrent
-- postings lock different rows instead of the one balance row. The balance row keeps its own
-- amounts (0 for a balance created hot) and every read adds the shards to them in one statement:
-- ledger.shard_sum is STABLE, so it runs in the calling statement's snapshot and a read is
-- consistent across shards. Callers never see shards.

-- (1) shard_count: NULL for an ordinary balance; one of 8, 16, 32, 64 for a hot one. Immutable
-- once set (a later NULL -> n conversion is ticket 15's).
ALTER TABLE ledger.balances ADD COLUMN shard_count INTEGER;
ALTER TABLE ledger.balances ADD CONSTRAINT bal_shard_count
  CHECK (shard_count IS NULL OR shard_count IN (8, 16, 32, 64));

CREATE FUNCTION ledger.balances_guard_shard_count() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.shard_count IS NOT NULL AND NEW.shard_count IS DISTINCT FROM OLD.shard_count THEN
    RAISE EXCEPTION 'balance shard_count is immutable once set (balance %)', OLD.balance_id
      USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_shard_count_immutable';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balances_guard_shard_count
  BEFORE UPDATE OF shard_count ON ledger.balances
  FOR EACH ROW EXECUTE FUNCTION ledger.balances_guard_shard_count();

-- (2) The shards. Same component columns and BAL-1..3 checks as ledger.balances.
CREATE TABLE ledger.balance_shards (
  tenant_id               TEXT NOT NULL REFERENCES ledger.tenants,
  balance_id              TEXT NOT NULL REFERENCES ledger.balances (balance_id),
  shard_no                INTEGER NOT NULL,
  balance                 NUMERIC(78,0) NOT NULL DEFAULT 0,
  credit_balance          NUMERIC(78,0) NOT NULL DEFAULT 0,
  debit_balance           NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_balance        NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_credit_balance NUMERIC(78,0) NOT NULL DEFAULT 0,
  inflight_debit_balance  NUMERIC(78,0) NOT NULL DEFAULT 0,
  version                 BIGINT NOT NULL DEFAULT 1,
  CONSTRAINT balance_shards_pkey PRIMARY KEY (balance_id, shard_no),
  CONSTRAINT shard_no_range CHECK (shard_no >= 0 AND shard_no < 64),
  CONSTRAINT shard_credit_nonneg CHECK (credit_balance >= 0),
  CONSTRAINT shard_debit_nonneg CHECK (debit_balance >= 0),
  CONSTRAINT shard_inflight_credit_nonneg CHECK (inflight_credit_balance >= 0),
  CONSTRAINT shard_inflight_debit_nonneg CHECK (inflight_debit_balance >= 0),
  CONSTRAINT shard_eq CHECK (balance = credit_balance - debit_balance),
  CONSTRAINT shard_if_eq CHECK (inflight_balance = inflight_credit_balance - inflight_debit_balance)
);
SELECT ledger.apply_tenant_rls('ledger.balance_shards');
GRANT SELECT, INSERT, UPDATE ON ledger.balance_shards TO ledger_app;

-- The shard rows are created with the balance (or when shard_count is first set).
CREATE FUNCTION ledger.balances_create_shards() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.shard_count IS NOT NULL
      AND (TG_OP = 'INSERT' OR OLD.shard_count IS NULL) THEN
    INSERT INTO ledger.balance_shards (tenant_id, balance_id, shard_no)
    SELECT NEW.tenant_id, NEW.balance_id, s FROM generate_series(0, NEW.shard_count - 1) s;
  END IF;
  RETURN NULL;
END
$$;
CREATE TRIGGER balances_create_shards
  AFTER INSERT OR UPDATE OF shard_count ON ledger.balances
  FOR EACH ROW EXECUTE FUNCTION ledger.balances_create_shards();

-- (3) The ticket 07 floor on the aggregate. A shard update that leaves the shard's available
-- (balance - inflight_debit_balance) below 0 and lower than before locks every shard of the
-- balance in shard order and requires the sum of the negative parts of the balance's availables
-- (row and shards) to stay at or above the floor declared in jblink.balance_floors (0 when not
-- named, none when null). A shard that stays at or above 0 cannot lower that sum, and the
-- aggregate is never below it, so the aggregate never passes the floor, even when concurrent
-- writers each hold a different shard.
CREATE FUNCTION ledger.balance_shards_guard_floor() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  old_available NUMERIC := OLD.balance - OLD.inflight_debit_balance;
  new_available NUMERIC := NEW.balance - NEW.inflight_debit_balance;
  floors JSONB;
  declared JSONB;
  floor_amount NUMERIC := 0;
  negative_part NUMERIC;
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
  PERFORM 1 FROM ledger.balance_shards
    WHERE balance_id = NEW.balance_id ORDER BY shard_no FOR UPDATE;
  SELECT COALESCE(sum(LEAST(s.balance - s.inflight_debit_balance, 0)), 0)
    INTO negative_part
    FROM ledger.balance_shards s WHERE s.balance_id = NEW.balance_id;
  negative_part := negative_part + COALESCE(
    (SELECT LEAST(b.balance - b.inflight_debit_balance, 0)
       FROM ledger.balances b WHERE b.balance_id = NEW.balance_id), 0);
  IF negative_part < floor_amount THEN
    RAISE EXCEPTION 'new row for relation "balance_shards" violates check constraint "bal_available_floor"'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_available_floor',
        DETAIL = format('balance %s would go below its floor', NEW.balance_id);
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balance_shards_guard_floor
  AFTER UPDATE ON ledger.balance_shards
  FOR EACH ROW EXECUTE FUNCTION ledger.balance_shards_guard_floor();

-- (4) Aggregate reads. shard_sum adds up one component over a balance's shards, named by number
-- (the JPA column transformers rewrite their own column name, even inside a string literal):
-- 1 balance, 2 credit_balance, 3 debit_balance, 4 inflight_balance, 5 inflight_credit_balance,
-- 6 inflight_debit_balance, 7 version, as each shard's writes (version - 1) so the aggregate
-- version still rises with every write.
CREATE FUNCTION ledger.shard_sum(p_balance_id TEXT, p_column INTEGER) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(CASE p_column
      WHEN 1 THEN s.balance
      WHEN 2 THEN s.credit_balance
      WHEN 3 THEN s.debit_balance
      WHEN 4 THEN s.inflight_balance
      WHEN 5 THEN s.inflight_credit_balance
      WHEN 6 THEN s.inflight_debit_balance
      WHEN 7 THEN s.version - 1
    END), 0)
  FROM ledger.balance_shards s WHERE s.balance_id = p_balance_id
$$;
GRANT EXECUTE ON FUNCTION ledger.shard_sum(TEXT, INTEGER) TO ledger_app;

-- The balance as callers see it: native reads select from this view; the JPA entity applies the
-- same expressions per column. security_invoker keeps RLS in force for the caller.
CREATE VIEW ledger.balances_aggregate WITH (security_invoker = true) AS
SELECT
  b.id, b.tenant_id, b.balance_id, b.ledger_id, b.identity_id, b.indicator, b.currency,
  b.precision,
  CASE WHEN b.shard_count IS NULL THEN b.balance
       ELSE b.balance + ledger.shard_sum(b.balance_id, 1) END AS balance,
  CASE WHEN b.shard_count IS NULL THEN b.credit_balance
       ELSE b.credit_balance + ledger.shard_sum(b.balance_id, 2) END
    AS credit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.debit_balance
       ELSE b.debit_balance + ledger.shard_sum(b.balance_id, 3) END
    AS debit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_balance
       ELSE b.inflight_balance + ledger.shard_sum(b.balance_id, 4) END
    AS inflight_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_credit_balance
       ELSE b.inflight_credit_balance + ledger.shard_sum(b.balance_id, 5)
  END AS inflight_credit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_debit_balance
       ELSE b.inflight_debit_balance + ledger.shard_sum(b.balance_id, 6)
  END AS inflight_debit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.version
       ELSE b.version + ledger.shard_sum(b.balance_id, 7)::bigint END AS version,
  b.track_fund_lineage, b.allocation_strategy, b.inflight_expires_at, b.created_at, b.meta_data,
  b.shard_count
FROM ledger.balances b;
GRANT SELECT ON ledger.balances_aggregate TO ledger_app;
