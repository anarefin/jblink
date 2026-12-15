package com.jblink.ledger.web.advice;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ForbiddenException;
import com.jblink.ledger.common.exception.IdempotencyMismatchException;
import com.jblink.ledger.common.exception.InternalErrorException;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.exception.PayloadTooLargeException;
import com.jblink.ledger.common.exception.RateLimitedException;
import com.jblink.ledger.common.exception.ResourceLockedException;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigInteger;
import java.util.Map;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** Test-only endpoints that fail in every way the advice has to map. */
@TestComponent
@RestController
public class ErrorProbeController {

  @ValidationEnvelope(code = ErrorCode.TXN_VALIDATION_ERROR, legacyErrorsKey = true)
  record TransactionProbe(@NotNull @Positive BigInteger preciseAmount, @NotBlank String currency) {}

  @ValidationEnvelope(code = ErrorCode.BAL_VALIDATION_ERROR)
  record EntityProbe(@NotBlank String label) {}

  record PlainProbe(@NotBlank String name) {}

  /** Throws the family whose status matches the code, as a service would. */
  @GetMapping("/events/probe/codes/{code}")
  String code(@PathVariable ErrorCode code) {
    String message = "probe " + code.name();
    LedgerException e =
        switch (code.status()) {
          case 400 -> new ValidationException(code, message);
          case 401 -> new UnauthorizedException(code, message);
          case 403 -> new ForbiddenException(code, message);
          case 404 -> new NotFoundException(code, message);
          case 409 -> new ConflictException(code, message);
          case 413 -> new PayloadTooLargeException(code, message);
          case 423 -> new ResourceLockedException(code, message);
          case 429 -> new RateLimitedException(code, message);
          case 503 -> new ServiceUnavailableException(code, message);
          default -> new InternalErrorException(code, message);
        };
    throw e;
  }

  @GetMapping("/events/probe/idempotency")
  String idempotency() {
    throw new IdempotencyMismatchException("txn_1", "ref_1");
  }

  @GetMapping("/events/probe/details")
  String details() {
    throw new ValidationException(
        ErrorCode.TXN_INVALID_DISTRIBUTION, "invalid distribution", Map.of("index", 2));
  }

  @GetMapping("/events/probe/locked")
  String locked() {
    throw new ResourceLockedException("failed to acquire lock on balance bln_1");
  }

  @GetMapping("/events/probe/optimistic")
  String optimistic() {
    throw new OptimisticLockingFailureException("row was updated by another transaction");
  }

  @GetMapping("/events/probe/boom")
  String boom() {
    throw new IllegalStateException("FATAL: password authentication failed for ledger_app");
  }

  @GetMapping("/events/probe/upload")
  String upload() {
    throw new MaxUploadSizeExceededException(256L * 1024 * 1024);
  }

  @GetMapping("/events/probe/param")
  String param(@RequestParam String timestamp) {
    return timestamp;
  }

  @GetMapping("/events/probe/limit")
  String limit(@RequestParam @Min(1) int limit) {
    return Integer.toString(limit);
  }

  @PostMapping("/events/probe/transactions")
  String transaction(@Valid @RequestBody TransactionProbe body) {
    return body.currency();
  }

  @PostMapping("/events/probe/entities")
  String entity(@Valid @RequestBody EntityProbe body) {
    return body.label();
  }

  @PostMapping("/events/probe/plain")
  String plain(@Valid @RequestBody PlainProbe body) {
    return body.name();
  }

  /** Port of Jblink's {@code /echo} handler in {@code request_size_test.go}. */
  @PostMapping("/events/probe/echo")
  String echo(jakarta.servlet.http.HttpServletRequest request) throws java.io.IOException {
    return "read " + request.getInputStream().readAllBytes().length + " bytes";
  }

  @GetMapping("/events/probe/ok")
  String ok() {
    return "ok";
  }
}
