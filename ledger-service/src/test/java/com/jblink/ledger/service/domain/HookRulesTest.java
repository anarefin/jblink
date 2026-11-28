package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.model.HookType;
import com.jblink.ledger.service.model.NewHook;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 05 §12, 02 §2.12 (ticket 27): what a hook definition must hold. Ports Jblink {@code
 * internal/hooks/validate_test.go TestValidateHook_RetryCountBounds}, except that a retry count
 * outside 0–10 is refused with {@code HOOK_INVALID} instead of being clamped (ticket 27).
 */
class HookRulesTest {

  static NewHook hook(String name, String url, String type, Integer retryCount) {
    return new NewHook(name, url, type, null, null, retryCount);
  }

  @Test
  void defaultsAreActiveThirtySecondsAndThreeRetries() {
    HookRules.Definition d =
        HookRules.validate(
            new NewHook("n", "https://h.example/x", "PRE_TRANSACTION", null, null, null));

    assertThat(d.type()).isEqualTo(HookType.PRE_TRANSACTION);
    assertThat(d.active()).isTrue();
    assertThat(d.timeoutSeconds()).isEqualTo(30);
    assertThat(d.retryCount()).isEqualTo(3);
  }

  @Test
  void givenValuesAreKept() {
    HookRules.Definition d =
        HookRules.validate(new NewHook("n", "http://h.example", "POST_TRANSACTION", false, 5, 0));

    assertThat(d.type()).isEqualTo(HookType.POST_TRANSACTION);
    assertThat(d.active()).isFalse();
    assertThat(d.timeoutSeconds()).isEqualTo(5);
    assertThat(d.retryCount()).isZero();
  }

  // Jblink validateHook: a non-positive timeout means the default.
  @Test
  void aNonPositiveTimeoutMeansTheDefault() {
    assertThat(
            HookRules.validate(new NewHook("n", "http://h", "PRE_TRANSACTION", null, 0, null))
                .timeoutSeconds())
        .isEqualTo(30);
  }

  // One tenant's slow hook must not hold the shared hook workers: the timeout is at most 60 s.
  @Test
  void theTimeoutIsAtMostSixtySeconds() {
    assertThat(
            HookRules.validate(new NewHook("n", "http://h", "PRE_TRANSACTION", null, 60, null))
                .timeoutSeconds())
        .isEqualTo(60);
    assertInvalid(new NewHook("n", "http://h", "PRE_TRANSACTION", null, 61, null), "timeout");
    assertThat(HookRules.effectiveTimeoutSeconds(120)).isEqualTo(60);
    assertThat(HookRules.effectiveTimeoutSeconds(0)).isEqualTo(1);
    assertThat(HookRules.effectiveTimeoutSeconds(7)).isEqualTo(7);
  }

  @Nested
  class RetryCountBounds {

    @Test
    void refusesAnExcessiveRetryCount() {
      assertInvalid(hook("n", "http://h", "PRE_TRANSACTION", 11), "retry_count");
    }

    @Test
    void refusesANegativeRetryCount() {
      assertInvalid(hook("n", "http://h", "PRE_TRANSACTION", -1), "retry_count");
    }

    @Test
    void leavesAnInRangeRetryCountUntouched() {
      assertThat(HookRules.validate(hook("n", "http://h", "PRE_TRANSACTION", 10)).retryCount())
          .isEqualTo(10);
    }
  }

  @Test
  void nameUrlAndTypeAreRequired() {
    assertInvalid(new NewHook(null, "http://h", "PRE_TRANSACTION", null, null, null), "name");
    assertInvalid(new NewHook(" ", "http://h", "PRE_TRANSACTION", null, null, null), "name");
    assertInvalid(new NewHook("n", null, "PRE_TRANSACTION", null, null, null), "url");
    assertInvalid(new NewHook("n", "http://h", null, null, null, null), "type");
  }

  @ParameterizedTest
  @ValueSource(strings = {"pre_transaction", "ON_COMMIT", ""})
  void theTypeIsPreOrPostTransaction(String type) {
    assertInvalid(new NewHook("n", "http://h", type, null, null, null), "type");
  }

  @ParameterizedTest
  @ValueSource(strings = {"not a url", "ftp://h.example/x", "/relative", "http://"})
  void theUrlIsAnAbsoluteHttpUrl(String url) {
    assertInvalid(new NewHook("n", url, "PRE_TRANSACTION", null, null, null), "url");
  }

  private static void assertInvalid(NewHook hook, String field) {
    assertThatThrownBy(() -> HookRules.validate(hook))
        .isInstanceOfSatisfying(
            ValidationException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.HOOK_INVALID))
        .hasMessageContaining(field);
  }
}
