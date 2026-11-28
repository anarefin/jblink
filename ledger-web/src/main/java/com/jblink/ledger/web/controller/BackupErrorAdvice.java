package com.jblink.ledger.web.controller;

import com.jblink.ledger.common.exception.ErrorEnvelope;
import com.jblink.ledger.common.exception.LedgerException;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The nested error shape {@code {"error": {code, message, details}, "error_detail": {…}}} of the
 * backup endpoints (06 §1, Blnk {@code respondNestedAPIError}), ahead of the standard handler. The
 * backup service has already logged the cause with the request ID.
 */
@RestControllerAdvice(assignableTypes = BackupController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class BackupErrorAdvice {

  @ExceptionHandler(LedgerException.class)
  ResponseEntity<Map<String, Object>> ledger(LedgerException e) {
    return ResponseEntity.status(e.code().status())
        .body(ErrorEnvelope.nested(e.code(), ErrorEnvelope.clientMessage(e), e.details()));
  }
}
