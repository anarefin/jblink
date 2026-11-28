package com.jblink.ledger.queue.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.service.SiblingFailurePolicy;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.domain.FundsCheck;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * A coalesced batch's failing sibling gets ticket 15's first-try outcome (04 §3.4, §3.5): rejected
 * in the batch when the policy rejects, otherwise left queued for its own task.
 */
class ClassifiedSiblingFailuresTest {

  private static ClassifiedSiblingFailures policy(boolean insufficientFundRetries) {
    TenantService tenants = mock(TenantService.class);
    when(tenants.get(anyString()))
        .thenThrow(new NotFoundException(ErrorCode.TENANT_NOT_FOUND, "x"));
    return new ClassifiedSiblingFailures(
        new FailureClassifier(5, false),
        new TenantQueueSettings(
            tenants, insufficientFundRetries, Duration.ofSeconds(30), Clock.systemUTC()));
  }

  @Test
  void insufficientFundsIsRejectedWithJblinksMessage() {
    SiblingFailurePolicy.Rejection rejection =
        policy(false)
            .onSiblingFailure(
                "t",
                new ValidationException(
                    ErrorCode.TXN_INSUFFICIENT_FUNDS, FundsCheck.INSUFFICIENT_FUNDS));

    assertThat(rejection).isNotNull();
    assertThat(rejection.reason()).isEqualTo("insufficient funds in source balance");
    assertThat(rejection.reasonTag()).isEqualTo(FailureClassifier.INSUFFICIENT_FUNDS);
  }

  @Test
  void withInsufficientFundRetriesTheSiblingIsLeftQueued() {
    assertThat(
            policy(true)
                .onSiblingFailure(
                    "t",
                    new ValidationException(
                        ErrorCode.TXN_INSUFFICIENT_FUNDS, FundsCheck.INSUFFICIENT_FUNDS)))
        .isNull();
  }

  @Test
  void aValidationFailureIsRejectedAndARetryableOneIsLeft() {
    assertThat(
            policy(false)
                .onSiblingFailure(
                    "t",
                    new ValidationException(ErrorCode.TXN_VALIDATION_ERROR, "currency mismatch")))
        .isNotNull()
        .extracting(SiblingFailurePolicy.Rejection::reasonTag)
        .isEqualTo(FailureClassifier.VALIDATION);
    assertThat(
            policy(false)
                .onSiblingFailure(
                    "t", new ConflictException(ErrorCode.GEN_CONFLICT, "stale", null)))
        .isNull();
    assertThat(policy(false).onSiblingFailure("t", new IllegalStateException("boom"))).isNull();
  }
}
