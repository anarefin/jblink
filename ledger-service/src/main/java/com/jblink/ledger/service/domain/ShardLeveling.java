package com.jblink.ledger.service.domain;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * How the shard rebalancer levels a hot balance (jledger 15, Q12, D-115.2). The input is each
 * shard's available amount ({@code balance - inflight_debit_balance}); the plan moves funds so that
 * every shard holds the mean, the remainder one minor unit at a time on the lowest-numbered shards.
 * A donor shard is debited, a receiving shard credited, so the plan is zero-sum and the aggregate
 * available is unchanged. A donor only ever goes down to its target, which is never negative, so a
 * plan never takes a shard below zero (ticket 07's floor holds without an overdraft).
 *
 * <p>An aggregate at or below zero is not levelled: there is nothing to spread.
 */
public final class ShardLeveling {

  /** Decimal places of {@link #skew}. */
  public static final int SKEW_SCALE = 4;

  private ShardLeveling() {}

  /**
   * The moves for one hot balance.
   *
   * @param skew the shards' spread before the moves (see {@link ShardLeveling#skew})
   * @param credits the amount credited to each receiving shard, by shard number
   * @param debits the amount debited from each donor shard, by shard number
   * @param moved the total moved: the sum of {@code credits}, which equals the sum of {@code
   *     debits}
   */
  public record Plan(
      BigDecimal skew,
      Map<Integer, BigInteger> credits,
      Map<Integer, BigInteger> debits,
      BigInteger moved) {

    public Plan {
      credits = Map.copyOf(credits);
      debits = Map.copyOf(debits);
    }
  }

  /** The plan that levels {@code available} (index = shard number). */
  public static Plan plan(List<BigInteger> available) {
    BigDecimal skew = skew(available);
    BigInteger total = sum(available);
    int n = available.size();
    Map<Integer, BigInteger> credits = new TreeMap<>();
    Map<Integer, BigInteger> debits = new TreeMap<>();
    BigInteger moved = BigInteger.ZERO;
    if (total.signum() > 0) {
      BigInteger[] meanAndRest = total.divideAndRemainder(BigInteger.valueOf(n));
      for (int i = 0; i < n; i++) {
        BigInteger target =
            BigInteger.valueOf(i).compareTo(meanAndRest[1]) < 0
                ? meanAndRest[0].add(BigInteger.ONE)
                : meanAndRest[0];
        BigInteger change = target.subtract(available.get(i));
        if (change.signum() > 0) {
          credits.put(i, change);
          moved = moved.add(change);
        } else if (change.signum() < 0) {
          debits.put(i, change.negate());
        }
      }
    }
    return new Plan(skew, credits, debits, moved);
  }

  /**
   * The spread of {@code available}: {@code (max - min) / mean}, 0 when level or when the aggregate
   * is at or below zero (the {@code ledger.balance.shard.skew} gauge and the rebalance threshold).
   */
  public static BigDecimal skew(List<BigInteger> available) {
    BigInteger total = sum(available);
    if (available.isEmpty() || total.signum() <= 0) {
      return BigDecimal.ZERO.setScale(SKEW_SCALE);
    }
    BigInteger max = available.stream().reduce(BigInteger::max).orElseThrow();
    BigInteger min = available.stream().reduce(BigInteger::min).orElseThrow();
    return new BigDecimal(max.subtract(min).multiply(BigInteger.valueOf(available.size())))
        .divide(new BigDecimal(total), SKEW_SCALE, RoundingMode.HALF_UP);
  }

  private static BigInteger sum(List<BigInteger> values) {
    return values.stream().reduce(BigInteger.ZERO, BigInteger::add);
  }
}
