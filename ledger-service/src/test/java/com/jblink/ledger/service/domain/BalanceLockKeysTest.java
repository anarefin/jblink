package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 04 §2, ruling 9: keys are tenant-scoped (ledger:{tenant}:lock:balance:{id}), deduplicated and
 * sorted lexicographically.
 */
class BalanceLockKeysTest {

  @Test
  void keysAreDeduplicatedAndSortedSoCrossingPairsLockInTheSameOrder() {
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_b", "bln_a")))
        .containsExactly("ledger:tnt_1:lock:balance:bln_a", "ledger:tnt_1:lock:balance:bln_b");
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_a", "bln_b")))
        .containsExactly("ledger:tnt_1:lock:balance:bln_a", "ledger:tnt_1:lock:balance:bln_b");
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_a", "bln_a")))
        .containsExactly("ledger:tnt_1:lock:balance:bln_a");
  }
}
