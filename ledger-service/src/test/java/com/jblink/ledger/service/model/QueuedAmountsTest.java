package com.jblink.ledger.service.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigInteger;
import org.junit.jupiter.api.Test;

/**
 * Parsing the queued sums as the database returns them. Ports Jblink {@code
 * database/transactions_test.go} {@code TestGetQueuedAmounts_InvalidAmount} (the success and empty
 * cases run against PostgreSQL in {@code QueuedDebitGuardIT}).
 */
class QueuedAmountsTest {

  @Test
  void sumsBeyondALongParseExactly() {
    QueuedAmounts amounts = QueuedAmounts.parse("1000", "123456789012345678901234567890");

    assertThat(amounts.queuedDebitBalance()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(amounts.queuedCreditBalance())
        .isEqualTo(new BigInteger("123456789012345678901234567890"));
  }

  // TestGetQueuedAmounts_InvalidAmount.
  @Test
  void anInvalidAmountIsAnError() {
    assertThatThrownBy(() -> QueuedAmounts.parse("invalid_amount", "0"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("failed to parse queued debit amount: invalid_amount");
    assertThatThrownBy(() -> QueuedAmounts.parse("0", "1.5"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("failed to parse queued credit amount: 1.5");
  }
}
