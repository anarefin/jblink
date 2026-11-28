package com.jblink.ledger.service.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** IF-11, 04 §5: the timers a hold gets, their task ids, and when they are due. */
class InflightTimerTest {

  static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
  static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @Test
  void anExpiryDateGivesAnAutoVoidUnderTheExpiryTaskId() {
    Instant expiry = NOW.plus(Duration.ofHours(1));

    var timers = InflightTimer.of("tnt_a", "txn_1", expiry, null);

    assertThat(timers)
        .singleElement()
        .satisfies(t -> {
          assertThat(t.action()).isEqualTo(InflightAction.VOID);
          assertThat(t.taskId()).isEqualTo("txn_1:expiry");
          assertThat(t.dueAt()).isEqualTo(expiry);
          assertThat(t.tenantId()).isEqualTo("tnt_a");
        });
  }

  @Test
  void aCommitDateGivesAnAutoCommitUnderTheTransactionId() {
    Instant commit = NOW.plus(Duration.ofMinutes(5));

    var timers = InflightTimer.of("tnt_a", "txn_1", null, commit);

    assertThat(timers)
        .singleElement()
        .satisfies(t -> {
          assertThat(t.action()).isEqualTo(InflightAction.COMMIT);
          assertThat(t.taskId()).isEqualTo("txn_1");
        });
  }

  @Test
  void bothDatesGiveBothTimersAndNoDateGivesNone() {
    assertThat(InflightTimer.of("t", "txn_1", NOW, NOW.plusSeconds(1)))
        .extracting(InflightTimer::taskId)
        .containsExactly("txn_1:expiry", "txn_1");
    assertThat(InflightTimer.of("t", "txn_1", null, null)).isEmpty();
  }

  @Test
  void theDelayIsMeasuredOnTheInjectedClockAndNeverNegative() {
    InflightTimer future =
        new InflightTimer("t", "txn_1", InflightAction.VOID, NOW.plus(Duration.ofSeconds(90)));
    InflightTimer past =
        new InflightTimer("t", "txn_1", InflightAction.VOID, NOW.minus(Duration.ofHours(2)));

    assertThat(future.delay(CLOCK)).isEqualTo(Duration.ofSeconds(90));
    assertThat(future.isDue(CLOCK)).isFalse();
    assertThat(past.delay(CLOCK)).isEqualTo(Duration.ZERO);
    assertThat(past.isDue(CLOCK)).isTrue();
    assertThat(new InflightTimer("t", "txn_1", InflightAction.VOID, NOW).isDue(CLOCK)).isTrue();
  }

  @Test
  void theChildReferenceIsDeterministicPerLegAndAction() {
    InflightTimer expiry = new InflightTimer("t", "txn_1", InflightAction.VOID, NOW);
    InflightTimer commit = new InflightTimer("t", "txn_1", InflightAction.COMMIT, NOW);

    assertThat(expiry.childReference("txn_1")).isEqualTo("txn_1_void_timer");
    assertThat(commit.childReference("txn_1")).isEqualTo("txn_1_commit_timer");
  }

  @Test
  void fieldsRoundTripAndAreStableForTheSameTimer() {
    InflightTimer timer = new InflightTimer("tnt_a", "txn_1", InflightAction.VOID, NOW);

    assertThat(InflightTimer.fromFields(timer.toFields())).isEqualTo(timer);
    assertThat(timer.toFields()).isEqualTo(InflightTimer.fromFields(timer.toFields()).toFields());
    assertThat(timer.toFields())
        .containsEntry("tenant_id", "tnt_a")
        .containsEntry("task_id", "txn_1:expiry");
  }

  @Test
  void malformedFieldsAreRefused() {
    Map<String, String> fields =
        new HashMap<>(new InflightTimer("t", "txn_1", InflightAction.VOID, NOW).toFields());
    fields.put("action", "refund");
    assertThatThrownBy(() -> InflightTimer.fromFields(fields))
        .isInstanceOf(IllegalArgumentException.class);
    fields.remove("tenant_id");
    assertThatThrownBy(() -> InflightTimer.fromFields(fields))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
