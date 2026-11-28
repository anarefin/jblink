package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Port of Jblink {@code TestSplitShadowCommit} ({@code lineage_test.go:1768}). */
class ShadowCommitSplitTest {

  private static ShadowCommitSplit.Shadow shadow(String type, String provider, String strategy) {
    return new ShadowCommitSplit.Shadow(type, provider, strategy);
  }

  private static List<BigInteger> ints(long... values) {
    return Arrays.stream(values).mapToObj(BigInteger::valueOf).toList();
  }

  @Test
  void fifoPartialCommitStaysWithinTheFirstLot() {
    var shadows = List.of(shadow("release", "a", "FIFO"), shadow("release", "b", "FIFO"));
    assertThat(ShadowCommitSplit.split(shadows, ints(15, 20), BigInteger.valueOf(5)))
        .isEqualTo(ints(5, 0));
  }

  @Test
  void fifoPartialCommitSpillsIntoTheNextLot() {
    var shadows = List.of(shadow("release", "a", "FIFO"), shadow("release", "b", "FIFO"));
    assertThat(ShadowCommitSplit.split(shadows, ints(15, 20), BigInteger.valueOf(25)))
        .isEqualTo(ints(15, 10));
  }

  @Test
  void committingTheFullAmountCommitsEveryShadowInFull() {
    var shadows = List.of(shadow("release", "a", "FIFO"), shadow("release", "b", "FIFO"));
    assertThat(ShadowCommitSplit.split(shadows, ints(15, 20), BigInteger.valueOf(35)))
        .isEqualTo(ints(15, 20));
  }

  @Test
  void receiveShadowFollowsItsProvidersRelease() {
    var shadows =
        List.of(
            shadow("release", "a", "FIFO"),
            shadow("receive", "a", ""),
            shadow("release", "b", "FIFO"),
            shadow("receive", "b", ""));
    assertThat(ShadowCommitSplit.split(shadows, ints(15, 15, 20, 20), BigInteger.valueOf(5)))
        .isEqualTo(ints(5, 5, 0, 0));
  }

  @Test
  void proportionalSplitRoundsWithoutLosingUnits() {
    var shadows =
        List.of(
            shadow("release", "a", "PROPORTIONAL"),
            shadow("release", "b", "PROPORTIONAL"),
            shadow("release", "c", "PROPORTIONAL"));
    assertThat(ShadowCommitSplit.split(shadows, ints(10, 10, 10), BigInteger.TEN))
        .isEqualTo(ints(4, 3, 3));
  }

  @Test
  void creditShadowCommitsTheCommittedAmount() {
    var shadows = List.of(shadow("credit", "a", ""));
    assertThat(ShadowCommitSplit.split(shadows, ints(20), BigInteger.valueOf(5)))
        .isEqualTo(ints(5));
  }

  @Test
  void aShareNeverExceedsWhatTheShadowStillHolds() {
    var shadows = List.of(shadow("credit", "a", ""));
    assertThat(ShadowCommitSplit.split(shadows, ints(3), BigInteger.valueOf(5))).isEqualTo(ints(3));
  }
}
