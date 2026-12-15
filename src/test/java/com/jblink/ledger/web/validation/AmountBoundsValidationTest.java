package com.jblink.ledger.web.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.dto.request.CreateBalanceRequest;
import com.jblink.ledger.web.dto.request.RecordTransactionRequest;
import com.jblink.ledger.web.mapper.TransactionMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.hibernate.validator.engine.HibernateConstraintViolation;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Fix 08 amount bounds: a short exponent ({@code 1e999999999}) is refused before anything expands
 * it into a billion-digit string or {@link BigInteger}, and in well under a second.
 */
class AmountBoundsValidationTest {

  private static final Duration QUICK = Duration.ofMillis(500);
  private static final String DIGITS_79 =
      "1234567890123456789012345678901234567890123456789012345678901234567890123456789";

  private static ValidatorFactory factory;
  private static Validator validator;

  @BeforeAll
  static void start() {
    factory = Validation.buildDefaultValidatorFactory();
    validator = factory.getValidator();
  }

  @AfterAll
  static void stop() {
    factory.close();
  }

  @ParameterizedTest(name = "amount {0}")
  @CsvSource({"1e999999999", "1e-999999999", "-1e999999999", "1e-101", "1e100"})
  void anAmountOutsideTheWindowIsInvalidQuickly(String amount) {
    assertRefused(
        request(new BigDecimal(amount), null, null, null), "amount", ErrorCode.TXN_INVALID_AMOUNT);
  }

  @ParameterizedTest(name = "precise_amount {0}")
  @CsvSource({"1e999999999", "1e-999999999", "-1e999999999", DIGITS_79, "1e78"})
  void aPreciseAmountOutsideTheWindowIsInvalidQuickly(String precise) {
    assertRefused(
        request(null, new BigDecimal(precise), null, null), "amount", ErrorCode.TXN_INVALID_AMOUNT);
  }

  @ParameterizedTest(name = "precision {0}")
  @CsvSource({"1e999999999", "1e-999999999", "-1e999999999"})
  void aPrecisionOutsideTheWindowIsInvalidQuickly(String precision) {
    assertRefused(
        request(BigDecimal.ONE, null, new BigDecimal(precision), null),
        "precision",
        ErrorCode.TXN_PRECISION_NOT_INTEGER);
  }

  @ParameterizedTest(name = "overdraft_limit {0}")
  @CsvSource({"1e999999999", "1e-999999999", "-1e999999999"})
  void anOverdraftLimitOutsideTheWindowIsInvalidQuickly(String limit) {
    assertRefused(
        request(BigDecimal.ONE, null, null, new BigDecimal(limit)),
        "overdraftLimit",
        ErrorCode.TXN_VALIDATION_ERROR);
  }

  // Jledger 14 (D-114): a hot shard count is judged after the same magnitude guard.
  @Test
  void aHotShardCountOutsideTheWindowOrTheAllowedSetIsInvalidQuickly() {
    for (String count : new String[] {"1e999999999", "1e-999999999", "7", "32.5", "-8"}) {
      CreateBalanceRequest balance =
          new CreateBalanceRequest(
              "ldg_1",
              "USD",
              null,
              null,
              null,
              null,
              null,
              null,
              new CreateBalanceRequest.Hot(new BigDecimal(count)));
      Set<ConstraintViolation<CreateBalanceRequest>> violations =
          assertTimeoutPreemptively(QUICK, () -> validator.validate(balance));
      assertThat(violations).extracting(v -> v.getPropertyPath().toString()).containsExactly("hot");
    }
    for (String count : new String[] {"8", "16.0", "32", "64"}) {
      assertThat(
              validator.validate(
                  new CreateBalanceRequest(
                      "ldg_1",
                      "USD",
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      new CreateBalanceRequest.Hot(new BigDecimal(count)))))
          .isEmpty();
    }
  }

  @Test
  void aBalancePrecisionOutsideTheWindowIsInvalidQuickly() {
    for (String precision : new String[] {"1e999999999", "1e-999999999", "-1e999999999"}) {
      CreateBalanceRequest balance =
          new CreateBalanceRequest(
              "ldg_1", "USD", null, new BigDecimal(precision), null, null, null, null, null);
      Set<ConstraintViolation<CreateBalanceRequest>> violations =
          assertTimeoutPreemptively(QUICK, () -> validator.validate(balance));
      assertThat(violations)
          .extracting(v -> v.getPropertyPath().toString())
          .containsExactly("precision");
    }
  }

  @ParameterizedTest(name = "amount {0} precision {1}")
  @CsvSource({
    "100.25, 100",
    "0.000001, 1000000",
    "123456789012345, 1",
    "1e-100, 0",
    "1e14, 9223372036854775807"
  })
  void normalAmountsStillPass(String amount, String precision) {
    RecordTransactionRequest ok =
        request(new BigDecimal(amount), null, new BigDecimal(precision), new BigDecimal("1e20"));
    assertThat(validator.validate(ok)).isEmpty();
    assertThat(TransactionMapper.toModel(ok).amount()).isEqualByComparingTo(amount);
  }

  @Test
  void aLargePreciseAmountStillPassesAndMapsExactly() {
    String max = "9".repeat(78);
    RecordTransactionRequest ok = request(null, new BigDecimal(max), null, null);
    assertThat(validator.validate(ok)).isEmpty();
    assertThat(TransactionMapper.toModel(ok).preciseAmount()).isEqualTo(new BigInteger(max));
    RecordTransactionRequest exponent = request(null, new BigDecimal("1e77"), null, null);
    assertThat(validator.validate(exponent)).isEmpty();
    assertThat(TransactionMapper.toModel(exponent).preciseAmount())
        .isEqualTo(BigInteger.TEN.pow(77));
  }

  private void assertRefused(RecordTransactionRequest request, String field, ErrorCode code) {
    Set<ConstraintViolation<RecordTransactionRequest>> violations =
        assertTimeoutPreemptively(QUICK, () -> validator.validate(request));
    assertThat(violations).extracting(v -> v.getPropertyPath().toString()).contains(field);
    assertThat(payload(violations.iterator().next())).isEqualTo(code);
  }

  private static @Nullable ErrorCode payload(ConstraintViolation<?> violation) {
    HibernateConstraintViolation<?> hibernate =
        violation.unwrap(HibernateConstraintViolation.class);
    return hibernate.getDynamicPayload(ErrorCode.class);
  }

  private static RecordTransactionRequest request(
      @Nullable BigDecimal amount,
      @Nullable BigDecimal precise,
      @Nullable BigDecimal precision,
      @Nullable BigDecimal overdraftLimit) {
    return new RecordTransactionRequest(
        amount,
        precise,
        precision,
        "ref_1",
        "payout",
        "USD",
        "bln_a",
        "bln_b",
        null,
        overdraftLimit,
        null,
        true,
        null,
        null,
        null,
        null,
        null,
        Map.of(),
        null,
        null,
        null);
  }
}
