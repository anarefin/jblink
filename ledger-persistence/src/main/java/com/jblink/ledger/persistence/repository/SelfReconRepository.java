package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * Jledger 12 (D-112.1): every balance of the bound tenant (RLS) as stored, read from {@code
 * balances_aggregate} (a hot balance is its row plus its shards), next to the same amounts
 * recomputed from its transactions. Same rules as the test-support {@code InvariantChecker}: credit
 * and debit from APPLIED rows; inflight credit and debit from INFLIGHT rows minus their APPLIED
 * (commit) and VOID children; QUEUED, SCHEDULED and REJECTED rows move no money. Run it in one
 * REPEATABLE READ transaction so both sides come from the same snapshot.
 */
@Repository
public class SelfReconRepository {

  /** One balance: the stored amounts and the recomputed ones, all in minor units. */
  public record Row(
      String balanceId,
      BigInteger balance,
      BigInteger creditBalance,
      BigInteger debitBalance,
      BigInteger inflightBalance,
      BigInteger inflightCreditBalance,
      BigInteger inflightDebitBalance,
      BigInteger recomputedCredit,
      BigInteger recomputedDebit,
      BigInteger recomputedInflightCredit,
      BigInteger recomputedInflightDebit) {}

  static final String RECOMPUTE =
      """
      WITH moves AS (
        SELECT t.source, t.destination, t.precise_amount AS amount, t.status,
          (t.status IN ('APPLIED', 'VOID') AND t.parent_transaction IS NOT NULL AND EXISTS (
             SELECT 1 FROM ledger.transactions p
             WHERE p.transaction_id = t.parent_transaction AND p.status = 'INFLIGHT')) AS settles
        FROM ledger.transactions t
        WHERE t.source IS NOT NULL AND t.destination IS NOT NULL
          AND t.status IN ('APPLIED', 'INFLIGHT', 'VOID')
      ),
      sides AS (
        SELECT destination AS balance_id,
          CASE WHEN status = 'APPLIED' THEN amount ELSE 0 END AS credit,
          0 AS debit,
          CASE WHEN status = 'INFLIGHT' THEN amount WHEN settles THEN -amount ELSE 0 END
            AS inflight_credit,
          0 AS inflight_debit
        FROM moves
        UNION ALL
        SELECT source,
          0,
          CASE WHEN status = 'APPLIED' THEN amount ELSE 0 END,
          0,
          CASE WHEN status = 'INFLIGHT' THEN amount WHEN settles THEN -amount ELSE 0 END
        FROM moves
      ),
      recomputed AS (
        SELECT balance_id, sum(credit) AS credit, sum(debit) AS debit,
          sum(inflight_credit) AS inflight_credit, sum(inflight_debit) AS inflight_debit
        FROM sides GROUP BY balance_id
      )
      SELECT b.balance_id,
        CAST(b.balance AS text), CAST(b.credit_balance AS text), CAST(b.debit_balance AS text),
        CAST(b.inflight_balance AS text), CAST(b.inflight_credit_balance AS text),
        CAST(b.inflight_debit_balance AS text),
        CAST(COALESCE(r.credit, 0) AS text), CAST(COALESCE(r.debit, 0) AS text),
        CAST(COALESCE(r.inflight_credit, 0) AS text), CAST(COALESCE(r.inflight_debit, 0) AS text)
      FROM ledger.balances_aggregate b
      LEFT JOIN recomputed r ON r.balance_id = b.balance_id
      ORDER BY b.balance_id
      """;

  private final EntityManager entityManager;

  public SelfReconRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Every balance of the bound tenant, by {@code balance_id}. */
  public List<Row> recompute() {
    List<?> rows = entityManager.createNativeQuery(RECOMPUTE).getResultList();
    List<Row> out = new ArrayList<>(rows.size());
    for (Object o : rows) {
      Object[] r = (Object[]) o;
      out.add(
          new Row(
              (String) r[0],
              integer(r[1]),
              integer(r[2]),
              integer(r[3]),
              integer(r[4]),
              integer(r[5]),
              integer(r[6]),
              integer(r[7]),
              integer(r[8]),
              integer(r[9]),
              integer(r[10])));
    }
    return out;
  }

  /** The bound tenant's last scheduled fire that ran (V121.1), if any. */
  public Optional<Instant> lastFire() {
    List<?> rows =
        entityManager
            .createNativeQuery(
                "SELECT last_fire FROM ledger.self_recon_last_fire"
                    + " WHERE tenant_id = current_setting('app.tenant_id', true)")
            .getResultList();
    return rows.stream().findFirst().map(SelfReconRepository::instant);
  }

  /** Records {@code fire} as the bound tenant's last scheduled fire, unless a later one is. */
  public void recordFire(String tenantId, Instant fire) {
    entityManager
        .createNativeQuery(
            "INSERT INTO ledger.self_recon_last_fire (tenant_id, last_fire) VALUES (:tenant, :fire)"
                + " ON CONFLICT (tenant_id) DO UPDATE SET"
                + " last_fire = GREATEST(ledger.self_recon_last_fire.last_fire, EXCLUDED.last_fire),"
                + " updated_at = now()")
        .setParameter("tenant", tenantId)
        .setParameter("fire", Timestamp.from(fire))
        .executeUpdate();
  }

  private static Instant instant(Object value) {
    return switch (value) {
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("unexpected timestamp type " + value.getClass());
    };
  }

  /** Every amount column is {@code NUMERIC(78,0)}: whole minor units, read as text. */
  private static BigInteger integer(Object value) {
    return new BigInteger(value.toString());
  }
}
