package com.jblink.ledger.service.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** IF-5: the caller's major-unit amount travels with a queued action, bounded on the way back. */
class InflightActionTaskTest {

  @Test
  void theAmountSurvivesTheStreamEntry() {
    InflightActionTask task =
        new InflightActionTask(
            "ten_1",
            "txn_1",
            InflightAction.COMMIT,
            null,
            new BigDecimal("1.5"),
            null,
            "act_1",
            Instant.parse("2026-01-01T00:00:00Z"));

    InflightActionTask read = InflightActionTask.fromFields(task.toFields());

    assertThat(read.amount()).isEqualByComparingTo("1.5");
    assertThat(read.preciseAmount()).isNull();
  }

  @Test
  void anOlderEntryWithoutAnAmountStillReadsAndAnUnboundedOneIsRefused() {
    InflightActionTask task =
        new InflightActionTask(
            "ten_1",
            "txn_1",
            InflightAction.COMMIT,
            null,
            null,
            null,
            "act_1",
            Instant.parse("2026-01-01T00:00:00Z"));
    Map<String, String> fields = new HashMap<>(task.toFields());
    assertThat(InflightActionTask.fromFields(fields).amount()).isNull();

    fields.put("amount", "1e999999999");
    assertThatThrownBy(() -> InflightActionTask.fromFields(fields))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
