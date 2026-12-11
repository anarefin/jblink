package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 04 §2, ruling 9: keys are {@code ledger:lock:balance:{id}}, deduplicated and sorted
 * lexicographically.
 */
class BalanceLockKeysTest {

  @Test
  void keysAreDeduplicatedAndSortedSoCrossingPairsLockInTheSameOrder() {
    assertThat(BalanceLockKeys.of(List.of("bln_b", "bln_a")))
        .containsExactly("ledger:lock:balance:bln_a", "ledger:lock:balance:bln_b");
    assertThat(BalanceLockKeys.of(List.of("bln_a", "bln_b")))
        .containsExactly("ledger:lock:balance:bln_a", "ledger:lock:balance:bln_b");
    assertThat(BalanceLockKeys.of(List.of("bln_a", "bln_a")))
        .containsExactly("ledger:lock:balance:bln_a");
  }
}
