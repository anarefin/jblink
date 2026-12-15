package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.math.BigDecimal;
import java.math.BigInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Every branch of the 03 §6 funds and overdraft check (AM-8, 06 §4, ruling 6). Ports Jblink {@code
 * model/model_test.go TestCanProcessTransaction} and {@code model/precision_edge_test.go
 * TestCanProcessTransaction_OverdraftBoundary}.
 *
 * <p>Columns: balance, inflight debit, queued debit, amount (minor units), allow_overdraft,
 * overdraft_limit (major units), precision, expected outcome ({@code ok}, {@code funds}, {@code
 * limit}).
 */
class FundsCheckTest {

  static final String INSUFFICIENT = "insufficient funds in source balance";
  static final String OVER_LIMIT = "transaction exceeds overdraft limit";

  @ParameterizedTest(name = "{8}")
  @CsvSource({
    // TestCanProcessTransaction
    "500, 0, 0, 400, false, 0, 1, ok, sufficient funds",
    "500, 0, 0, 600, false, 0, 1, funds, insufficient funds and no overdraft",
    "200, 0, 0, 1000, true, 0, 1, ok, allow_overdraft with limit 0 is unlimited",
    "100, 0, 0, 200, true, 150, 1, ok, overdraft within limit",
    "100, 0, 0, 300, true, 150, 1, limit, overdraft beyond limit",
    // TestCanProcessTransaction_OverdraftBoundary
    "0, 0, 0, 1000, false, 10.0, 100, ok, exactly at the overdraft limit",
    "0, 0, 0, 1001, false, 10.0, 100, limit, one minor unit past the overdraft limit",
    "1000, 0, 0, 1001, false, 0, 100, funds, one minor unit short",
    "1000, 0, 0, 1000, false, 0, 100, ok, exactly sufficient funds",
    "1000, 600, 0, 500, false, 0, 100, funds, inflight debits reduce the available balance",
    "1000, 600, 0, 400, false, 0, 100, ok, inflight debits leave exactly enough",
    "1000, 0, 800, 300, false, 0, 100, funds, queued debits reduce the available balance",
    "1000, 0, 800, 200, false, 0, 100, ok, queued debits leave exactly enough",
    // D-14 (ticket 16): the queued-debit term with inflight debits and the overdraft rules.
    "1000, 300, 500, 200, false, 0, 100, ok, inflight and queued debits leave exactly enough",
    "1000, 300, 500, 201, false, 0, 100, funds, inflight and queued debits leave too little",
    "1000, 0, 1000, 500, false, 5, 100, ok, queued debits claim all, the limit covers the rest",
    "1000, 0, 1000, 501, false, 5, 100, limit, the limit counts from after the queued debits",
    "1000, 0, 1200, 1, true, 0, 100, ok, an unlimited overdraft passes whatever is queued",
    "0, 0, 300, 100, true, 5, 100, ok, queued debits may push into the overdraft limit",
    "0, 0, 300, 201, true, 5, 100, limit, queued debits and the debit past the limit",
    "0, 0, 0, 1125899906842624, true, 0, 100, ok, unconditional overdraft bypasses every check",
    "0, 0, 0, 29, false, 0.29, 100, ok, a float-hostile overdraft limit does not truncate",
    // The limit applies even when allow_overdraft is false; a negative balance counts.
    "-50, 0, 0, 50, false, 1, 100, ok, a negative balance may go down to minus the limit",
    "-50, 0, 0, 51, false, 1, 100, limit, a negative balance past minus the limit",
    "-50, 0, 0, 1, false, 0, 100, funds, a negative balance with no overdraft",
    "100, 0, 0, 101, true, 0.004, 100, limit, a positive limit that rounds to zero minor units still applies",
  })
  void theFundsCheckFollows03Section6(
      long balance,
      long inflightDebit,
      long queuedDebit,
      long amount,
      boolean allowOverdraft,
      String overdraftLimit,
      long precision,
      String expected,
      String scenario) {
    Runnable check =
        () ->
            FundsCheck.check(
                BigInteger.valueOf(balance),
                BigInteger.valueOf(inflightDebit),
                BigInteger.valueOf(queuedDebit),
                BigInteger.valueOf(amount),
                allowOverdraft,
                new BigDecimal(overdraftLimit),
                precision);
    @Nullable String message =
        switch (expected) {
          case "funds" -> INSUFFICIENT;
          case "limit" -> OVER_LIMIT;
          default -> null;
        };
    if (message == null) {
      assertThatCode(check::run).as(scenario).doesNotThrowAnyException();
    } else {
      assertThatThrownBy(check::run)
          .as(scenario)
          .isInstanceOfSatisfying(
              ValidationException.class,
              e -> {
                org.assertj.core.api.Assertions.assertThat(e.code())
                    .isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
                org.assertj.core.api.Assertions.assertThat(e.getMessage()).isEqualTo(message);
              });
    }
  }

  // D-107: the floor declared to Postgres matches the rule check() applies.
  @ParameterizedTest
  @CsvSource({
    "false, 0, 100, 0",
    "true, 0, 100, NONE",
    "true, 5, 100, -500",
    "false, 5, 100, -500",
    "false, 1.5, 1000, -1500"
  })
  void theDeclaredFloorFollowsTheOverdraftRule(
      boolean allowOverdraft, String limit, long precision, String expected) {
    BigInteger floor = FundsCheck.floor(allowOverdraft, new BigDecimal(limit), precision);
    if ("NONE".equals(expected)) {
      org.assertj.core.api.Assertions.assertThat(floor).isNull();
    } else {
      org.assertj.core.api.Assertions.assertThat(floor).isEqualTo(new BigInteger(expected));
    }
  }
}
