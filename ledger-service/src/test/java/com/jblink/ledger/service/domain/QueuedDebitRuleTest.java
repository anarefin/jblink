package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** When the funds check subtracts {@code queued_debit} (03 §6, D-14, TE-4). */
class QueuedDebitRuleTest {

  @ParameterizedTest(name = "{5}")
  @CsvSource({
    "true, false, false, 0, true, the sync path always subtracts queued debits",
    "true, true, false, 0, true, the sync path subtracts them with queued checks on too",
    "false, false, false, 0, false, the worker keeps Jblink's check by default",
    "false, true, false, 0, true, the worker subtracts them under enable-queued-checks",
    "true, false, true, 0, false, an unlimited overdraft skips the lookup",
    "false, true, true, 0, false, an unlimited overdraft skips the lookup on the worker too",
    "true, false, true, 10, true, a limited overdraft still subtracts queued debits",
    "true, false, false, 10, true, a limit without allow_overdraft still subtracts them",
  })
  void theQueuedDebitTermApplies(
      boolean sync,
      boolean queuedChecks,
      boolean allowOverdraft,
      String limit,
      boolean expected,
      String scenario) {
    assertThat(QueuedDebitRule.applies(sync, queuedChecks, allowOverdraft, new BigDecimal(limit)))
        .as(scenario)
        .isEqualTo(expected);
  }
}
