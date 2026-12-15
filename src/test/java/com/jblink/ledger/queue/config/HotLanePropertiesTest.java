package com.jblink.ledger.queue.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** {@code ledger.queue.hot-lane.*} (09 §1.1, ruling 8, D-6). */
class HotLanePropertiesTest {

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(HotLaneProperties.class)
  static class Bind {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(Bind.class);

  @Test
  void theLaneIsOffByDefaultWithJblinksSettings() {
    runner.run(context -> {
      HotLaneProperties p = context.getBean(HotLaneProperties.class);
      assertThat(p.enabled()).isFalse();
      assertThat(p.queueName()).isEqualTo("ledger:q:txn:hot");
      assertThat(p.concurrency()).isEqualTo(1);
      assertThat(p.pairTtl()).isEqualTo(Duration.ofMinutes(5));
      assertThat(p.stateTtl()).isEqualTo(Duration.ofMinutes(20));
      assertThat(p.lockContentionThreshold()).isEqualTo(3);
    });
  }

  // D-6: the TTL is the Duration given, not a number multiplied by a unit again.
  @Test
  void thePairTtlIsTheDurationAsConfigured() {
    runner
        .withPropertyValues(
            "ledger.queue.hot-lane.enabled=true", "ledger.queue.hot-lane.pair-ttl=90s")
        .run(context -> {
          HotLaneProperties p = context.getBean(HotLaneProperties.class);
          assertThat(p.enabled()).isTrue();
          assertThat(p.pairTtl()).isEqualTo(Duration.ofSeconds(90));
          assertThat(p.stateTtl()).isEqualTo(Duration.ofSeconds(360));
        });
  }

  @Test
  void aSecondConsumerOrABadThresholdFailsStartUp() {
    runner
        .withPropertyValues("ledger.queue.hot-lane.concurrency=2")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("ledger.queue.hot-lane.lock-contention-threshold=0")
        .run(context -> assertThat(context).hasFailed());
    runner
        .withPropertyValues("ledger.queue.hot-lane.pair-ttl=0s")
        .run(context -> assertThat(context).hasFailed());
  }
}
