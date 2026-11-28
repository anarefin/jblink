package com.jblink.ledger.queue.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * A hook call never outlives the stream's visibility timeout (ticket 27): otherwise {@code
 * XAUTOCLAIM} would hand the entry to another consumer while the first call is still in flight.
 */
class HookWorkerTimeoutTest {

  @Test
  void theHooksTimeoutIsKeptWhenWellBelowTheVisibilityTimeout() {
    assertThat(HookWorker.callTimeout(30, Duration.ofMinutes(5))).isEqualTo(Duration.ofSeconds(30));
  }

  @Test
  void itIsCappedAtSixtySeconds() {
    assertThat(HookWorker.callTimeout(600, Duration.ofMinutes(5)))
        .isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  void itStaysBelowTheVisibilityTimeoutInWholeSeconds() {
    assertThat(HookWorker.callTimeout(30, Duration.ofSeconds(20)))
        .isEqualTo(Duration.ofSeconds(18))
        .isLessThan(Duration.ofSeconds(20));
    assertThat(HookWorker.callTimeout(60, Duration.ofSeconds(60)))
        .isLessThan(Duration.ofSeconds(60));
  }

  @Test
  void itIsAtLeastOneSecond() {
    assertThat(HookWorker.callTimeout(0, Duration.ofMillis(500))).isEqualTo(Duration.ofSeconds(1));
  }
}
