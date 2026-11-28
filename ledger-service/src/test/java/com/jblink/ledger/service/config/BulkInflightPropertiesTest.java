package com.jblink.ledger.service.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** IF-12, 04 §9: the bulk inflight pool is 4–16 workers and its guard never exceeds the pool. */
class BulkInflightPropertiesTest {

  @Test
  void workersAreFourToSixteenAndNeverMoreThanTheItems() {
    assertThatThrownBy(() -> new BulkInflightProperties(3, 16))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new BulkInflightProperties(17, 16))
        .isInstanceOf(IllegalArgumentException.class);
    BulkInflightProperties p = new BulkInflightProperties(8, 16);
    assertThat(p.workersFor(100)).isEqualTo(8);
    assertThat(p.workersFor(3)).isEqualTo(3);
    assertThat(p.workersFor(1)).isEqualTo(1);
  }

  @Test
  void theGuardIsCappedAtTheJdbcPool() {
    BulkInflightProperties p = new BulkInflightProperties(16, 32);
    assertThat(p.permits(50)).isEqualTo(32);
    assertThat(p.permits(10)).isEqualTo(10);
    assertThatThrownBy(() -> new BulkInflightProperties(8, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
