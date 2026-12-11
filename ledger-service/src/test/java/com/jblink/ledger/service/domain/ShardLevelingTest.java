package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Jledger 15 (D-115.2): how the rebalancer levels the shards of a hot balance. */
class ShardLevelingTest {

  @Test
  void aLevelBalanceHasNoSkewAndNoMoves() {
    ShardLeveling.Plan plan = ShardLeveling.plan(avail(100, 100, 100, 100));
    assertThat(plan.skew()).isEqualByComparingTo("0");
    assertThat(plan.moved()).isZero();
    assertThat(plan.credits()).isEmpty();
    assertThat(plan.debits()).isEmpty();
  }

  @Test
  void allFundsOnOneShardAreSpreadEvenly() {
    ShardLeveling.Plan plan = ShardLeveling.plan(avail(400, 0, 0, 0));
    // (max - min) / mean = 400 / 100.
    assertThat(plan.skew()).isEqualByComparingTo("4");
    assertThat(plan.debits()).isEqualTo(Map.of(0, big(300)));
    assertThat(plan.credits()).isEqualTo(Map.of(1, big(100), 2, big(100), 3, big(100)));
    assertThat(plan.moved()).isEqualTo(big(300));
  }

  @Test
  void theRemainderGoesToTheLowestShards() {
    ShardLeveling.Plan plan = ShardLeveling.plan(avail(0, 0, 10));
    // 10 / 3 = 3 rest 1: targets 4, 3, 3.
    assertThat(plan.credits()).isEqualTo(Map.of(0, big(4), 1, big(3)));
    assertThat(plan.debits()).isEqualTo(Map.of(2, big(7)));
  }

  @Test
  void anOverdrawnShardIsRaisedFromTheOthers() {
    ShardLeveling.Plan plan = ShardLeveling.plan(avail(-50, 250));
    assertThat(plan.credits()).isEqualTo(Map.of(0, big(150)));
    assertThat(plan.debits()).isEqualTo(Map.of(1, big(150)));
  }

  @Test
  void anEmptyOrOverdrawnAggregateIsLeftAlone() {
    assertThat(ShardLeveling.plan(avail(0, 0, 0, 0)).moved()).isZero();
    assertThat(ShardLeveling.plan(avail(-100, 20, 0, 0)).moved()).isZero();
    assertThat(ShardLeveling.plan(avail(-100, 20, 0, 0)).skew()).isEqualByComparingTo("0");
  }

  // Property: for random shards, the plan is zero-sum, leaves every shard within one minor unit of
  // the others and never takes a shard below zero.
  @Test
  void plansAreZeroSumLevelAndNeverOverdrawAShard() {
    Random random = new Random(15);
    for (int run = 0; run < 500; run++) {
      int n = List.of(8, 16, 32, 64).get(random.nextInt(4));
      BigInteger[] shards = new BigInteger[n];
      for (int i = 0; i < n; i++) {
        shards[i] = BigInteger.valueOf(random.nextInt(10_000) - 500);
      }
      List<BigInteger> before = List.of(shards);
      ShardLeveling.Plan plan = ShardLeveling.plan(before);
      BigInteger total = before.stream().reduce(BigInteger.ZERO, BigInteger::add);
      if (total.signum() <= 0) {
        assertThat(plan.moved()).isZero();
        continue;
      }
      BigInteger credited =
          plan.credits().values().stream().reduce(BigInteger.ZERO, BigInteger::add);
      BigInteger debited = plan.debits().values().stream().reduce(BigInteger.ZERO, BigInteger::add);
      assertThat(credited).isEqualTo(debited).isEqualTo(plan.moved());
      BigInteger min = null;
      BigInteger max = null;
      for (int i = 0; i < n; i++) {
        BigInteger after =
            before
                .get(i)
                .add(plan.credits().getOrDefault(i, BigInteger.ZERO))
                .subtract(plan.debits().getOrDefault(i, BigInteger.ZERO));
        assertThat(after).isNotNegative();
        assertThat(plan.credits().containsKey(i) && plan.debits().containsKey(i)).isFalse();
        min = min == null ? after : min.min(after);
        max = max == null ? after : max.max(after);
      }
      assertThat(max.subtract(min)).isLessThanOrEqualTo(BigInteger.ONE);
    }
  }

  @Test
  void skewIsTheSpreadOverTheMean() {
    assertThat(ShardLeveling.skew(avail(150, 50))).isEqualByComparingTo(new BigDecimal("1"));
    assertThat(ShardLeveling.skew(avail(0, 0))).isEqualByComparingTo("0");
  }

  private static List<BigInteger> avail(long... values) {
    return java.util.Arrays.stream(values).mapToObj(BigInteger::valueOf).toList();
  }

  private static BigInteger big(long v) {
    return BigInteger.valueOf(v);
  }
}
