-- Jledger review fix pass A: hot-balance guards and readability. Runs as ledger_owner.

-- (1) Shards are append-only like the balance row (V106.1 balances_guard_append_only): identity
-- (tenant_id, balance_id, shard_no) never changes, credit_balance and debit_balance only grow, and
-- a shard is never deleted. Postings add to one or more shards; the rebalancer's zero-sum transfer
-- debits one shard and credits another (both totals grow); a conversion (V115.1) inserts its shards,
-- so none of them is affected. Inflight totals may fall (a commit or void releases them).
CREATE FUNCTION ledger.balance_shards_guard_append_only() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'shard % of balance % cannot be deleted', OLD.shard_no, OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.balance_id IS DISTINCT FROM OLD.balance_id
     OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
     OR NEW.shard_no IS DISTINCT FROM OLD.shard_no THEN
    RAISE EXCEPTION 'shard % of balance % identity (tenant_id, balance_id, shard_no) cannot change',
      OLD.shard_no, OLD.balance_id
      USING ERRCODE = 'check_violation';
  END IF;
  -- A negative total is left to the shard_*_nonneg CHECKs (V114.1), which name the constraint.
  IF NEW.credit_balance < OLD.credit_balance AND NEW.credit_balance >= 0 THEN
    RAISE EXCEPTION 'shard % of balance % credit_balance cannot decrease (% to %)',
      OLD.shard_no, OLD.balance_id, OLD.credit_balance, NEW.credit_balance
      USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.debit_balance < OLD.debit_balance AND NEW.debit_balance >= 0 THEN
    RAISE EXCEPTION 'shard % of balance % debit_balance cannot decrease (% to %)',
      OLD.shard_no, OLD.balance_id, OLD.debit_balance, NEW.debit_balance
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER balance_shards_guard_append_only
  BEFORE UPDATE OR DELETE ON ledger.balance_shards
  FOR EACH ROW EXECUTE FUNCTION ledger.balance_shards_guard_append_only();
-- TRUNCATE skips row triggers, so refuse it per statement (V106.1's guard_append_only).
CREATE TRIGGER balance_shards_no_truncate
  BEFORE TRUNCATE ON ledger.balance_shards
  FOR EACH STATEMENT EXECUTE FUNCTION ledger.guard_append_only();
REVOKE DELETE, TRUNCATE ON ledger.balance_shards FROM ledger_app, ledger_admin;

-- (2) The floor a writing transaction declared for a balance in jblink.balance_floors (V107.1):
-- the declared minor-unit floor, 0 when the balance is not named, NULL when it is named with null
-- (no floor). Shared by the balance and shard floor triggers.
CREATE FUNCTION ledger.declared_floor(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE plpgsql STABLE AS $$
DECLARE
  floors JSONB := NULLIF(current_setting('jblink.balance_floors', true), '')::jsonb;
  declared JSONB;
BEGIN
  IF floors IS NULL OR NOT floors ? p_balance_id THEN
    RETURN 0;
  END IF;
  declared := floors -> p_balance_id;
  IF jsonb_typeof(declared) = 'null' THEN
    RETURN NULL;
  END IF;
  RETURN (declared #>> '{}')::numeric;
END
$$;

CREATE OR REPLACE FUNCTION ledger.balances_guard_floor() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  old_available NUMERIC := OLD.balance - OLD.inflight_debit_balance;
  new_available NUMERIC := NEW.balance - NEW.inflight_debit_balance;
  floor_amount NUMERIC;
BEGIN
  IF new_available >= 0 OR new_available >= old_available THEN
    RETURN NEW;
  END IF;
  floor_amount := ledger.declared_floor(NEW.balance_id);
  IF floor_amount IS NOT NULL AND new_available < floor_amount THEN
    -- Worded as Postgres words a CHECK failure, so drivers and Hibernate extract the name.
    RAISE EXCEPTION 'new row for relation "balances" violates check constraint "bal_available_floor"'
      USING ERRCODE = 'check_violation', CONSTRAINT = 'bal_available_floor',
        DETAIL = format('balance %s would go below its floor', NEW.balance_id);
  END IF;
  RETURN NEW;
END
$$;

CREATE OR REPLACE FUNCTION ledger.balance_shards_guard_floor() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  old_available NUMERIC := OLD.balance - OLD.inflight_debit_balance;
  new_available NUMERIC := NEW.balance - NEW.inflight_debit_balance;
  floor_amount NUMERIC;
  negative_part NUMERIC;
BEGIN
  IF new_available >= 0 OR new_available >= old_available THEN
    RETURN NEW;
  END IF;
  floor_amount := ledger.declared_floor(NEW.balance_id);
  IF floor_amount IS NULL THEN
    RETURN NEW;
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

-- (3) One named function per component instead of ledger.shard_sum(balance_id, <magic number>).
-- The JPA column transformers (BalanceEntity) prefix their own column name wherever it appears in
-- the expression, even inside another identifier or a string literal, so no name below contains a
-- column name ("balance", "credit_balance", "version", ...):
--   balance -> shards_net, credit_balance -> shards_credit, debit_balance -> shards_debit,
--   inflight_balance -> shards_inflight_net, inflight_credit_balance -> shards_inflight_credit,
--   inflight_debit_balance -> shards_inflight_debit, version -> shards_writes.
-- STABLE, so a read sees every shard in one snapshot. shards_writes adds (version - 1) per shard
-- (the writes each shard has taken), so the aggregate version still rises with every write.
CREATE FUNCTION ledger.shards_net(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_credit(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.credit_balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_debit(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.debit_balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_inflight_net(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.inflight_balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_inflight_credit(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.inflight_credit_balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_inflight_debit(p_balance_id TEXT) RETURNS NUMERIC
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.inflight_debit_balance), 0) FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
CREATE FUNCTION ledger.shards_writes(p_balance_id TEXT) RETURNS BIGINT
LANGUAGE sql STABLE AS $$
  SELECT COALESCE(sum(s.version - 1), 0)::bigint FROM ledger.balance_shards s
  WHERE s.balance_id = p_balance_id
$$;
GRANT EXECUTE ON FUNCTION
  ledger.shards_net(TEXT), ledger.shards_credit(TEXT),
  ledger.shards_debit(TEXT), ledger.shards_inflight_net(TEXT),
  ledger.shards_inflight_credit(TEXT), ledger.shards_inflight_debit(TEXT),
  ledger.shards_writes(TEXT)
  TO ledger_app;

CREATE OR REPLACE VIEW ledger.balances_aggregate WITH (security_invoker = true) AS
SELECT
  b.id, b.tenant_id, b.balance_id, b.ledger_id, b.indicator, b.currency,
  b.precision,
  CASE WHEN b.shard_count IS NULL THEN b.balance
       ELSE b.balance + ledger.shards_net(b.balance_id) END AS balance,
  CASE WHEN b.shard_count IS NULL THEN b.credit_balance
       ELSE b.credit_balance + ledger.shards_credit(b.balance_id) END
    AS credit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.debit_balance
       ELSE b.debit_balance + ledger.shards_debit(b.balance_id) END
    AS debit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_balance
       ELSE b.inflight_balance + ledger.shards_inflight_net(b.balance_id) END
    AS inflight_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_credit_balance
       ELSE b.inflight_credit_balance + ledger.shards_inflight_credit(b.balance_id)
  END AS inflight_credit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.inflight_debit_balance
       ELSE b.inflight_debit_balance + ledger.shards_inflight_debit(b.balance_id)
  END AS inflight_debit_balance,
  CASE WHEN b.shard_count IS NULL THEN b.version
       ELSE b.version + ledger.shards_writes(b.balance_id) END AS version,
  b.inflight_expires_at, b.created_at, b.meta_data, b.shard_count
FROM ledger.balances b;

DROP FUNCTION ledger.shard_sum(TEXT, INTEGER);
