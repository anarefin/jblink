package com.jblink.ledger.service.domain;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A balance's amounts in minor units and its {@code version} as of one committed write (08 §3):
 * what a {@code MONITOR_EVAL} outbox row carries, so its monitors are judged against the balance
 * that write produced rather than whatever it is by the time the event is delivered.
 */
public record BalanceSnapshot(
    String balanceId,
    long version,
    BigInteger balance,
    BigInteger creditBalance,
    BigInteger debitBalance,
    BigInteger inflightBalance,
    BigInteger inflightCreditBalance,
    BigInteger inflightDebitBalance) {

  /** The snapshot after a write that left {@code amounts} at {@code version}. */
  public static BalanceSnapshot of(String balanceId, long version, BalanceAmounts amounts) {
    return new BalanceSnapshot(
        balanceId,
        version,
        amounts.balance(),
        amounts.creditBalance(),
        amounts.debitBalance(),
        amounts.inflightBalance(),
        amounts.inflightCreditBalance(),
        amounts.inflightDebitBalance());
  }

  /** The snapshot's amounts as decimal strings (exact through any JSON round trip). */
  public Map<String, Object> toMap() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("balance_id", balanceId);
    m.put("version", version);
    m.put("balance", balance.toString());
    m.put("credit_balance", creditBalance.toString());
    m.put("debit_balance", debitBalance.toString());
    m.put("inflight_balance", inflightBalance.toString());
    m.put("inflight_credit_balance", inflightCreditBalance.toString());
    m.put("inflight_debit_balance", inflightDebitBalance.toString());
    return m;
  }

  /**
   * The inverse of {@link #toMap}.
   *
   * @throws IllegalArgumentException when a field is missing or not an integer
   */
  public static BalanceSnapshot fromMap(Map<String, ?> m) {
    return new BalanceSnapshot(
        text(m, "balance_id"),
        Long.parseLong(text(m, "version")),
        integer(m, "balance"),
        integer(m, "credit_balance"),
        integer(m, "debit_balance"),
        integer(m, "inflight_balance"),
        integer(m, "inflight_credit_balance"),
        integer(m, "inflight_debit_balance"));
  }

  /** The value of one of the six monitorable fields ({@link MonitorConditions#FIELDS}). */
  public BigInteger field(String field) {
    return switch (field) {
      case "balance" -> balance;
      case "credit_balance" -> creditBalance;
      case "debit_balance" -> debitBalance;
      case "inflight_balance" -> inflightBalance;
      case "inflight_credit_balance" -> inflightCreditBalance;
      case "inflight_debit_balance" -> inflightDebitBalance;
      default -> throw new IllegalArgumentException("not a balance field: " + field);
    };
  }

  private static String text(Map<String, ?> m, String key) {
    Object v = m.get(key);
    if (v == null) {
      throw new IllegalArgumentException("balance snapshot without " + key);
    }
    return v.toString();
  }

  private static BigInteger integer(Map<String, ?> m, String key) {
    try {
      return new BigInteger(text(m, key));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("balance snapshot " + key + " is not an integer", e);
    }
  }
}
