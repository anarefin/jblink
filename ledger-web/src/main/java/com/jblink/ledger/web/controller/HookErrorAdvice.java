package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The bare error shape {@code {code, message, details, error_detail}} of the hook endpoints (06 §1,
 * Blnk {@code respondBareAPIError}), ahead of the standard handler. A body that cannot be read as a
 * hook is {@code HOOK_INVALID "invalid hook data"}.
 */
@RestControllerAdvice(assignableTypes = HooksController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class HookErrorAdvice {

  private static final Logger log = LoggerFactory.getLogger(HookErrorAdvice.class);
  static final String INVALID_DATA = "invalid hook data";

  @ExceptionHandler(LedgerException.class)
  ResponseEntity<Map<String, Object>> ledger(LedgerException e) {
    if (e.code().status() >= 500) {
      log.error("hook request failed with {}", e.code(), e);
    }
    return ResponseEntity.status(e.code().status())
        .body(ErrorEnvelope.bare(e.code(), ErrorEnvelope.clientMessage(e), e.details()));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<Map<String, Object>> unreadable() {
    return ResponseEntity.status(ErrorCode.HOOK_INVALID.status())
        .body(ErrorEnvelope.bare(ErrorCode.HOOK_INVALID, INVALID_DATA, null));
  }
}
