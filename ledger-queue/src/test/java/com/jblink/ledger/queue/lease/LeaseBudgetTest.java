package com.jblink.ledger.queue.lease;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 04 §4: an instance holds at most {@code ceil(N / instances) + 1} leases. */
class LeaseBudgetTest {

  @ParameterizedTest(name = "N={0}, instances={1} -> {2}")
  @CsvSource({
    "20, 1, 20", // alone: every partition (capped at N)
    "20, 2, 11",
    "20, 3, 8",
    "20, 7, 4",
    "20, 40, 2",
    "1, 3, 1",
    "20, 0, 20" // the registry not yet seeing this instance counts as one
  })
  void theBudgetIsTheFairShareRoundedUpPlusOne(int partitions, int instances, int expected) {
    assertThat(LeaseBudget.max(partitions, instances)).isEqualTo(expected);
  }
}
