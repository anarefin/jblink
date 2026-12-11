package com.jblink.ledger.service.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * Jledger ticket 11 (Q13, D-111.1): the outbox carries internal work only. Every event a product
 * reads goes to {@code ledger_events}; a push type such as {@code WEBHOOK} or {@code HOOK} must not
 * come back. Adding an internal work type means adding it here on purpose.
 */
class OutboxEventTypeTest {

  @Test
  void theOutboxHoldsOnlyInternalWorkTypes() {
    assertThat(OutboxEventType.values())
        .extracting(Enum::name)
        .containsExactly("ENQUEUE", "MONITOR_EVAL", "INFLIGHT_TIMER");
  }

  @Test
  void noPushTypeIsDeclared() {
    assertThat(Arrays.stream(OutboxEventType.values()).map(Enum::name))
        .noneMatch(n -> n.contains("WEBHOOK") || n.contains("HOOK") || n.contains("NOTIF"));
  }
}
