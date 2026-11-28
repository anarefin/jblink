package com.jblink.ledger.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** D-3: codes come from the exception type, never from its message (06 §2). */
class LedgerExceptionTest {

  @Test
  void theHierarchyIsSealed() {
    assertThat(LedgerException.class.isSealed()).isTrue();
    assertThat(LedgerException.class.getPermittedSubclasses())
        .contains(
            ValidationException.class,
            UnauthorizedException.class,
            ForbiddenException.class,
            NotFoundException.class,
            ConflictException.class,
            PayloadTooLargeException.class,
            ResourceLockedException.class,
            RateLimitedException.class,
            InternalErrorException.class,
            ServiceUnavailableException.class);
  }

  @Test
  void theCodeComesFromTheExceptionNotItsMessage() {
    LedgerException e = new NotFoundException(ErrorCode.TXN_NOT_FOUND, "insufficient funds");

    assertThat(e.code()).isEqualTo(ErrorCode.TXN_NOT_FOUND);
    assertThat(e.getMessage()).isEqualTo("insufficient funds");
    assertThat(e.details()).isNull();
  }

  @Test
  void eachFamilyHasAGenericDefaultCode() {
    assertThat(new ValidationException("x").code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR);
    assertThat(new NotFoundException("x").code()).isEqualTo(ErrorCode.GEN_NOT_FOUND);
    assertThat(new ConflictException("x").code()).isEqualTo(ErrorCode.GEN_CONFLICT);
    assertThat(new ResourceLockedException("x").code()).isEqualTo(ErrorCode.GEN_RESOURCE_LOCKED);
    assertThat(new PayloadTooLargeException("x").code()).isEqualTo(ErrorCode.GEN_PAYLOAD_TOO_LARGE);
    assertThat(new RateLimitedException("x").code()).isEqualTo(ErrorCode.GEN_RATE_LIMITED);
    assertThat(new InternalErrorException("x").code()).isEqualTo(ErrorCode.GEN_INTERNAL);
  }

  @Test
  void aFamilyRefusesACodeWithAnotherStatus() {
    assertThatThrownBy(() -> new NotFoundException(ErrorCode.TXN_INSUFFICIENT_FUNDS, "x"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("TXN_INSUFFICIENT_FUNDS");
    assertThatThrownBy(() -> new ConflictException(ErrorCode.GEN_NOT_FOUND, "x"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void idempotencyMismatchIsAConflictCarryingTheStoredTransaction() {
    IdempotencyMismatchException e = new IdempotencyMismatchException("txn_1", "ref_1");

    assertThat(e).isInstanceOf(ConflictException.class);
    assertThat(e.code()).isEqualTo(ErrorCode.TXN_IDEMPOTENCY_MISMATCH);
    assertThat(e.details()).isEqualTo(Map.of("transaction_id", "txn_1", "reference", "ref_1"));
  }

  @Test
  void detailsAndCauseAreKept() {
    IllegalStateException cause = new IllegalStateException("boom");
    LedgerException e =
        new InternalErrorException(ErrorCode.RECON_START_FAILED, "failed", Map.of("k", 1), cause);

    assertThat(e.details()).isEqualTo(Map.of("k", 1));
    assertThat(e.getCause()).isSameAs(cause);
  }
}
