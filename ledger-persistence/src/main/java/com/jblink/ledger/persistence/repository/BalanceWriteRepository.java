package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only writer of balance amounts (A-8, BAL-4; Jblink {@code database/balance.go:876}): a
 * native, version-checked {@code UPDATE} under RLS. {@code currency}, {@code indicator} and the
 * other key columns are never in the SET clause, so the row lock stays {@code FOR NO KEY UPDATE}
 * and does not conflict with the {@code FOR KEY SHARE} taken by transaction inserts. The derived
 * {@code balance} and {@code inflight_balance} are computed in the statement, and the CHECK
 * constraints enforce BAL-1..3. The {@code balances_guard_floor} trigger (V107.1, D-107) refuses
 * an update that lowers a balance's available amount below its floor, which is 0 unless {@link
 * #declareFloors} said otherwise in this database transaction.
 *
 * <p>Version-check audit (jledger 07): {@link #updateAmounts} and {@link
 * CoalescingRepository#updateBalances} both carry {@code WHERE version = ?}, and every caller
 * (TransactionWriter, InflightActionWriter, QueuedBatchWriter) turns a short row count into a
 * retryable {@code GEN_CONFLICT}. {@link #updateIdentity} touches no amount and is not versioned.
 */
@Repository
public class BalanceWriteRepository {

  static final String UPDATE_AMOUNTS =
      """
      UPDATE ledger.balances SET
        credit_balance = :credit,
        debit_balance = :debit,
        balance = CAST(:credit AS numeric) - CAST(:debit AS numeric),
        inflight_credit_balance = :inflightCredit,
        inflight_debit_balance = :inflightDebit,
        inflight_balance = CAST(:inflightCredit AS numeric) - CAST(:inflightDebit AS numeric),
        precision = COALESCE(CAST(:precision AS bigint), precision),
        version = version + 1
      WHERE balance_id = :balanceId AND version = :version
      """;

  static final String UPDATE_IDENTITY =
      "UPDATE ledger.balances SET identity_id = :identityId WHERE balance_id = :balanceId";

  /** The transaction-local setting read by the {@code balances_guard_floor} trigger. */
  public static final String FLOORS_SETTING = "jblink.balance_floors";

  static final String DECLARE_FLOORS =
      "SELECT set_config('" + FLOORS_SETTING + "', :floors, true)";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final EntityManager entityManager;

  public BalanceWriteRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /**
   * Declares, for the rest of this database transaction, how far each named balance's available
   * amount ({@code balance - inflight_debit_balance}) may fall: a floor in minor units (e.g. {@code
   * -500}), or {@code null} for no floor. Balances not named keep floor 0. Replaces any earlier
   * declaration in the transaction, so a caller declares the floors of every balance it debits
   * just before writing them.
   */
  public void declareFloors(Map<String, @Nullable BigInteger> floors) {
    Map<String, @Nullable String> json = new LinkedHashMap<>();
    floors.forEach((id, floor) -> json.put(id, floor == null ? null : floor.toString()));
    entityManager
        .createNativeQuery(DECLARE_FLOORS)
        .setParameter("floors", JSON.writeValueAsString(json))
        .getSingleResult();
  }

  /**
   * Writes the four component sums and, when given, fixes a not-yet-set precision (D-15).
   *
   * @return the rows changed: 1, or 0 when {@code expectedVersion} is stale (or the balance is not
   *     the tenant's)
   */
  public int updateAmounts(
      String balanceId,
      long expectedVersion,
      BigInteger creditBalance,
      BigInteger debitBalance,
      BigInteger inflightCreditBalance,
      BigInteger inflightDebitBalance,
      @Nullable Long precision) {
    return entityManager
        .createNativeQuery(UPDATE_AMOUNTS)
        .setParameter("credit", new BigDecimal(creditBalance))
        .setParameter("debit", new BigDecimal(debitBalance))
        .setParameter("inflightCredit", new BigDecimal(inflightCreditBalance))
        .setParameter("inflightDebit", new BigDecimal(inflightDebitBalance))
        .setParameter("precision", precision)
        .setParameter("balanceId", balanceId)
        .setParameter("version", expectedVersion)
        .executeUpdate();
  }

  /**
   * Links the balance to {@code identityId} (Jblink {@code UpdateBalanceIdentity}); amounts and
   * version are untouched. The foreign key to {@code ledger.identity} and RLS still apply.
   *
   * @return 1, or 0 when the tenant has no such balance
   */
  public int updateIdentity(String balanceId, String identityId) {
    return entityManager
        .createNativeQuery(UPDATE_IDENTITY)
        .setParameter("identityId", identityId)
        .setParameter("balanceId", balanceId)
        .executeUpdate();
  }
}
