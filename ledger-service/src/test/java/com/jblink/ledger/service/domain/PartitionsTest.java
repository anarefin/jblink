package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** 04 §3.1: {@code p = (fnv1a32(source) mod N) + 1}, unsigned as in Go (Jblink queue.go:394). */
class PartitionsTest {

  @Test
  void fnv1a32MatchesTheReferenceVectors() {
    assertThat(Partitions.fnv1a32("")).isEqualTo(0x811c9dc5L);
    assertThat(Partitions.fnv1a32("a")).isEqualTo(0xe40c292cL);
  }

  @Test
  void thePartitionIsOneBasedAndUsesTheUnsignedHash() {
    assertThat(Partitions.of("a", 20)).isEqualTo(1);
    assertThat(Partitions.of("bln_a", 20)).isEqualTo(4);
    // Its hash is above Integer.MAX_VALUE: a signed modulo would give a negative partition.
    assertThat(Partitions.of("bln_0193f2c4-1111-7000-8000-000000000000", 20)).isEqualTo(16);
    assertThat(Partitions.of("anything", 1)).isEqualTo(1);
  }

  @Test
  void theStreamIsNamedByPartition() {
    assertThat(Partitions.stream(7)).isEqualTo("ledger:q:txn:7");
    assertThatThrownBy(() -> Partitions.of("a", 0)).isInstanceOf(IllegalArgumentException.class);
  }
}
