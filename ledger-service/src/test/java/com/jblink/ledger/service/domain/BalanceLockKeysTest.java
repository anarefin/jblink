package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 04 §2: keys are tenant-scoped, deduplicated and sorted lexicographically. */
class BalanceLockKeysTest {

  @Test
  void keysAreDeduplicatedAndSortedSoCrossingPairsLockInTheSameOrder() {
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_b", "bln_a")))
        .containsExactly("ledger:lock:tnt_1:bln_a", "ledger:lock:tnt_1:bln_b");
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_a", "bln_b")))
        .containsExactly("ledger:lock:tnt_1:bln_a", "ledger:lock:tnt_1:bln_b");
    assertThat(BalanceLockKeys.of("tnt_1", List.of("bln_a", "bln_a")))
        .containsExactly("ledger:lock:tnt_1:bln_a");
  }
}
