package com.jblink.ledger.queue.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class QueueWorkerPropertiesTest {

  @Test
  void theInstanceIdIsTheConfiguredOneElseARandomWorkerName() {
    assertThat(worker("node-a").resolvedInstanceId()).isEqualTo("node-a");
    assertThat(worker(null).resolvedInstanceId()).matches("worker-[0-9a-f-]{36}");
    assertThat(worker(" ").resolvedInstanceId()).startsWith("worker-");
  }

  private static QueueProperties.Worker worker(@Nullable String instanceId) {
    Duration s = Duration.ofSeconds(1);
    return new QueueProperties.Worker(true, instanceId, "group", s, s, s, s, s);
  }
}
