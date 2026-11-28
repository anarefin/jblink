package com.jblink.ledger.queue.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** 04 §3.4: exponential backoff with jitter, base 1 s, max 5 min. */
class RetryBackoffTest {

  @Test
  void theWaitDoublesPerRetryUpToTheMaxWithJitterInTheUpperHalf() {
    RetryBackoff lowest = new RetryBackoff(Duration.ofSeconds(1), Duration.ofMinutes(5), b -> 0);
    RetryBackoff highest =
        new RetryBackoff(Duration.ofSeconds(1), Duration.ofMinutes(5), b -> b - 1);

    assertThat(lowest.delay(1)).isEqualTo(Duration.ofMillis(500));
    assertThat(highest.delay(1)).isEqualTo(Duration.ofSeconds(1));
    assertThat(highest.delay(2)).isEqualTo(Duration.ofSeconds(2));
    assertThat(highest.delay(5)).isEqualTo(Duration.ofSeconds(16));
    assertThat(highest.delay(9)).isEqualTo(Duration.ofSeconds(256));
    assertThat(highest.delay(10)).isEqualTo(Duration.ofMinutes(5));
    assertThat(highest.delay(1000)).isEqualTo(Duration.ofMinutes(5));
    assertThat(lowest.delay(1000)).isEqualTo(Duration.ofMillis(150_000));
  }
}
